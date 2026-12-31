// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { beforeEach, describe, expect, it } from 'vitest';
import { EditorEngine } from '../../engine/EditorEngine.js';
import { createDefaultRegistry } from '../../engine/registry.js';
import { clearParameterCache } from '../../engine/parameter-evaluation-cache.js';
import { createStencilDefinition } from './stencil-registration.js';
import type { Node, NodeId, Slot, SlotId, TemplateDocument } from '../../types/index.js';

/**
 * What the canvas shows inside a stencil follows the renderer's lexical scoping (#1546): a stencil's
 * content sees its own parameters and `sys`, not the template's data, unless it reads template data;
 * a binding is evaluated where its instance sits, so a stencil nested in another binds to the outer
 * stencil's parameters; and a placeholder's fill reads the template's scope again.
 */

const NAAM = { type: 'object', properties: { naam: { type: 'string' } } };

interface Spec {
  id: string;
  type: string;
  props?: Record<string, unknown>;
  slots?: Record<string, Spec[]>;
}

const text = (id: string): Spec => ({ id, type: 'text', props: { content: null } });

const stencil = (
  id: string,
  bindings: Record<string, string>,
  children: Spec[],
  extra: Record<string, unknown> = {},
): Spec => ({
  id,
  type: 'stencil',
  props: {
    stencilKey: id,
    catalogKey: 'cat',
    parameterSchemaSnapshot: NAAM,
    parameterBindings: bindings,
    ...extra,
  },
  slots: { children },
});

const placeholder = (id: string, fill: Spec[], extra: Record<string, unknown> = {}): Spec => ({
  id,
  type: 'placeholder',
  props: { name: id, kind: 'block', ...extra },
  slots: { default: [], fill },
});

function build(children: Spec[]): TemplateDocument {
  const nodes: Record<string, Node> = {
    root: { id: 'root' as NodeId, type: 'root', slots: ['root:children' as SlotId] },
  };
  const slots: Record<string, Slot> = {};
  const add = (spec: Spec) => {
    const slotIds = Object.keys(spec.slots ?? {}).map((name) => `${spec.id}:${name}` as SlotId);
    nodes[spec.id] = {
      id: spec.id as NodeId,
      type: spec.type,
      slots: slotIds,
      props: spec.props,
    };
    for (const [name, kids] of Object.entries(spec.slots ?? {})) {
      slots[`${spec.id}:${name}`] = {
        id: `${spec.id}:${name}` as SlotId,
        nodeId: spec.id as NodeId,
        name,
        children: kids.map((k) => k.id as NodeId),
      };
      kids.forEach(add);
    }
  };
  children.forEach(add);
  slots['root:children'] = {
    id: 'root:children' as SlotId,
    nodeId: 'root' as NodeId,
    name: 'children',
    children: children.map((c) => c.id as NodeId),
  };
  return {
    modelVersion: 1,
    root: 'root' as NodeId,
    nodes: nodes as TemplateDocument['nodes'],
    slots: slots as TemplateDocument['slots'],
    themeRef: { type: 'inherit' },
  };
}

function engineOver(children: Spec[]) {
  const registry = createDefaultRegistry();
  registry.register(createStencilDefinition({ callbacks: null }));
  return new EditorEngine(build(children), registry, {
    dataModel: { type: 'object', properties: { naam: { type: 'string' } } },
    dataExamples: [{ naam: 'Piet' }],
  });
}

/**
 * The context at [id] once every pending binding has been evaluated: each walk may start an
 * evaluation that the next walk reads, so walk a few times with the evaluations in between.
 */
async function settledContext(engine: EditorEngine, id: string): Promise<Record<string, unknown>> {
  for (let i = 0; i < 5; i++) {
    engine.getEvaluationContextAt(id as NodeId);
    await new Promise((resolve) => setTimeout(resolve, 0));
  }
  return engine.getEvaluationContextAt(id as NodeId);
}

beforeEach(() => clearParameterCache());

describe('inside a stencil', () => {
  it("does not see the template's data", async () => {
    const engine = engineOver([stencil('brief', {}, [text('t')])]);

    const context = await settledContext(engine, 't');

    expect(context.naam).toBeUndefined();
    expect(context.sys).toBeDefined();
    const paths = engine.getAvailableVariablesAt('t' as NodeId).map((f) => f.path);
    expect(paths).toContain('params.naam');
    expect(paths).not.toContain('naam');
  });

  it("sees the template's data when the stencil reads it", async () => {
    const engine = engineOver([stencil('brief', {}, [text('t')], { readsTemplateData: true })]);

    expect((await settledContext(engine, 't')).naam).toBe('Piet');
    expect(engine.getAvailableVariablesAt('t' as NodeId).map((f) => f.path)).toContain('naam');
  });

  it('evaluates its own bindings where the instance sits', async () => {
    const engine = engineOver([stencil('brief', { naam: 'naam' }, [text('t')])]);

    expect((await settledContext(engine, 't')).params).toEqual({ naam: 'Piet' });
  });
});

describe('a stencil nested in another', () => {
  it("gets the outer stencil's parameter it is bound to, once that resolves", async () => {
    const engine = engineOver([
      stencil('brief', { naam: 'naam' }, [stencil('header', { naam: 'params.naam' }, [text('t')])]),
    ]);

    expect((await settledContext(engine, 't')).params).toEqual({ naam: 'Piet' });
  });

  it("cannot bind to the template's data the outer stencil does not pass", async () => {
    const engine = engineOver([
      stencil('brief', {}, [stencil('header', { naam: 'naam' }, [text('t')])]),
    ]);

    // The renderer leaves it out; the canvas shows it unbound rather than a value it never gets.
    expect((await settledContext(engine, 't')).params).toEqual({});
    expect(engine.getPlaceholderContextAt('t' as NodeId).params).toEqual({ naam: '<naam>' });
  });
});

describe("a placeholder's fill", () => {
  it("reads the template's scope, not the stencil's", async () => {
    const engine = engineOver([
      stencil('brief', { naam: "'Jan'" }, [placeholder('body', [text('fill')])]),
    ]);

    const context = await settledContext(engine, 'fill');

    expect(context.naam).toBe('Piet');
    expect(context.params).toBeUndefined();
    expect(engine.getAvailableVariablesAt('fill' as NodeId).map((f) => f.path)).toContain('naam');
  });

  it("also sees the stencil's parameters when the placeholder passes them", async () => {
    const engine = engineOver([
      stencil('brief', { naam: "'Jan'" }, [
        placeholder('body', [text('fill')], { passParameters: true, parametersAs: 'brief' }),
      ]),
    ]);

    const context = await settledContext(engine, 'fill');

    expect(context.naam).toBe('Piet');
    expect(context.brief).toEqual({ naam: 'Jan' });
  });

  it("does not leak the template's scope into the placeholder's default", async () => {
    const engine = engineOver([
      stencil('brief', {}, [
        {
          id: 'body',
          type: 'placeholder',
          props: { name: 'body', kind: 'block' },
          slots: { default: [text('d')], fill: [] },
        },
      ]),
    ]);

    expect((await settledContext(engine, 'd')).naam).toBeUndefined();
  });
});

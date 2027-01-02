// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { TextChange } from '../../engine/text-change.js';
import { describe, expect, it, vi } from 'vitest';
import type { NodeId, SlotId, TemplateDocument } from '../../types/index.js';
import { isSlotLocked } from '../../engine/locks.js';
import * as actions from './stencil-actions.js';
import { expand, resolverOver } from './instances.js';
import { stencilIdentity } from './node-types.js';
import { newStencilProps } from './stencil-registration.js';
import {
  buildDocument,
  CATALOG,
  childrenOf,
  container,
  createMockCallbacks,
  insertText,
  placeholder,
  richText,
  setupEngine,
  storedInstance,
  text,
  textOf,
  workingCopy,
} from './stencil-test-helpers.js';
import type { StencilWorkingCopy } from './types.js';

import { REACH } from '../../schema-editor/data-types.fixture.js';
import type { JsonSchema } from '../../schema-editor/types.js';

const letter = (header = 'Header') =>
  workingCopy('letter', [
    text('hdr', header),
    placeholder('ph', 'body', { default: [text('d', 'Default body')] }),
    container('box'),
  ]);

/** A template with expanded instances of `letter` (`inst`, and `other` when asked), `inst` filled by the template. */
function setup(copies: StencilWorkingCopy[] = [letter()], withOther = false) {
  const callbacks = createMockCallbacks(copies);
  const stored = buildDocument([
    storedInstance('inst', 'letter', { body: [text('mine', 'Mine')] }),
    ...(withOther ? [storedInstance('other', 'letter')] : []),
  ]);
  const fetched = new Map(copies.map((c) => [stencilIdentity(c.ref), c]));
  const { document } = expand(stored, CATALOG, resolverOver(fetched));
  const env = setupEngine(callbacks, document);
  const ctx: actions.StencilActionContext = {
    engine: env.engine,
    callbacks,
    editing: env.editing,
    stencilNodeId: 'inst' as NodeId,
  };
  return { ...env, callbacks, ctx };
}

function savedContent(callbacks: ReturnType<typeof setup>['callbacks']): TemplateDocument {
  const call = (callbacks.saveStencil as unknown as { mock: { calls: unknown[][] } }).mock.calls[0];
  return (call[1] as { content: TemplateDocument }).content;
}

describe('startEditing', () => {
  it('shows the latest working copy, keeps the template fill, and unlocks the content', async () => {
    const { ctx, callbacks, engine, registry } = setup();
    callbacks.copies.set(`${CATALOG}/letter`, letter('Newer header'));

    await actions.startEditing(ctx);

    expect(textOf(engine, 'inst:hdr')).toBe('Newer header');
    expect(childrenOf(engine, 'inst:ph', 'fill')).toEqual(['mine']);
    expect(ctx.editing.isEditing('inst')).toBe(true);
    expect(
      isSlotLocked(engine.doc, 'inst:s:box:children' as SlotId, engine.indexes, registry),
    ).toBe(false);
  });

  it('refuses a stencil of a read-only catalog', async () => {
    const { ctx } = setup([workingCopy('letter', [text('hdr')], { editable: false })]);

    await expect(actions.startEditing(ctx)).rejects.toThrow('read-only catalog');
    expect(ctx.editing.isEditing('inst')).toBe(false);
  });
});

describe('saveStencil', () => {
  it("saves the instance's content without the template's fills, in stored form", async () => {
    const { ctx, callbacks, engine, registry } = setup();
    await actions.startEditing(ctx);
    insertText(engine, registry, 'inst:s:box:children' as SlotId, 'Added while editing');

    await actions.saveStencil(ctx);

    const content = savedContent(callbacks);
    const texts = Object.keys(content.nodes)
      .map((id) => textOf(content, id))
      .filter(Boolean);
    expect(texts).toContain('Added while editing');
    expect(texts).toContain('Default body');
    // The template's fill is not part of the stencil.
    expect(texts).not.toContain('Mine');
    expect(content.slots['ph:fill' as SlotId].children).toEqual([]);
    // The stencil keeps its own IDs, not the instance-prefixed ones it was shown with.
    expect(Object.keys(content.nodes)).toEqual(expect.arrayContaining(['hdr', 'ph', 'd', 'box']));
    expect(
      (callbacks.saveStencil as unknown as { mock: { calls: unknown[][] } }).mock.calls[0][1],
    ).toMatchObject({ parameterSchema: null });
  });

  it('saves a stencil nested in the content by reference, with the fill the stencil gives it', async () => {
    const page = workingCopy('page', [
      storedInstance('frame-inst', 'frame', { inside: [text('page-fill', 'Page fill')] }),
    ]);
    const frame = workingCopy('frame', [text('frame-text', 'Frame'), placeholder('fp', 'inside')]);
    const callbacks = createMockCallbacks([page, frame]);
    const fetched = new Map([page, frame].map((c) => [stencilIdentity(c.ref), c]));
    const { document } = expand(
      buildDocument([storedInstance('inst', 'page')]),
      CATALOG,
      resolverOver(fetched),
    );
    const env = setupEngine(callbacks, document);
    const ctx = {
      engine: env.engine,
      callbacks,
      editing: env.editing,
      stencilNodeId: 'inst' as NodeId,
    };
    await actions.startEditing(ctx);

    await actions.saveStencil(ctx);

    const content = savedContent(callbacks);
    // `frame`'s content is not copied into `page`; its fill (page's own content) is kept.
    expect(Object.values(content.nodes).some((n) => textOf(content, n.id) === 'Frame')).toBe(false);
    expect(content.nodes['frame-inst' as NodeId].props).toEqual({
      stencilKey: 'frame',
      catalogKey: CATALOG,
    });
    expect(content.slots['frame-inst:fill:inside:fill' as SlotId].children).toEqual(['page-fill']);
  });

  it('sends the parameters defined while editing', async () => {
    const { ctx, callbacks } = setup();
    await actions.startEditing(ctx);
    const schema = { type: 'object', properties: { who: { type: 'string' } } } as JsonSchema;
    // As Define parameters applies what its dialog wrote.
    actions.defineParameters(ctx.editing, 'inst' as NodeId, undefined, schema);

    await actions.saveStencil(ctx);

    expect(
      (callbacks.saveStencil as unknown as { mock: { calls: unknown[][] } }).mock.calls[0][1],
    ).toMatchObject({ parameterSchema: schema });
  });

  it('refreshes every other instance of the stencil in the document, keeping their fills', async () => {
    const { ctx, callbacks, engine, registry } = setup([letter()], true);
    await actions.startEditing(ctx);
    insertText(engine, registry, 'inst:s:box:children' as SlotId, 'Shared change');
    callbacks.saveStencil = async (_ref, update) => {
      callbacks.copies.set(`${CATALOG}/letter`, { ...letter(), content: update.content });
    };

    await actions.saveStencil(ctx);

    const otherTexts = childrenOf(engine, 'other:box', 'children').map((id) => textOf(engine, id));
    expect(otherTexts).toEqual(['Shared change']);
    expect(childrenOf(engine, 'inst:ph', 'fill')).toEqual(['mine']);
  });
});

describe('saveStencil tells what renders the document', () => {
  it('that the stencil it renders changed, though the document did not (#1544)', async () => {
    const { ctx, engine, registry } = setup();
    await actions.startEditing(ctx);
    insertText(engine, registry, 'inst:s:box:children' as SlotId, 'Saved');
    const reasons: string[] = [];
    engine.events.on('rendered-content:change', ({ reason }) => reasons.push(reason));

    await actions.saveStencil(ctx);

    expect(reasons).toEqual(['stencil-saved']);
  });
});

describe('saveAndMarkReady', () => {
  it('saves, marks the stencil ready and stops editing', async () => {
    const { ctx, callbacks } = setup();
    await actions.startEditing(ctx);

    await actions.saveAndMarkReady(ctx);

    expect(callbacks.saveStencil).toHaveBeenCalled();
    expect(callbacks.markStencilReady).toHaveBeenCalledWith({
      stencilKey: 'letter',
      catalogKey: CATALOG,
    });
    expect(ctx.editing.isEditing('inst')).toBe(false);
  });

  it('refuses while a required parameter is unbound, before saving', async () => {
    const { ctx, callbacks, engine } = setup();
    await actions.startEditing(ctx);
    engine.dispatch({
      type: 'UpdateNodeProps',
      nodeId: 'inst' as NodeId,
      props: {
        ...engine.doc.nodes['inst' as NodeId].props,
        parameterSchemaSnapshot: {
          type: 'object',
          properties: { who: { type: 'string' } },
          required: ['who'],
        },
      },
    });

    await expect(actions.saveAndMarkReady(ctx)).rejects.toThrow('who');
    expect(callbacks.saveStencil).not.toHaveBeenCalled();
  });

  it('keeps editing when the stencil cannot be marked ready', async () => {
    const { ctx, callbacks } = setup();
    callbacks.markStencilReady = async () => {
      throw new Error('Stencil uses a stencil that does not exist');
    };
    await actions.startEditing(ctx);

    await expect(actions.saveAndMarkReady(ctx)).rejects.toThrow('does not exist');
    expect(ctx.editing.isEditing('inst')).toBe(true);
  });
});

describe('stopEditing', () => {
  it('drops unsaved changes, keeps the template fill, and locks the content', async () => {
    const { ctx, engine, registry } = setup();
    await actions.startEditing(ctx);
    insertText(engine, registry, 'inst:s:box:children' as SlotId, 'Not saved');

    await actions.stopEditing(ctx);

    expect(childrenOf(engine, 'inst:box', 'children')).toEqual([]);
    expect(childrenOf(engine, 'inst:ph', 'fill')).toEqual(['mine']);
    expect(
      isSlotLocked(engine.doc, 'inst:s:box:children' as SlotId, engine.indexes, registry),
    ).toBe(true);
  });
});

describe('detach', () => {
  it('turns the instance into a container and stops editing it', async () => {
    const { ctx, engine } = setup();
    await actions.startEditing(ctx);

    actions.detach(ctx);

    expect(engine.doc.nodes['inst' as NodeId].type).toBe('container');
    expect(ctx.editing.isEditing('inst')).toBe(false);
  });
});

describe('saving the template saves the stencils being edited (onBeforeSave)', () => {
  const saveCalls = (callbacks: ReturnType<typeof setup>['callbacks']) =>
    (callbacks.saveStencil as unknown as { mock: { calls: unknown[][] } }).mock.calls;
  const beforeSave = (env: ReturnType<typeof setup>) =>
    env.registry.get('stencil')!.onBeforeSave!(env.engine);

  it('saves what changed in a stencil being edited, so a reload does not lose it', async () => {
    const env = setup();
    await actions.startEditing(env.ctx);
    insertText(env.engine, env.registry, 'inst:s:box:children' as SlotId, 'Typed, not saved');

    await beforeSave(env);

    expect(saveCalls(env.callbacks)).toHaveLength(1);
    const texts = Object.keys(savedContent(env.callbacks).nodes).map((id) =>
      textOf(savedContent(env.callbacks), id),
    );
    expect(texts).toContain('Typed, not saved');
    expect(texts).not.toContain('Mine');
  });

  it('does not save a stencil that was opened for editing but not changed', async () => {
    const env = setup();
    await actions.startEditing(env.ctx);

    await beforeSave(env);

    expect(saveCalls(env.callbacks)).toHaveLength(0);
  });

  it('saves only once until something changes again', async () => {
    const env = setup();
    await actions.startEditing(env.ctx);
    insertText(env.engine, env.registry, 'inst:s:box:children' as SlotId, 'First');

    await beforeSave(env);
    await beforeSave(env);
    expect(saveCalls(env.callbacks)).toHaveLength(1);

    insertText(env.engine, env.registry, 'inst:s:box:children' as SlotId, 'Second');
    await beforeSave(env);
    expect(saveCalls(env.callbacks)).toHaveLength(2);
  });

  it('leaves a stencil alone that was saved with "Save stencil" and not changed since', async () => {
    const env = setup();
    await actions.startEditing(env.ctx);
    insertText(env.engine, env.registry, 'inst:s:box:children' as SlotId, 'Saved by hand');
    await actions.saveStencil(env.ctx);

    await beforeSave(env);

    expect(saveCalls(env.callbacks)).toHaveLength(1);
  });

  it('keeps undo working after the save, and saves the undone state with the next save', async () => {
    const env = setup();
    await actions.startEditing(env.ctx);
    insertText(env.engine, env.registry, 'inst:s:box:children' as SlotId, 'Regret this');
    await beforeSave(env);
    expect(saveCalls(env.callbacks)).toHaveLength(1);

    expect(env.engine.undo()).toBe(true);
    expect(childrenOf(env.engine, 'inst:box', 'children')).toEqual([]);

    await beforeSave(env);
    expect(saveCalls(env.callbacks)).toHaveLength(2);
    const content = (saveCalls(env.callbacks)[1][1] as { content: TemplateDocument }).content;
    const texts = Object.keys(content.nodes).map((id) => textOf(content, id));
    expect(texts).not.toContain('Regret this');

    expect(env.engine.redo()).toBe(true);
    expect(childrenOf(env.engine, 'inst:box', 'children')).toHaveLength(1);
  });

  it('does nothing for instances that are not being edited', async () => {
    const env = setup();

    await beforeSave(env);

    expect(saveCalls(env.callbacks)).toHaveLength(0);
  });

  it('fails the save when the stencil cannot be saved', async () => {
    const env = setup();
    await actions.startEditing(env.ctx);
    insertText(env.engine, env.registry, 'inst:s:box:children' as SlotId, 'Will fail');
    (
      env.callbacks.saveStencil as unknown as { mockRejectedValueOnce: (e: Error) => void }
    ).mockRejectedValueOnce(new Error('Stencil save refused'));

    await expect(beforeSave(env)).rejects.toThrow('Stencil save refused');
    // Not marked as saved: the next save tries again.
    await beforeSave(env);
    expect(saveCalls(env.callbacks)).toHaveLength(2);
  });
});

/** What the first "Save stencil" sent. */
function savedPayload(callbacks: ReturnType<typeof setup>['callbacks']): unknown {
  return (callbacks.saveStencil as unknown as { mock: { calls: unknown[][] } }).mock.calls[0][1];
}

describe('parameters from a data type (ADR 0062)', () => {
  const stored = { $ref: 'epistola:dataType/shared/address' } as JsonSchema;
  const resolved = {
    type: 'object',
    properties: { city: { type: 'string' } },
    required: ['city'],
  } as JsonSchema;
  const fromDataType = (): StencilWorkingCopy => ({
    ...letter(),
    parameterSchema: stored,
    parameters: resolved,
    dataTypes: REACH,
  });

  it('an instance binds the parameters resolved, and saving writes the schema as stored', async () => {
    const { ctx, callbacks, engine } = setup([fromDataType()]);
    expect(engine.doc.nodes['inst' as NodeId].props.parameterSchemaSnapshot).toEqual(resolved);

    await actions.startEditing(ctx);
    expect(engine.doc.nodes['inst' as NodeId].props.parameterSchemaSnapshot).toEqual(resolved);
    await actions.saveStencil(ctx);

    // Before, the snapshot was saved: the data type's parameters written out, the reference lost.
    expect(savedPayload(callbacks)).toMatchObject({ parameterSchema: stored });
  });

  it('defining parameters keeps the data type at the root, and the instance binds both', async () => {
    const { ctx, callbacks } = setup([fromDataType()]);
    await actions.startEditing(ctx);

    const own: JsonSchema = { type: 'object', properties: { attention: { type: 'string' } } };
    const parameters = actions.defineParameters(ctx.editing, 'inst' as NodeId, stored, own);

    expect(ctx.editing.heldSchema('inst')).toEqual({
      type: 'object',
      properties: { attention: { type: 'string' } },
      $ref: 'epistola:dataType/shared/address',
    });
    expect(Object.keys(parameters?.properties ?? {}).toSorted()).toEqual([
      'attention',
      'city',
      'postcode',
    ]);
    await actions.saveStencil(ctx);
    expect(savedPayload(callbacks)).toMatchObject({
      parameterSchema: ctx.editing.heldSchema('inst'),
    });
  });

  it('a stencil without data types binds and saves its schema as before', async () => {
    const own = { type: 'object', properties: { code: { type: 'number' } } } as JsonSchema;
    const { ctx, callbacks, engine } = setup([{ ...letter(), parameterSchema: own }]);

    await actions.startEditing(ctx);
    await actions.saveStencil(ctx);

    expect(engine.doc.nodes['inst' as NodeId].props.parameterSchemaSnapshot).toEqual(own);
    expect(savedPayload(callbacks)).toMatchObject({ parameterSchema: own });
  });
});

const shell = (header = 'Shell header') =>
  workingCopy('shell', [text('sh', header), container('sbox'), placeholder('sp', 'body')]);
const signature = () => workingCopy('signature', [text('st', 'Kind regards'), container('box')]);
/** `page`'s own content holds a `signature`. */
const page = () => workingCopy('page', [text('pt', 'Page'), storedInstance('sig', 'signature')]);

/** A template with [instances], the callbacks storing what is saved. */
function template(instances: Parameters<typeof buildDocument>[0]) {
  const copies = [shell(), signature(), page()];
  const callbacks = createMockCallbacks(copies);
  const saved: { key: string; texts: (string | undefined)[] }[] = [];
  callbacks.saveStencil = async (ref, update) => {
    const identity = stencilIdentity(ref);
    saved.push({ key: ref.stencilKey, texts: textsOf(update.content) });
    callbacks.copies.set(identity, {
      ...callbacks.copies.get(identity)!,
      content: update.content,
    });
  };
  const fetched = new Map(copies.map((c) => [stencilIdentity(c.ref), c]));
  const { document } = expand(buildDocument(instances), CATALOG, resolverOver(fetched));
  const env = setupEngine(callbacks, document);
  const ctx = (id: string): actions.StencilActionContext => ({
    engine: env.engine,
    callbacks,
    editing: env.editing,
    stencilNodeId: id as NodeId,
  });
  const type = (slotId: string, value: string) =>
    insertText(env.engine, env.registry, slotId as SlotId, value);
  const beforeSave = () => env.registry.get('stencil')!.onBeforeSave!(env.engine);
  /** The stored text of stencil [key]. */
  const stored = (key: string) => textsOf(callbacks.copies.get(`${CATALOG}/${key}`)!.content);
  const failToLoad = (key: string) => {
    const load = callbacks.getStencil;
    callbacks.getStencil = async (ref) => {
      if (ref.stencilKey === key) throw new Error('Failed to load the stencil');
      return load(ref);
    };
  };
  return { ...env, callbacks, ctx, type, beforeSave, stored, saved, failToLoad };
}

const textsOf = (doc: TemplateDocument) =>
  Object.keys(doc.nodes)
    .map((id) => textOf(doc, id))
    .filter((t) => t !== undefined)
    .toSorted();

describe('refreshing an instance around a stencil being edited (#1637)', () => {
  const signatureInFill = () => [
    storedInstance('S', 'shell', { body: [storedInstance('T', 'signature')] }),
  ];

  it('keeps a stencil edited in its fill when the stencil around it starts being edited', async () => {
    const t = template(signatureInFill());
    await actions.startEditing(t.ctx('T'));
    t.type('T:s:box:children', 'typed');

    await actions.startEditing(t.ctx('S'));
    await t.beforeSave();

    expect(t.stored('signature')).toEqual(['Kind regards', 'typed']);
    expect(textOf(t.engine, 'T:st')).toBe('Kind regards');
  });

  it('keeps a stencil edited in its fill when the stencil around it stops being edited', async () => {
    const t = template(signatureInFill());
    await actions.startEditing(t.ctx('S'));
    await actions.startEditing(t.ctx('T'));
    t.type('T:s:box:children', 'typed');

    await actions.stopEditing(t.ctx('S'));
    await t.beforeSave();

    expect(t.stored('signature')).toEqual(['Kind regards', 'typed']);
  });

  it('keeps a stencil edited in the fill of another instance that a save refreshes', async () => {
    const t = template([storedInstance('S1', 'shell'), ...signatureInFill()]);
    await actions.startEditing(t.ctx('S1'));
    await actions.startEditing(t.ctx('T'));
    t.type('S1:s:sbox:children', 'Shared change');

    await t.beforeSave();
    await t.beforeSave();

    expect(t.stored('signature')).toEqual(['Kind regards']);
    // The other instance was refreshed around the fill.
    expect(childrenOf(t.engine, 'S:sbox', 'children').map((id) => textOf(t.engine, id))).toEqual([
      'Shared change',
    ]);
    expect(textOf(t.engine, 'T:st')).toBe('Kind regards');
  });

  it('keeps what is in a fill when its stencil cannot be loaded during the refresh', async () => {
    const t = template(signatureInFill());
    await actions.startEditing(t.ctx('T'));
    t.failToLoad('signature');

    await actions.startEditing(t.ctx('S'));
    await t.beforeSave();

    expect(t.saved).toEqual([]);
    expect(textOf(t.engine, 'T:st')).toBe('Kind regards');
  });

  it('leaves the other instances alone when the stencil cannot be loaded after a save', async () => {
    const t = template([storedInstance('P1', 'page'), storedInstance('P2', 'page')]);
    await actions.startEditing(t.ctx('P1'));
    t.failToLoad('page');

    await actions.saveStencil(t.ctx('P1'));

    expect(textOf(t.engine, 'P2:pt')).toBe('Page');
  });

  it('does not save a stencil edited in the content of an instance whose refresh cannot load it', async () => {
    const t = template([storedInstance('P1', 'page'), storedInstance('P2', 'page')]);
    await actions.startEditing(t.ctx('P1'));
    await actions.startEditing(t.ctx('P2:sig'));
    t.failToLoad('signature');

    await actions.saveStencil(t.ctx('P1'));
    await t.beforeSave();

    expect(t.stored('signature')).toEqual(['Kind regards']);
  });

  it('says so rather than replace a stencil being edited in the content it would show anew', async () => {
    const t = template([storedInstance('P', 'page')]);
    await actions.startEditing(t.ctx('P'));
    await actions.startEditing(t.ctx('P:sig'));
    t.type('P:sig:s:box:children', 'typed');

    await expect(actions.stopEditing(t.ctx('P'))).rejects.toThrow("'signature'");
    await t.beforeSave();

    expect(t.editing.isEditing('P')).toBe(true);
    expect(t.stored('signature')).toEqual(['Kind regards', 'typed']);
  });

  it('keeps editing when the saved stencil cannot be loaded to show it again', async () => {
    const t = template(signatureInFill());
    await actions.startEditing(t.ctx('S'));
    t.type('S:s:sbox:children', 'typed');
    t.failToLoad('shell');

    await expect(actions.stopEditing(t.ctx('S'))).rejects.toThrow('could not be loaded');

    expect(t.editing.isEditing('S')).toBe(true);
    await t.beforeSave();
    expect(t.stored('shell')).toEqual(['Shell header', 'typed']);
  });
});

describe('two instances of one stencil (#1638)', () => {
  const two = () => template([storedInstance('A', 'signature'), storedInstance('B', 'signature')]);

  it('stores everything that could be typed in either', async () => {
    const t = two();
    const typed: string[] = [];
    for (const id of ['A', 'B']) {
      // Refused with a message is fine; typing that is accepted and then lost is not.
      await actions.startEditing(t.ctx(id)).catch(() => undefined);
    }
    for (const id of ['A', 'B'].filter((i) => t.editing.isEditing(i))) {
      t.type(`${id}:s:box:children`, `from ${id}`);
      typed.push(`from ${id}`);
    }

    await t.beforeSave();
    await t.beforeSave();

    expect(t.stored('signature')).toEqual(['Kind regards', ...typed].toSorted());
    expect(typed).not.toEqual([]);
  });

  it('refuses to edit the second while the first is, and allows it after', async () => {
    const t = two();
    await actions.startEditing(t.ctx('A'));

    await expect(actions.startEditing(t.ctx('B'))).rejects.toThrow('already being edited');
    expect(t.editing.editedInstances()).toEqual(['A']);

    await actions.stopEditing(t.ctx('A'));
    await actions.startEditing(t.ctx('B'));
    expect(t.editing.editedInstances()).toEqual(['B']);
  });

  it('edits only the second after the first was removed', async () => {
    const t = two();
    await actions.startEditing(t.ctx('A'));
    t.engine.dispatch({ type: 'RemoveNode', nodeId: 'A' as NodeId });

    await actions.startEditing(t.ctx('B'));

    expect(t.editing.editedInstances()).toEqual(['B']);
  });

  it('still edits two different stencils at once', async () => {
    const t = template([storedInstance('A', 'signature'), storedInstance('S', 'shell')]);
    await actions.startEditing(t.ctx('A'));
    await actions.startEditing(t.ctx('S'));

    expect(t.editing.editedInstances()).toEqual(['A', 'S']);
  });
});

describe('undo after a stencil was refreshed (#1640)', () => {
  const twoShells = () => template([storedInstance('S1', 'shell'), storedInstance('S2', 'shell')]);

  it('undoes the last change, not the refresh of another instance by a save', async () => {
    const t = twoShells();
    await actions.startEditing(t.ctx('S1'));
    const typed = t.type('S1:s:sbox:children', 'typed');
    await t.beforeSave();
    expect(childrenOf(t.engine, 'S2:sbox', 'children')).toHaveLength(1);

    expect(t.engine.undo()).toBe(true);

    expect(t.engine.doc.nodes['S2' as NodeId]).toBeDefined();
    expect(t.engine.doc.nodes[typed]).toBeUndefined();
  });

  it('can still redo what was undone before the save', async () => {
    const t = twoShells();
    await actions.startEditing(t.ctx('S1'));
    t.type('S1:s:sbox:children', 'first');
    const second = t.type('S1:s:sbox:children', 'second');
    t.engine.undo();
    await t.beforeSave();

    expect(t.engine.redo()).toBe(true);
    expect(t.engine.doc.nodes[second]).toBeDefined();
  });

  it('does not remove the instance when undoing right after editing starts or stops', async () => {
    const t = twoShells();
    const before = t.type(t.rootSlotId, 'In the template');
    await actions.startEditing(t.ctx('S1'));
    await actions.stopEditing(t.ctx('S1'));

    expect(t.engine.undo()).toBe(true);

    expect(t.engine.doc.nodes['S1' as NodeId]).toBeDefined();
    expect(t.engine.doc.nodes[before]).toBeUndefined();
  });

  it('keeps an instance that cannot show the changed stencil where it stands', async () => {
    const t = template([
      storedInstance('S1', 'shell'),
      { id: 'footer', type: 'pagefooter', slots: { children: [storedInstance('S2', 'shell')] } },
    ]);
    await actions.startEditing(t.ctx('S1'));
    const { node, slots } = t.registry.createNode('pageheader');
    const inserted = t.engine.dispatch({
      type: 'InsertNode',
      node,
      slots,
      targetSlotId: 'S1:s:sbox:children' as SlotId,
      index: -1,
    });
    expect(inserted.ok).toBe(true);

    await t.beforeSave();

    expect(t.engine.doc.nodes['S2' as NodeId]).toBeDefined();
    expect(textOf(t.engine, 'S2:sh')).toBe('Shell header');
  });
});

describe('the revision a save of a stencil is based on (#1642)', () => {
  /** A host that refuses a save naming another revision than the stored one, as the server does. */
  function withRevisions() {
    const t = template([storedInstance('A', 'signature'), storedInstance('B', 'signature')]);
    let revision = 1;
    let hostLastRead: number | undefined;
    const load = t.callbacks.getStencil;
    t.callbacks.getStencil = async (ref) => {
      const copy = await load(ref);
      if (!copy) return null;
      hostLastRead = revision;
      return { ...copy, revision };
    };
    const store = t.callbacks.saveStencil!;
    t.callbacks.saveStencil = async (ref, update) => {
      const expected = update.expectedRevision ?? hostLastRead;
      await new Promise((resolve) => setTimeout(resolve, 0));
      if (expected !== revision) throw new Error('Someone else saved this stencil');
      await store(ref, update);
      return ++revision;
    };
    /** A colleague saves the stencil while it is being edited here. */
    const savedElsewhere = () => revision++;
    return { ...t, savedElsewhere };
  }

  it('is right for a save that starts while another is under way', async () => {
    const t = withRevisions();
    await actions.startEditing(t.ctx('A'));
    t.type('A:s:box:children', 'typed');

    await Promise.all([actions.saveStencil(t.ctx('A')), t.beforeSave()]);
    t.type('A:s:box:children', 'more');
    await Promise.all([t.beforeSave(), actions.saveStencil(t.ctx('A'))]);

    expect(t.stored('signature')).toEqual(['Kind regards', 'more', 'typed']);
  });

  it('stays the one editing started from when the stencil is read again', async () => {
    const t = withRevisions();
    await actions.startEditing(t.ctx('A'));
    t.type('A:s:box:children', 'typed');
    t.savedElsewhere();
    // As the inspector of another instance does, or inserting the stencil once more.
    await t.callbacks.getStencil({ stencilKey: 'signature', catalogKey: CATALOG });

    await expect(actions.saveStencil(t.ctx('A'))).rejects.toThrow('Someone else saved');
    expect(t.stored('signature')).toEqual(['Kind regards']);
  });

  it('lets the next save through after one failed', async () => {
    const t = withRevisions();
    await actions.startEditing(t.ctx('A'));
    t.type('A:s:box:children', 'typed');
    const save = t.callbacks.saveStencil!;
    t.callbacks.saveStencil = async () => {
      throw new Error('Offline');
    };
    await expect(actions.saveStencil(t.ctx('A'))).rejects.toThrow('Offline');
    t.callbacks.saveStencil = save;

    await t.beforeSave();

    expect(t.stored('signature')).toEqual(['Kind regards', 'typed']);
  });

  it('is not needed for a stencil no longer being edited when its turn to be saved comes', async () => {
    const t = template([storedInstance('S', 'shell'), storedInstance('A', 'signature')]);
    await actions.startEditing(t.ctx('S'));
    await actions.startEditing(t.ctx('A'));
    t.type('S:s:sbox:children', 'typed');
    const save = t.callbacks.saveStencil!;
    t.callbacks.saveStencil = async (ref, update) => {
      if (ref.stencilKey === 'shell') await actions.stopEditing(t.ctx('A'));
      return save(ref, update);
    };

    await t.beforeSave();

    expect(t.saved.map((s) => s.key)).toEqual(['shell']);
  });
});

describe('what the review of #1707 found', () => {
  const setText = (
    t: ReturnType<typeof template>,
    nodeId: string,
    value: string,
    options?: { skipUndo?: boolean },
  ) =>
    t.engine.dispatch(
      { type: 'UpdateNodeProps', nodeId: nodeId as NodeId, props: { content: richText(value) } },
      options,
    );
  const contentOf = (t: ReturnType<typeof template>, id: string) =>
    childrenOf(t.engine, id, 'children').map((c) => textOf(t.engine, c));

  it('gives the text in a placeholder back when renaming that placeholder is undone', async () => {
    const t = template([
      storedInstance('S1', 'shell'),
      storedInstance('S2', 'shell', { body: [text('mine', 'Written in the template')] }),
    ]);
    await actions.startEditing(t.ctx('S1'));
    const renamed = t.engine.dispatch({
      type: 'UpdateNodeProps',
      nodeId: 'S1:sp' as NodeId,
      props: { ...t.engine.doc.nodes['S1:sp' as NodeId].props, name: 'content' },
    });
    expect(renamed.ok).toBe(true);
    await t.beforeSave();

    expect(t.engine.undo()).toBe(true);
    await t.beforeSave();

    expect(t.engine.doc.nodes['S1:sp' as NodeId].props?.name).toBe('body');
    expect(childrenOf(t.engine, 'S2:sp', 'fill')).toEqual(['mine']);
    expect(textOf(t.engine, 'mine')).toBe('Written in the template');
  });

  it('gives the text in a placeholder back when removing that placeholder is undone', async () => {
    const t = template([
      storedInstance('S1', 'shell'),
      storedInstance('S2', 'shell', { body: [text('mine', 'Written in the template')] }),
    ]);
    await actions.startEditing(t.ctx('S1'));
    expect(t.engine.dispatch({ type: 'RemoveNode', nodeId: 'S1:sp' as NodeId }).ok).toBe(true);
    await t.beforeSave();

    expect(t.engine.undo()).toBe(true);
    await t.beforeSave();

    expect(t.engine.doc.nodes['S1:sp' as NodeId]).toBeDefined();
    expect(childrenOf(t.engine, 'S2:sp', 'fill')).toEqual(['mine']);
  });

  it('still saves an edited stencil whose removal is undone after another one was opened', async () => {
    const t = template([storedInstance('A', 'signature'), storedInstance('S', 'shell')]);
    await actions.startEditing(t.ctx('A'));
    t.type('A:s:box:children', 'typed');
    t.engine.dispatch({ type: 'RemoveNode', nodeId: 'A' as NodeId });
    await actions.startEditing(t.ctx('S'));

    expect(t.engine.undo()).toBe(true);
    expect(contentOf(t, 'A:box')).toEqual(['typed']);
    await t.beforeSave();

    expect(t.stored('signature')).toEqual(['Kind regards', 'typed']);
  });

  it('shows what is stored when undoing after editing stopped', async () => {
    const t = template([storedInstance('A', 'signature')]);
    await actions.startEditing(t.ctx('A'));
    t.type('A:s:box:children', 'typed');
    await actions.saveStencil(t.ctx('A'));
    await actions.stopEditing(t.ctx('A'));
    expect(contentOf(t, 'A:box')).toEqual(['typed']);

    t.engine.undo();
    await t.beforeSave();

    expect(t.stored('signature')).toEqual(['Kind regards', 'typed']);
    expect(contentOf(t, 'A:box')).toEqual(['typed']);
  });

  it('shows what is stored when undoing a change to its own text after editing stopped', async () => {
    const t = template([storedInstance('A', 'signature')]);
    await actions.startEditing(t.ctx('A'));
    t.engine.dispatch({
      type: 'UpdateNodeProps',
      nodeId: 'A:st' as NodeId,
      props: { content: richText('Best wishes') },
    });
    await actions.saveStencil(t.ctx('A'));
    await actions.stopEditing(t.ctx('A'));
    expect(textOf(t.engine, 'A:st')).toBe('Best wishes');

    t.engine.undo();
    await t.beforeSave();

    expect(t.stored('signature')).toEqual(['Best wishes']);
    expect(textOf(t.engine, 'A:st')).toBe('Best wishes');
  });

  it('shows a skipped instance the saved stencil once nothing in it is edited anymore', async () => {
    const t = template([storedInstance('P1', 'page'), storedInstance('P2', 'page')]);
    await actions.startEditing(t.ctx('P1'));
    await actions.startEditing(t.ctx('P2:sig'));
    t.engine.dispatch({
      type: 'UpdateNodeProps',
      nodeId: 'P1:pt' as NodeId,
      props: { content: richText('Newer page') },
    });
    await actions.saveStencil(t.ctx('P1'));
    expect(textOf(t.engine, 'P2:pt')).toBe('Page');

    await actions.stopEditing(t.ctx('P2:sig'));

    expect(textOf(t.engine, 'P2:pt')).toBe('Newer page');
  });

  it('leaves the instance edited now alone when a save of the one edited before finishes', async () => {
    const t = template([storedInstance('A', 'signature'), storedInstance('B', 'signature')]);
    const store = t.callbacks.saveStencil!;
    let answer = () => {};
    t.callbacks.saveStencil = async (ref, update) => {
      await store(ref, update);
      await new Promise<void>((resolve) => (answer = resolve));
    };
    await actions.startEditing(t.ctx('A'));
    t.type('A:s:box:children', 'first');
    const saving = t.beforeSave();
    await vi.waitFor(() => expect(t.saved).toHaveLength(1));

    await actions.stopEditing(t.ctx('A'));
    await actions.startEditing(t.ctx('B'));
    t.type('B:s:box:children', 'second');
    answer();
    await saving;

    expect(contentOf(t, 'B:box')).toEqual(['first', 'second']);
  });

  it('keeps showing a stencil inside it that cannot be loaded', async () => {
    const t = template([storedInstance('P1', 'page'), storedInstance('P2', 'page')]);
    await actions.startEditing(t.ctx('P1'));
    t.failToLoad('signature');

    await actions.saveStencil(t.ctx('P1'));
    expect(textOf(t.engine, 'P2:sig:st')).toBe('Kind regards');
    await expect(actions.startEditing(t.ctx('P2:sig'))).rejects.toThrow('could not be loaded');
    await expect(actions.stopEditing(t.ctx('P1'))).rejects.toThrow(
      "'signature' could not be loaded",
    );
    expect(textOf(t.engine, 'P1:sig:st')).toBe('Kind regards');
  });

  it('bases the first save of a stencil made here on the revision it was made at', () => {
    const t = template([]);
    const { node } = t.registry.createNode('stencil', {
      stencilKey: 'new',
      catalogKey: CATALOG,
      ...newStencilProps({ stencilKey: 'new', catalogKey: CATALOG, revision: 1 }),
    });

    expect(t.editing.isEditing(node.id)).toBe(true);
    expect(t.editing.heldRevision(node.id)).toBe(1);
    expect(Object.keys(node.props ?? {}).filter((key) => key.startsWith('_'))).toEqual([]);
  });

  it('gives everything in a placeholder back, what is nested in it and its name for the parameters too', async () => {
    const filled = storedInstance('S2', 'shell', {
      body: [container('mine', [text('inner', 'Nested'), container('deeper', [text('deep')])])],
    });
    filled.slots!.children[0].props = { name: 'body', parametersAs: 'shellParams' };
    const t = template([storedInstance('S1', 'shell'), filled]);
    await actions.startEditing(t.ctx('S1'));
    t.engine.dispatch({ type: 'RemoveNode', nodeId: 'S1:sp' as NodeId });
    await t.beforeSave();
    expect(t.engine.doc.nodes['inner' as NodeId]).toBeUndefined();

    t.engine.undo();
    await t.beforeSave();

    expect(childrenOf(t.engine, 'S2:sp', 'fill')).toEqual(['mine']);
    expect(childrenOf(t.engine, 'mine', 'children')).toEqual(['inner', 'deeper']);
    expect(textOf(t.engine, 'inner')).toBe('Nested');
    expect(childrenOf(t.engine, 'deeper', 'children')).toEqual(['deep']);
    expect(t.engine.doc.nodes['S2:sp' as NodeId].props?.fillParametersAs).toBe('shellParams');
  });

  it('does not redo a change to a stencil that is no longer edited', async () => {
    const t = template([storedInstance('A', 'signature')]);
    const own = t.type(t.rootSlotId, 'In the template');
    await actions.startEditing(t.ctx('A'));
    t.type('A:s:box:children', 'typed');
    t.engine.undo();
    t.engine.undo();
    expect(t.engine.doc.nodes[own]).toBeUndefined();
    await actions.stopEditing(t.ctx('A'));

    expect(t.engine.redo()).toBe(true);
    expect(t.engine.doc.nodes[own]).toBeDefined();
    expect(t.engine.canRedo).toBe(false);
    expect(t.engine.redo()).toBe(false);
    expect(contentOf(t, 'A:box')).toEqual([]);
  });

  it('keeps what is selected in another instance selected when a save refreshes that one', async () => {
    const t = template([storedInstance('A', 'signature'), storedInstance('B', 'signature')]);
    await actions.startEditing(t.ctx('A'));
    for (const selected of ['B', 'B:st'] as NodeId[]) {
      t.type('A:s:box:children', `typed with ${selected} selected`);
      t.engine.selectNode(selected);

      await actions.saveStencil(t.ctx('A'));

      expect(contentOf(t, 'B:box')).toContain(`typed with ${selected} selected`);
      expect(t.engine.selectedNodeId).toBe(selected);
    }
  });

  it('shows an instance the saved stencil once its removal is undone', async () => {
    const t = template([storedInstance('P1', 'page'), storedInstance('P2', 'page')]);
    await actions.startEditing(t.ctx('P1'));
    await actions.startEditing(t.ctx('P2:sig'));
    setText(t, 'P1:pt', 'Newer page');
    await actions.saveStencil(t.ctx('P1'));
    expect(t.editing.instancesBehind()).toEqual(['P2']);

    t.engine.dispatch({ type: 'RemoveNode', nodeId: 'P2' as NodeId });
    await actions.stopEditing(t.ctx('P1'));
    expect(t.engine.undo()).toBe(true);
    await actions.stopEditing(t.ctx('P2:sig'));

    expect(textOf(t.engine, 'P2:pt')).toBe('Newer page');
    expect(t.editing.instancesBehind()).toEqual([]);
  });

  it('shows an instance that was not in the document during the save the saved stencil too', async () => {
    const t = template([storedInstance('A', 'signature'), storedInstance('B', 'signature')]);
    await actions.startEditing(t.ctx('A'));
    t.engine.dispatch({ type: 'RemoveNode', nodeId: 'B' as NodeId });
    setText(t, 'A:st', 'Best wishes', { skipUndo: true });
    await t.beforeSave();

    expect(t.engine.undo()).toBe(true);
    expect(textOf(t.engine, 'B:st')).toBe('Kind regards');
    await t.beforeSave();

    expect(textOf(t.engine, 'B:st')).toBe('Best wishes');
  });

  it('shows what is stored when undoing the removal of one after another of its stencil was opened', async () => {
    const t = template([storedInstance('A', 'signature'), storedInstance('B', 'signature')]);
    await actions.startEditing(t.ctx('A'));
    t.type('A:s:box:children', 'never saved');
    t.engine.dispatch({ type: 'RemoveNode', nodeId: 'A' as NodeId });
    await actions.startEditing(t.ctx('B'));

    expect(t.engine.undo()).toBe(true);
    await t.beforeSave();

    expect(t.stored('signature')).toEqual(['Kind regards']);
    expect(contentOf(t, 'A:box')).toEqual([]);
    expect(t.editing.isEditing('B')).toBe(true);
  });

  it('shows an instance the saved stencil once the one edited in it is detached', async () => {
    const t = template([
      storedInstance('S1', 'shell'),
      storedInstance('S2', 'shell', { body: [storedInstance('T', 'signature')] }),
    ]);
    await actions.startEditing(t.ctx('S1'));
    await actions.startEditing(t.ctx('T'));
    t.engine.dispatch({ type: 'RemoveNode', nodeId: 'S1:sp' as NodeId });
    await actions.saveStencil(t.ctx('S1'));
    expect(t.engine.doc.nodes['S2:sp' as NodeId]).toBeDefined();

    await actions.detach(t.ctx('T'));

    expect(t.engine.doc.nodes['S2:sp' as NodeId]).toBeUndefined();
  });

  it('says when another place does not show the saved stencil yet', async () => {
    const t = template([storedInstance('P1', 'page'), storedInstance('P2', 'page')]);
    await actions.startEditing(t.ctx('P1'));
    expect(await actions.saveStencil(t.ctx('P1'))).toEqual({ notShownElsewhere: null });

    t.failToLoad('signature');
    expect(await actions.saveStencil(t.ctx('P1'))).toEqual({
      notShownElsewhere: "Stencil 'signature' could not be loaded. Try again.",
    });
  });

  describe('undo of a change to what a removed placeholder held', () => {
    const fillSlotOf = (t: ReturnType<typeof template>) =>
      t.engine.doc.nodes['S2:sp' as NodeId].slots.find(
        (id) => t.engine.doc.slots[id].name === 'fill',
      )!;

    /** S2 with [change] made in the placeholder, which editing S1 then removed and saved. */
    const withPlaceholderRemoved = async (change: (t: ReturnType<typeof template>) => void) => {
      const t = template([
        storedInstance('S1', 'shell'),
        storedInstance('S2', 'shell', { body: [container('box', [text('mine', 'First')])] }),
      ]);
      change(t);
      await actions.startEditing(t.ctx('S1'));
      t.engine.dispatch({ type: 'RemoveNode', nodeId: 'S1:sp' as NodeId });
      await t.beforeSave();
      expect(t.engine.doc.nodes['mine' as NodeId]).toBeUndefined();
      return t;
    };

    it('takes text typed there back, without a save in between', async () => {
      const t = await withPlaceholderRemoved((made) => {
        made.engine.pushTextChange(
          new TextChange({
            nodeId: 'mine' as NodeId,
            ops: null,
            contentBefore: richText('First'),
            undoDepthAtStart: 0,
          }),
        );
        setText(made, 'mine', 'Second', { skipUndo: true });
      });

      expect(t.engine.undo()).toBe(true);
      expect(t.engine.undo()).toBe(true);
      await t.beforeSave();

      expect(textOf(t.engine, 'mine')).toBe('First');
    });

    it('takes a block added there back, and adds it again', async () => {
      const t = await withPlaceholderRemoved((made) => {
        made.type('box:children', 'Added inside');
        made.type(fillSlotOf(made), 'Added beside');
      });

      for (let i = 0; i < 3; i++) expect(t.engine.undo()).toBe(true);
      await t.beforeSave();
      expect(childrenOf(t.engine, 'S2:sp', 'fill')).toEqual(['box']);
      expect(contentOf(t, 'box')).toEqual(['First']);
    });

    it('makes a change taken back there again', async () => {
      const t = await withPlaceholderRemoved((made) => {
        made.type('box:children', 'Added inside');
        made.type(fillSlotOf(made), 'Added beside');
      });

      for (let i = 0; i < 3; i++) t.engine.undo();
      for (let i = 0; i < 2; i++) expect(t.engine.redo()).toBe(true);
      await t.beforeSave();
      expect(contentOf(t, 'box')).toEqual(['First', 'Added inside']);
      expect(childrenOf(t.engine, 'S2:sp', 'fill').map((id) => textOf(t.engine, id))).toEqual([
        undefined,
        'Added beside',
      ]);
    });
  });

  it('saves when another instance is removed while the stencil is read for it', async () => {
    const t = template([storedInstance('A', 'signature'), storedInstance('B', 'signature')]);
    await actions.startEditing(t.ctx('A'));
    t.type('A:s:box:children', 'typed');
    const load = t.callbacks.getStencil;
    t.callbacks.getStencil = async (ref) => {
      t.engine.dispatch({ type: 'RemoveNode', nodeId: 'B' as NodeId });
      return load(ref);
    };

    await actions.saveStencil(t.ctx('A'));

    expect(t.stored('signature')).toEqual(['Kind regards', 'typed']);
    expect(t.engine.doc.nodes['B' as NodeId]).toBeUndefined();
    expect(t.editing.instancesBehind()).toEqual(['B']);
  });
});

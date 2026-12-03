// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { describe, it, expect } from 'vitest';
import { render, html } from 'lit';
import { EditorEngine } from '../../engine/EditorEngine.js';
import { createDefaultRegistry } from '../../engine/registry.js';
import '../../ui/EpistolaCanvas.js';
import type { NodeId, SlotId, TemplateDocument } from '../../types/index.js';

const id = (s: string) => s as NodeId;
const sid = (s: string) => s as SlotId;
const text = (name: string) => ({
  id: id(name),
  type: 'text',
  slots: [],
  props: { content: null },
});

/** root → conditional (body, else), each branch filled or not as given. */
function buildDoc(filled: boolean, inverse = false): TemplateDocument {
  return {
    modelVersion: 1,
    root: id('root'),
    nodes: {
      root: { id: id('root'), type: 'root', slots: [sid('root-slot')] },
      cond: {
        id: id('cond'),
        type: 'conditional',
        slots: [sid('cond-body'), sid('cond-else')],
        props: { condition: { raw: 'customer.vip', language: 'jsonata' }, inverse },
      },
      yes: text('yes'),
      no: text('no'),
    },
    slots: {
      'root-slot': {
        id: sid('root-slot'),
        nodeId: id('root'),
        name: 'children',
        children: [id('cond')],
      },
      'cond-body': {
        id: sid('cond-body'),
        nodeId: id('cond'),
        name: 'body',
        children: filled ? [id('yes')] : [],
      },
      'cond-else': {
        id: sid('cond-else'),
        nodeId: id('cond'),
        name: 'else',
        children: filled ? [id('no')] : [],
      },
    },
    themeRef: { type: 'inherit' },
  };
}

async function renderCanvas(doc: TemplateDocument): Promise<HTMLElement> {
  const container = document.createElement('div');
  document.body.appendChild(container);
  const engine = new EditorEngine(doc, createDefaultRegistry());
  render(html`<epistola-canvas .engine=${engine} .doc=${engine.doc}></epistola-canvas>`, container);
  await Promise.resolve();
  await Promise.resolve();
  return container;
}

function slotLabel(container: HTMLElement, slotName: string): string | undefined {
  return container
    .querySelector(
      `.canvas-conditional-branch[data-slot-name="${slotName}"] [data-testid="conditional-branch-label"]`,
    )
    ?.textContent?.trim();
}

describe('conditional on the canvas — branch labels (#1511)', () => {
  it('labels both branches of a filled if/else', async () => {
    const container = await renderCanvas(buildDoc(true));

    expect(slotLabel(container, 'body')).toBe('If customer.vip');
    expect(slotLabel(container, 'else')).toBe('Else');
  });

  it('labels empty branches the same way', async () => {
    const container = await renderCanvas(buildDoc(false));

    expect(slotLabel(container, 'body')).toBe('If customer.vip');
    expect(slotLabel(container, 'else')).toBe('Else');
  });

  it('does not repeat the branch name in an empty branch', async () => {
    const container = await renderCanvas(buildDoc(false));

    const hints = [...container.querySelectorAll('.canvas-conditional-branch .canvas-slot-hint')];
    expect(hints.map((hint) => hint.textContent?.trim())).toEqual([
      'Drop blocks here',
      'Drop blocks here',
    ]);
  });

  it('says "If not" for an inverse conditional', async () => {
    const container = await renderCanvas(buildDoc(true, true));

    expect(slotLabel(container, 'body')).toBe('If not customer.vip');
  });
});

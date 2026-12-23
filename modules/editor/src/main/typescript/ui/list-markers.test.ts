// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import { EditorEngine } from '../engine/EditorEngine.js';
import { createDefaultRegistry } from '../engine/registry.js';
import type { NodeId, SlotId, TemplateDocument } from '../types/index.js';
import { EpistolaTextEditor } from './EpistolaTextEditor.js';
import { LIST_MARKERS_INSIDE_CLASS, listMarkersInside } from './list-markers.js';

/** In centred or right-aligned text a list's markers move with the text, as in the PDF (#1509). */
describe('listMarkersInside', () => {
  it('puts markers inside the line for centred and right-aligned text only', () => {
    expect(listMarkersInside('center')).toBe(true);
    expect(listMarkersInside('right')).toBe(true);
    expect(listMarkersInside('left')).toBe(false);
    expect(listMarkersInside('justify')).toBe(false);
    expect(listMarkersInside(undefined)).toBe(false);
  });
});

async function mount(styles: Record<string, string>): Promise<HTMLElement> {
  const doc: TemplateDocument = {
    modelVersion: 1,
    root: 'root' as NodeId,
    nodes: {
      root: { id: 'root' as NodeId, type: 'root', slots: ['s' as SlotId] },
      t: { id: 't' as NodeId, type: 'text', slots: [], props: { content: null } },
    },
    slots: {
      s: {
        id: 's' as SlotId,
        nodeId: 'root' as NodeId,
        name: 'children',
        children: ['t' as NodeId],
      },
    },
    themeRef: { type: 'inherit' },
  };
  const editor = new EpistolaTextEditor();
  editor.engine = new EditorEngine(doc, createDefaultRegistry());
  editor.nodeId = 't' as NodeId;
  editor.resolvedStyles = styles;
  document.body.append(editor);
  await editor.updateComplete;
  return editor.querySelector<HTMLElement>('.prosemirror-container')!;
}

describe('EpistolaTextEditor list markers', () => {
  afterEach(() => document.body.replaceChildren());

  it('marks a centred text block so its lists put the markers inside', async () => {
    expect((await mount({ 'text-align': 'center' })).classList).toContain(
      LIST_MARKERS_INSIDE_CLASS,
    );
  });

  it('leaves a left-aligned text block alone', async () => {
    expect((await mount({})).classList).not.toContain(LIST_MARKERS_INSIDE_CLASS);
  });
});

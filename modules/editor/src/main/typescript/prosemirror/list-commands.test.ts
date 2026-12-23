// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { EditorState, TextSelection } from 'prosemirror-state';
import type { Node as ProsemirrorNode } from 'prosemirror-model';
import { wrapLinesInList } from './list-commands.js';
import { epistolaSchema as s } from './schema.js';

const br = () => s.nodes.hard_break.create();
const p = (...content: (string | ProsemirrorNode)[]) =>
  s.node(
    'paragraph',
    null,
    content.map((c) => (typeof c === 'string' ? s.text(c) : c)),
  );

/** Apply the command to [doc] with the text between [from] and [to] selected (doc positions). */
function run(doc: ProsemirrorNode, from: number, to: number): ProsemirrorNode {
  let state = EditorState.create({ doc });
  state = state.apply(state.tr.setSelection(TextSelection.create(doc, from, to)));
  let result: EditorState | null = null;
  const ok = wrapLinesInList(s.nodes.bullet_list)(state, (tr) => {
    result = state.apply(tr);
  });
  expect(ok).toBe(true);
  return result!.doc;
}

/** The text of each list item, in order. */
function itemTexts(doc: ProsemirrorNode): string[] {
  const texts: string[] = [];
  doc.descendants((node) => {
    if (node.type === s.nodes.list_item) {
      texts.push(node.textContent);
      return false;
    }
    return true;
  });
  return texts;
}

describe('wrapLinesInList (#1522)', () => {
  it('turns several selected paragraphs into one item each', () => {
    const doc = s.node('doc', null, [p('one'), p('two'), p('three')]);
    expect(itemTexts(run(doc, 1, doc.content.size - 1))).toEqual(['one', 'two', 'three']);
  });

  it('turns lines split by line breaks into one item each', () => {
    // Shift+Enter, or text pasted from Word: one paragraph, three lines.
    const doc = s.node('doc', null, [p('one', br(), 'two', br(), 'three')]);
    expect(itemTexts(run(doc, 1, doc.content.size - 1))).toEqual(['one', 'two', 'three']);
  });

  it('turns only the selected lines into items and keeps the others as text', () => {
    const doc = s.node('doc', null, [p('one', br(), 'two', br(), 'three', br(), 'four')]);
    // "two" starts after "one" (3) and its break (1): position 1 + 4 = 5; "three" ends at 5 + 3 + 1 + 5 = 14.
    const result = run(doc, 5, 14);
    expect(itemTexts(result)).toEqual(['two', 'three']);
    expect(result.firstChild!.type).toBe(s.nodes.paragraph);
    expect(result.firstChild!.textContent).toBe('one');
    expect(result.lastChild!.type).toBe(s.nodes.paragraph);
    expect(result.lastChild!.textContent).toBe('four');
  });

  it('keeps a paragraph whole when only the caret is in it', () => {
    const doc = s.node('doc', null, [p('one', br(), 'two')]);
    expect(itemTexts(run(doc, 2, 2))).toEqual(['onetwo']);
  });

  it('is one undo step', () => {
    const doc = s.node('doc', null, [p('one', br(), 'two')]);
    let state = EditorState.create({ doc });
    state = state.apply(state.tr.setSelection(TextSelection.create(doc, 1, doc.content.size - 1)));
    let transactions = 0;
    wrapLinesInList(s.nodes.bullet_list)(state, () => {
      transactions += 1;
    });
    expect(transactions).toBe(1);
  });
});

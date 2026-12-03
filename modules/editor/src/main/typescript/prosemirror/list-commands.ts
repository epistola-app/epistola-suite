// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import type { NodeType } from 'prosemirror-model';
import { TextSelection, type Command } from 'prosemirror-state';
import { wrapInList } from 'prosemirror-schema-list';

/**
 * Wrap the selected lines in a list, one item per line.
 *
 * `wrapInList` makes an item of each paragraph, but a line ended with Shift+Enter, or pasted from
 * Word (its manual line break becomes a `hard_break`), is a line inside one paragraph: three such
 * lines became one item (#1522). Within the selection those lines are first split into paragraphs
 * of their own: at every line break inside the selection, at the one before its first line and at
 * the one after its last, so lines outside the selection stay text. A caret alone splits nothing,
 * so it wraps its whole paragraph as before. One transaction, so one undo step.
 */
export function wrapLinesInList(listType: NodeType): Command {
  return (state, dispatch) => {
    const hardBreak = state.schema.nodes.hard_break;
    const { from, to, empty } = state.selection;
    const breaks: number[] = [];
    if (hardBreak && !empty) {
      state.doc.nodesBetween(from, to, (node, pos) => {
        if (!node.isTextblock) return true;
        const inBlock: number[] = [];
        node.forEach((child, offset) => {
          if (child.type === hardBreak) inBlock.push(pos + 1 + offset);
        });
        const before = inBlock.filter((b) => b < from).at(-1);
        const after = inBlock.find((b) => b >= to);
        breaks.push(
          ...inBlock.filter(
            (b) => (before === undefined || b >= before) && (after === undefined || b <= after),
          ),
        );
        return false;
      });
    }
    if (breaks.length === 0) return wrapInList(listType)(state, dispatch);

    const tr = state.tr;
    // From the end, so each split leaves the positions before it where they were.
    for (const pos of breaks.sort((a, b) => b - a)) {
      tr.delete(pos, pos + 1);
      tr.split(pos);
    }
    // An end exactly at a split would move on into the next line's paragraph: keep it before.
    tr.setSelection(TextSelection.create(tr.doc, tr.mapping.map(from, 1), tr.mapping.map(to, -1)));
    const split = state.apply(tr);
    let wrapped = false;
    wrapInList(listType)(split, (wrapTr) => {
      for (const step of wrapTr.steps) tr.step(step);
      wrapped = true;
    });
    if (!wrapped) return false;
    if (dispatch) dispatch(tr.scrollIntoView());
    return true;
  };
}

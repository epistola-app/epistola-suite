// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Where a list's markers go, as the PDF puts them (#1509, rendering defaults V9): in centred or
 * right-aligned text inside the line, so they move with the text; otherwise in a column before it.
 * The class goes on the element holding the text, and `prosemirror.css` does the rest.
 */
export const LIST_MARKERS_INSIDE_CLASS = 'pm-list-markers-inside';

/** Whether text aligned [textAlign] puts its lists' markers inside the line. */
export function listMarkersInside(textAlign: unknown): boolean {
  return textAlign === 'center' || textAlign === 'right';
}

// @vitest-environment happy-dom
// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it, vi } from 'vitest';
import type { EditorView } from 'prosemirror-view';
import { ExpressionNodeView } from './ExpressionNodeView.js';
import { epistolaSchema } from './schema.js';

function chipOf(expression: string): ExpressionNodeView {
  const node = epistolaSchema.nodes.expression.create({ expression });
  return new ExpressionNodeView(node, {} as EditorView, () => 0, {
    getFieldPaths: () => [],
    getExampleData: () => ({ params: { given: 'Ada' } }),
    getPlaceholderData: () => ({ params: { given: 'Ada', missing: '<missing>' } }),
  });
}

/** What a chip of [expression] shows, once it resolved. */
async function shown(expression: string): Promise<string | null> {
  const chip = chipOf(expression);
  await vi.waitFor(() => expect(chip.dom.classList.contains('is-raw')).toBe(false));
  return chip.dom.querySelector('.expression-chip-content')!.textContent;
}

describe('an expression chip', () => {
  it('shows a value that is missing as its placeholder', async () => {
    expect(await shown('params.given')).toBe('Ada');
    expect(await shown('params.missing')).toBe('<missing>');
  });

  it('shows what an expression makes of a missing value, not of its placeholder', async () => {
    expect(await shown("$exists(params.missing) ? 'Present' : 'Missing'")).toBe('Missing');
  });

  it.each([
    "$exists(params.missing) ? 'Present' : absentField",
    'params[missing].name',
    '$count(params.missing) > 0 ? params.missing',
  ])('keeps %s as written when it gives nothing', async (expression) => {
    const chip = chipOf(expression);
    // Long enough for a chip with a value to show it.
    await shown('params.missing');
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(chip.dom.classList.contains('is-raw')).toBe(true);
  });

  it('shows the placeholder of a path however it is written', async () => {
    expect(await shown(' params.`missing` ')).toBe('<missing>');
  });
});

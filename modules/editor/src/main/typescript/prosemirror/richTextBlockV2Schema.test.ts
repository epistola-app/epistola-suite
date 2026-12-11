// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { Node as ProsemirrorNode } from 'prosemirror-model';
import {
  PLACEHOLDER_PATH_PATTERN,
  placeholderPathsIn,
  richTextBlockV2Schema,
  withoutEmptyFieldAttrs,
} from './richTextBlockV2Schema.js';

const doc = {
  type: 'doc',
  content: [
    {
      type: 'paragraph',
      content: [
        { type: 'text', text: 'Dear ' },
        { type: 'field', attrs: { path: 'case.applicant.name' } },
        { type: 'text', text: ', ' },
        {
          type: 'field',
          attrs: { path: 'amount', format: '#,##0.00', label: 'Amount', value: '€ 12' },
        },
        { type: 'field', attrs: { label: 'Reason' } },
        { type: 'field', attrs: { path: 'case.applicant.name' } },
      ],
    },
  ],
};

describe('rich text with placeholders', () => {
  it('reads a stored document and writes it back with only the attributes it had', () => {
    const node = ProsemirrorNode.fromJSON(richTextBlockV2Schema, doc);

    expect(withoutEmptyFieldAttrs(node.toJSON())).toEqual(doc);
  });

  it('names each path once, in order, and a blank none', () => {
    expect(placeholderPathsIn(doc)).toEqual(['case.applicant.name', 'amount']);
  });

  it('takes a path as the wire schema does', () => {
    expect(PLACEHOLDER_PATH_PATTERN.test('case.applicant_name2')).toBe(true);
    expect(PLACEHOLDER_PATH_PATTERN.test('decisions[].term')).toBe(true);
    expect(PLACEHOLDER_PATH_PATTERN.test('2nd')).toBe(false);
    expect(PLACEHOLDER_PATH_PATTERN.test('case..name')).toBe(false);
    expect(PLACEHOLDER_PATH_PATTERN.test('decisions[0].term')).toBe(false);
  });

  it('shows a placeholder as its value, else its label, else its path', () => {
    const field = richTextBlockV2Schema.nodes.field;
    const shown = (attrs: Record<string, string>) =>
      (field.spec.toDOM!(field.create(attrs)) as [string, unknown, string])[2];

    expect(shown({ path: 'case.reference' })).toBe('case.reference');
    expect(shown({ path: 'amount', label: 'Amount' })).toBe('Amount');
    expect(shown({ path: 'amount', label: 'Amount', value: '€ 12' })).toBe('€ 12');
    expect(shown({ label: 'Reason' })).toBe('Reason');
  });
});

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { Node as ProsemirrorNode } from 'prosemirror-model';
import {
  PLACEHOLDER_ID_PATTERN,
  idsIn,
  kindOf,
  placeholderId,
  textContentSchema,
  unknownValuesIn,
} from './textContentSchema.js';

const doc = {
  type: 'doc',
  content: [
    {
      type: 'paragraph',
      content: [
        { type: 'text', text: 'Dear ' },
        { type: 'field', attrs: { id: 'name', path: 'applicant.name' } },
        { type: 'field', attrs: { id: 'date', path: 'decisionDate', format: 'd MMMM yyyy' } },
        {
          type: 'field',
          attrs: { id: 'shout', expression: '$uppercase(x)', label: 'X', optional: true },
        },
        { type: 'field', attrs: { id: 'reason', label: 'Reason' } },
      ],
    },
  ],
};

describe("a standard text's own content", () => {
  it('reads each kind of placeholder and knows it', () => {
    const node = ProsemirrorNode.fromJSON(textContentSchema, doc);
    const kinds: string[] = [];
    node.descendants((n) => {
      if (n.type.name === 'field') kinds.push(kindOf(n.attrs));
    });
    expect(kinds).toEqual(['value', 'value', 'expression', 'blank']);
    expect([...idsIn(node)]).toEqual(['name', 'date', 'shout', 'reason']);
    expect(node.textContent).toBe('Dear [applicant.name][decisionDate][X][Reason]');
  });

  it('makes an id from a path or label, as the wire schema takes one, numbered when taken', () => {
    expect(placeholderId('applicant.name', new Set())).toBe('applicant-name');
    expect(placeholderId('decisionDate', new Set())).toBe('decision-date');
    expect(placeholderId('Reden van afwijzing', new Set())).toBe('reden-van-afwijzing');
    expect(placeholderId('Één €', new Set())).toBe('een');
    expect(placeholderId('!!', new Set())).toBe('placeholder');
    expect(placeholderId('name', new Set(['name', 'name-2']))).toBe('name-3');
    const long = placeholderId('a'.repeat(80), new Set(['a'.repeat(47)]));
    expect(long.length).toBeLessThanOrEqual(50);
    for (const id of ['applicant-name', 'decision-date', 'een', 'name-3', long]) {
      expect(PLACEHOLDER_ID_PATTERN.test(id)).toBe(true);
    }
  });
});

describe('the values a text holds that are no field of its data type', () => {
  const field = (attrs: Record<string, unknown>) => ({ type: 'field', attrs });
  const content = {
    type: 'doc',
    content: [
      {
        type: 'paragraph',
        content: [
          field({ id: 'name', path: 'applicant.name', label: 'Name' }),
          field({ id: 'ref', path: 'reference' }),
          field({ id: 'ref-2', path: 'reference', format: 'uppercase' }),
          field({ id: 'why', label: 'Reason' }),
          field({ id: 'sum', expression: '$sum(x)', label: 'Total' }),
        ],
      },
    ],
  };

  it('are the values whose path is no field, each once, named by label or else path', () => {
    expect(unknownValuesIn(content, new Set(['applicant.name']))).toEqual([
      { path: 'reference', label: 'reference' },
    ]);
  });

  it('never count blanks or expressions, and are none when every path is a field', () => {
    expect(unknownValuesIn(content, new Set(['applicant.name', 'reference']))).toEqual([]);
    expect(unknownValuesIn(null, new Set())).toEqual([]);
  });
});

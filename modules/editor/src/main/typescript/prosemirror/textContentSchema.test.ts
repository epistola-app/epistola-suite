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
  upgradeLegacyContent,
} from './textContentSchema.js';

const doc = {
  type: 'doc',
  content: [
    {
      type: 'paragraph',
      content: [
        { type: 'text', text: 'Dear ' },
        { type: 'field', attrs: { id: 'name', expression: 'applicant.name', label: 'Name' } },
        {
          type: 'field',
          attrs: {
            id: 'date',
            expression: 'decisionDate',
            label: 'Date',
            format: { type: 'date', pattern: 'd MMMM yyyy' },
          },
        },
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
    expect(kinds).toEqual(['expression', 'expression', 'expression', 'blank']);
    expect([...idsIn(node)]).toEqual(['name', 'date', 'shout', 'reason']);
    expect(node.textContent).toBe('Dear [Name][Date][X][Reason]');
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

describe('legacy content at the read boundary', () => {
  it('converts an old field into explicit settings once, preserving its id', () => {
    const old = {
      type: 'field',
      attrs: { id: 'date', path: 'decisionDate', format: 'dd-MM-yyyy' },
    };
    const converted = upgradeLegacyContent(old, [
      {
        path: 'decisionDate',
        label: 'Decision date',
        type: 'string',
        format: 'date',
        required: true,
      },
    ]);
    expect(converted).toEqual({
      type: 'field',
      attrs: {
        id: 'date',
        expression: 'decisionDate',
        label: 'Decision date',
        optional: false,
        format: { type: 'date', pattern: 'dd-MM-yyyy' },
      },
    });
    expect(upgradeLegacyContent(converted, [])).toEqual(converted);
    expect(old.attrs.path).toBe('decisionDate');
  });
});

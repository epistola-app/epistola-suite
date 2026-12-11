// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { contractPathOf, placeholdersFor, reaches, simpleFieldsOf } from './placeholder-fields.js';
import type { JsonSchema } from '../types.js';

const contract = {
  type: 'object',
  $defs: { person: { type: 'object', properties: { name: { type: 'string', title: 'Name' } } } },
  properties: {
    applicant: { $ref: '#/$defs/person' },
    reference: { type: ['string', 'null'] },
    decisions: {
      type: 'array',
      items: {
        type: 'object',
        properties: {
          amount: { type: 'number', title: 'Amount' },
          note: { $ref: 'https://epistola.app/schemas/richtext-block-v2.json' },
        },
      },
    },
    letters: {
      type: 'array',
      items: { type: 'object', properties: { salutation: { type: 'string' } } },
    },
  },
} as unknown as JsonSchema;

describe('the fields a placeholder may name', () => {
  it('lists each simple field by its path and label, through lists and local references', () => {
    expect(simpleFieldsOf(contract)).toEqual([
      { path: 'applicant.name', label: 'Name' },
      { path: 'reference', label: 'reference' },
      { path: 'decisions[].amount', label: 'Amount' },
      { path: 'letters[].salutation', label: 'salutation' },
    ]);
  });

  it('keeps those the rich text can reach: outside lists, or in its own list item', () => {
    expect(reaches('decisions[].note', 'decisions[].amount')).toBe(true);
    expect(reaches('decisions[].note', 'letters[].salutation')).toBe(false);
    expect(reaches('body', 'decisions[].amount')).toBe(false);
    expect(contractPathOf('decisions.1.note')).toBe('decisions[].note');
    expect(placeholdersFor(contract, 'decisions.1.note').map((f) => f.path)).toEqual([
      'applicant.name',
      'reference',
      'decisions[].amount',
    ]);
  });
});

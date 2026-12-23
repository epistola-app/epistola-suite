// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { DataTypeResolver } from '../data-types.js';
import { REACH } from '../data-types.fixture.js';
import type { JsonObject, JsonSchema } from '../types.js';
import {
  exampleReferences,
  insideTakenValue,
  keepExampleReferences,
} from './example-references.js';

const letter = {
  type: 'object',
  properties: {
    to: { $ref: 'epistola:dataType/shared/address' },
    copies: { type: 'array', items: { $ref: 'epistola:dataType/shared/address' } },
    name: { type: 'string' },
  },
} as unknown as JsonSchema;

const references = exampleReferences(letter, new DataTypeResolver(REACH));

describe('values an example takes from a data type example', () => {
  it("names the data type a field is, with its examples by the schema's reference", () => {
    const source = references.at('to');
    expect(source?.dataType.name).toBe('Address');
    expect(source?.examples).toEqual([
      { reference: 'epistola:dataType/shared/address#utrecht', name: 'Utrecht' },
    ]);
    expect(references.at('copies.0')?.dataType.name).toBe('Address');
  });

  it("names none for a field of its own, or one inside a data type, whose references are the data type's", () => {
    expect(references.at('name')).toBeNull();
    expect(references.at('to.postcode')).toBeNull();
    expect(references.at('nothing')).toBeNull();
  });

  it('knows a taken example, by name, and makes and detaches one', () => {
    const value = references.take('epistola:dataType/shared/address#utrecht');
    expect(value).toEqual({ $epistolaExample: 'epistola:dataType/shared/address#utrecht' });
    expect(references.taken(value)).toEqual({
      reference: 'epistola:dataType/shared/address#utrecht',
      name: 'Utrecht',
    });
    expect(references.taken({ city: 'Utrecht' })).toBeNull();
    expect(references.detach(value)).toEqual({ city: 'Utrecht', postcode: '3511 AB' });
  });

  it('keeps a taken value as it was where generation filled data in', () => {
    const taken = { $epistolaExample: 'epistola:dataType/shared/address#utrecht' };
    const original = { to: taken, copies: [taken, { city: 'Den Haag' }] } as unknown as JsonObject;
    const completed = {
      to: { $epistolaExample: taken.$epistolaExample, city: 'Filled' },
      copies: [{ city: 'Filled' }, { city: 'Den Haag', postcode: '2511 AA' }],
      name: 'Filled',
    } as unknown as JsonObject;

    expect(keepExampleReferences(original, completed)).toEqual({
      to: taken,
      copies: [taken, { city: 'Den Haag', postcode: '2511 AA' }],
      name: 'Filled',
    });
  });

  it('knows a path inside a taken value, in a field, a list item or the whole example', () => {
    const taken = { $epistolaExample: 'epistola:dataType/shared/address#utrecht' };
    const data = { to: taken, lines: [{ at: taken }], name: 'x' } as unknown as JsonObject;
    expect(insideTakenValue(data, '$.to.city')).toBe(true);
    expect(insideTakenValue(data, '$.to')).toBe(true);
    expect(insideTakenValue(data, '$.lines[0].at.city')).toBe(true);
    expect(insideTakenValue(data, '$.name')).toBe(false);
    expect(insideTakenValue(data, '$.lines[0].other')).toBe(false);
    expect(insideTakenValue(taken as unknown as JsonObject, '$.city')).toBe(true);
  });
});

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The example editor checks the keywords a contract field may carry, so an
 * author sees a broken value while typing instead of after saving. The backend
 * stays the authority; these checks must never reject what it accepts.
 */

import { describe, expect, it } from 'vitest';
import { validateDataAgainstSchema } from './validation.js';
import type { JsonObject, JsonSchema } from '../types.js';

function errorsFor(properties: Record<string, unknown>, data: JsonObject, extra = {}) {
  const schema = { type: 'object', properties, ...extra } as unknown as JsonSchema;
  return validateDataAgainstSchema(data, schema).errors;
}

describe('allowed values', () => {
  const decision = { type: 'string', enum: ['upheld', 'partly upheld', 'rejected'] };

  it('accepts a listed value', () => {
    expect(errorsFor({ decision }, { decision: 'rejected' })).toEqual([]);
  });

  it('rejects a value that is not listed, naming the allowed ones', () => {
    expect(errorsFor({ decision }, { decision: 'denied' })).toEqual([
      { path: '$.decision', message: 'must be one of: upheld, partly upheld, rejected' },
    ]);
  });

  it('compares numbers and objects by value', () => {
    const level = { type: 'integer', enum: [1, 2, 3] };
    const point = { type: 'object', enum: [{ x: 1, y: 2 }] };
    expect(errorsFor({ level, point }, { level: 2, point: { y: 2, x: 1 } })).toEqual([]);
    expect(errorsFor({ level }, { level: 4 })).toHaveLength(1);
  });

  it('checks the allowed values of list items', () => {
    const tags = { type: 'array', items: { type: 'string', enum: ['a', 'b'] } };
    expect(errorsFor({ tags }, { tags: ['a', 'c'] })).toEqual([
      { path: '$.tags[1]', message: 'must be one of: a, b' },
    ]);
  });

  it('rejects a value other than the fixed one', () => {
    const version = { type: 'string', const: 'v2' };
    expect(errorsFor({ version }, { version: 'v2' })).toEqual([]);
    expect(errorsFor({ version }, { version: 'v1' })).toEqual([
      { path: '$.version', message: 'must be v2' },
    ]);
  });
});

describe('null', () => {
  it('rejects null on an optional field that does not allow it', () => {
    expect(errorsFor({ note: { type: 'string' } }, { note: null })).toEqual([
      { path: '$.note', message: 'must not be null; leave the field out instead' },
    ]);
  });

  it('accepts null where the type allows it', () => {
    expect(errorsFor({ note: { type: ['string', 'null'] } }, { note: null })).toEqual([]);
  });

  it('accepts null in allowed values that list it', () => {
    const answer = { type: ['string', 'null'], enum: ['yes', 'no', null] };
    expect(errorsFor({ answer }, { answer: null })).toEqual([]);
  });

  it.each([
    ['its type', { type: ['string', 'null'] }],
    ['its allowed values', { type: ['string', 'null'], enum: ['yes', null] }],
    ['one of its branches', { anyOf: [{ type: 'string' }, { type: 'null' }] }],
    ['a definition', { $ref: '#/$defs/note' }],
    ['no type at all', {}],
  ])('accepts null on a required field that allows it by %s', (_name, note) => {
    const root = { required: ['note'], $defs: { note: { type: ['string', 'null'] } } };
    expect(errorsFor({ note }, { note: null }, root)).toEqual([]);
  });

  it('accepts null on a required field without a schema of its own', () => {
    expect(errorsFor({}, { note: null }, { required: ['note'] })).toEqual([]);
  });

  it('still reports a required field that may be null when it is left out', () => {
    const note = { type: ['string', 'null'] };
    expect(errorsFor({ note }, {}, { required: ['note'] })).toEqual([
      { path: '$.note', message: 'is required' },
    ]);
  });

  it('reports null on a required field once, as missing', () => {
    expect(errorsFor({ note: { type: 'string' } }, { note: null }, { required: ['note'] })).toEqual(
      [{ path: '$.note', message: 'is required' }],
    );
  });

  it('reports an empty required choice once, as missing', () => {
    const decision = { type: 'string', enum: ['upheld', 'rejected'] };
    expect(errorsFor({ decision }, { decision: '' }, { required: ['decision'] })).toEqual([
      { path: '$.decision', message: 'is required' },
    ]);
  });

  it('rejects a null list item', () => {
    expect(
      errorsFor({ tags: { type: 'array', items: { type: 'string' } } }, { tags: [null] }),
    ).toEqual([{ path: '$.tags[0]', message: 'must not be null' }]);
  });
});

describe('text length', () => {
  const code = { type: 'string', minLength: 2, maxLength: 4 };

  it('accepts a length within the bounds', () => {
    expect(errorsFor({ code }, { code: 'abc' })).toEqual([]);
  });

  it('rejects text that is too short or too long', () => {
    expect(errorsFor({ code }, { code: 'a' })).toEqual([
      { path: '$.code', message: 'must be at least 2 characters' },
    ]);
    expect(errorsFor({ code }, { code: 'abcde' })).toEqual([
      { path: '$.code', message: 'must be at most 4 characters' },
    ]);
  });

  it('counts characters, not UTF-16 units, as JSON Schema does', () => {
    expect(errorsFor({ code }, { code: '😀😀😀😀' })).toEqual([]);
  });
});

describe('patterns', () => {
  it('leaves patterns to the backend, which evaluates them with a work budget', () => {
    expect(errorsFor({ code: { type: 'string', pattern: '^\\d+$' } }, { code: 'abc' })).toEqual([]);
  });
});

describe('number bounds', () => {
  it('rejects values on or beyond an exclusive bound', () => {
    const amount = { type: 'number', exclusiveMinimum: 0, exclusiveMaximum: 100 };
    expect(errorsFor({ amount }, { amount: 50 })).toEqual([]);
    expect(errorsFor({ amount }, { amount: 0 })).toEqual([
      { path: '$.amount', message: 'must be > 0' },
    ]);
    expect(errorsFor({ amount }, { amount: 100 })).toEqual([
      { path: '$.amount', message: 'must be < 100' },
    ]);
  });

  it('ignores the boolean exclusive bounds of draft 4', () => {
    const amount = { type: 'number', minimum: 0, exclusiveMinimum: true };
    expect(errorsFor({ amount }, { amount: 1 })).toEqual([]);
  });

  it('rejects a value that is not a multiple', () => {
    const quantity = { type: 'number', multipleOf: 0.01 };
    expect(errorsFor({ quantity }, { quantity: 19.99 })).toEqual([]);
    expect(errorsFor({ quantity }, { quantity: 19.995 })).toEqual([
      { path: '$.quantity', message: 'must be a multiple of 0.01' },
    ]);
  });
});

describe('lists', () => {
  it('rejects duplicate items when items must be unique', () => {
    const tags = { type: 'array', items: { type: 'string' }, uniqueItems: true };
    expect(errorsFor({ tags }, { tags: ['a', 'b'] })).toEqual([]);
    expect(errorsFor({ tags }, { tags: ['a', 'b', 'a'] })).toEqual([
      { path: '$.tags', message: 'must not contain the same item twice' },
    ]);
  });
});

describe('fields that are not in the contract', () => {
  it('rejects them where the contract forbids extra fields', () => {
    const address = {
      type: 'object',
      properties: { city: { type: 'string' } },
      additionalProperties: false,
    };
    expect(errorsFor({ address }, { address: { city: 'Utrecht', zip: '3511' } })).toEqual([
      { path: '$.address.zip', message: 'is not a field of the contract' },
    ]);
  });

  it('rejects them at the root too', () => {
    expect(
      errorsFor(
        { name: { type: 'string' } },
        { name: 'Ada', age: 3 },
        { additionalProperties: false },
      ),
    ).toEqual([{ path: '$.age', message: 'is not a field of the contract' }]);
  });

  it.each([false, { type: 'integer' }])(
    'leaves them to the server when a pattern may describe them (additionalProperties %s)',
    (additionalProperties) => {
      const patternProperties = { '^[a-z]{2}$': { type: 'string' } };
      expect(
        errorsFor(
          { id: { type: 'string' } },
          { id: 'a', nl: 'Beste' },
          { patternProperties, additionalProperties },
        ),
      ).toEqual([]);
    },
  );

  it('checks them against the schema a typed map gives them', () => {
    const labels = { type: 'object', additionalProperties: { type: 'string' } };
    expect(errorsFor({ labels }, { labels: { nl: 'Hallo', en: 3 } })).toEqual([
      { path: '$.labels.en', message: 'must be string, got integer' },
    ]);
  });

  it('accepts them where the contract does not restrict them', () => {
    expect(errorsFor({ name: { type: 'string' } }, { name: 'Ada', age: 3 })).toEqual([]);
  });
});

describe('formats', () => {
  it('rejects a malformed UUID', () => {
    const id = { type: 'string', format: 'uuid' };
    expect(errorsFor({ id }, { id: '3f2504e0-4f89-11d3-9a0c-0305e82c3301' })).toEqual([]);
    expect(errorsFor({ id }, { id: '3f2504e0' })).toEqual([
      { path: '$.id', message: 'must be a valid UUID' },
    ]);
  });
});

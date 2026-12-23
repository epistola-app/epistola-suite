// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import type { JsonObject, JsonSchema } from '../types.js';
import { jsonSchemaToVisualSchema, visualSchemaToJsonSchema } from './conversion.js';
import {
  allowsValueRoot,
  isValueRoot,
  OBJECT_ROOT,
  toObjectRoot,
  toValueRoot,
  unwrapData,
  unwrapExamples,
  unwrapSchema,
  VALUE_FIELD_ID,
  wrapData,
  wrapDataPath,
  wrapExamples,
  wrapSchema,
} from './value-root.js';

const postcode = {
  $schema: 'http://json-schema.org/draft-07/schema#',
  type: 'string',
  pattern: '^[1-9][0-9]{3} ?[A-Z]{2}$',
  description: 'A Dutch postcode',
} as unknown as JsonSchema;

describe('value roots', () => {
  it('a contract allows only an object; anything else allows a value', () => {
    expect(allowsValueRoot(OBJECT_ROOT)).toBe(false);
    expect(allowsValueRoot(['object', 'string'])).toBe(true);
  });

  it('a root that declares another type or a $ref is a value root; an object or nothing is not', () => {
    expect(isValueRoot(postcode)).toBe(true);
    expect(isValueRoot({ type: 'array', items: { type: 'string' } } as JsonObject)).toBe(true);
    expect(isValueRoot({ type: ['string', 'null'] } as JsonObject)).toBe(true);
    expect(isValueRoot({ $ref: 'https://epistola.app/schemas/richtext-block-v1.json' })).toBe(true);
    expect(isValueRoot({ type: 'object', properties: {} } as JsonObject)).toBe(false);
    expect(isValueRoot({ type: ['object', 'null'] } as JsonObject)).toBe(false);
    expect(isValueRoot({ anyOf: [] } as JsonObject)).toBe(false);
    expect(isValueRoot(null)).toBe(false);
  });

  it('wraps a value root into one locked field and unwraps it unchanged, through the visual editor', () => {
    const wrapped = wrapSchema(postcode);
    expect(wrapped).toEqual({
      $schema: 'http://json-schema.org/draft-07/schema#',
      type: 'object',
      properties: {
        value: { type: 'string', pattern: postcode.pattern, description: 'A Dutch postcode' },
      },
      required: ['value'],
      additionalProperties: false,
    });

    const visual = jsonSchemaToVisualSchema(wrapped);
    expect(visual.fields.map((f) => f.id)).toEqual([VALUE_FIELD_ID]);
    expect(unwrapSchema(visualSchemaToJsonSchema(visual))).toEqual(postcode);
  });

  it('a list of objects at the root keeps its item fields through the visual editor', () => {
    const lines = {
      type: 'array',
      items: { type: 'object', properties: { amount: { type: 'number' } }, required: ['amount'] },
      minItems: 1,
    } as unknown as JsonSchema;
    const visual = jsonSchemaToVisualSchema(wrapSchema(lines));
    expect(unwrapSchema(visualSchemaToJsonSchema(visual))).toEqual(lines);
  });

  it('unwraps nothing once the value field is gone', () => {
    expect(unwrapSchema(null)).toBeNull();
    expect(unwrapSchema({ type: 'object', properties: {} })).toBeNull();
  });

  it("wraps each example's data under the value field and back, a missing value stored as null", () => {
    expect(wrapData('3511 AB')).toEqual({ value: '3511 AB' });
    expect(wrapData(null)).toEqual({ value: null });
    expect(wrapData(undefined)).toEqual({});
    expect(unwrapData({ value: [1, 2] })).toEqual([1, 2]);
    expect(unwrapData({})).toBeNull();

    const examples = [{ id: 'utrecht', name: 'Utrecht', data: '3511 AB' as unknown as JsonObject }];
    expect(wrapExamples(examples)[0].data).toEqual({ value: '3511 AB' });
    expect(unwrapExamples(wrapExamples(examples))).toEqual(examples);
  });

  it("names a breaking change's path under the value field", () => {
    expect(wrapDataPath('')).toBe('value');
    expect(wrapDataPath('street')).toBe('value.street');
    expect(wrapDataPath('[]')).toBe('value[]');
  });

  it('switching an object root to a value of another type keeps $schema, and back again', () => {
    const address = jsonSchemaToVisualSchema({
      $schema: 'https://json-schema.org/draft/2020-12/schema',
      type: 'object',
      properties: { city: { type: 'string' } },
    });

    const list = toValueRoot(address, 'array');
    expect(list.valueRoot).toBe(true);
    expect(list.fields.map((f) => f.id)).toEqual([VALUE_FIELD_ID]);
    expect(unwrapSchema(visualSchemaToJsonSchema(list))).toEqual({
      $schema: 'https://json-schema.org/draft/2020-12/schema',
      type: 'array',
      items: { type: 'string' },
    });

    // A value of another type goes when the root becomes an object again; $schema stays.
    const back = toObjectRoot(list);
    expect(back.valueRoot).toBeUndefined();
    expect(back.fields).toEqual([]);
    expect(visualSchemaToJsonSchema(back)).toEqual({
      $schema: 'https://json-schema.org/draft/2020-12/schema',
      type: 'object',
      properties: {},
    });
  });

  it("an object value's fields become the root's when the root becomes an object", () => {
    const wrappedObject = jsonSchemaToVisualSchema(
      wrapSchema({
        type: 'object',
        properties: { city: { type: 'string' } },
        required: ['city'],
      } as JsonObject),
    );
    const root = toObjectRoot({ ...wrappedObject, valueRoot: true });
    expect(root.fields.map((f) => [f.id, f.required])).toEqual([['field:city', true]]);
  });
});

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The keywords the detail panel edits are read into the visual model, written
 * back from it, and kept verbatim instead whenever their value is one the
 * panel's control cannot show.
 */

import { describe, expect, it } from 'vitest';
import { checkSchemaCompatibility } from './compatibility.js';
import {
  applyFieldUpdate,
  fieldToJsonSchemaProperty,
  jsonSchemaToVisualSchema,
  visualSchemaToJsonSchema,
} from './conversion.js';
import { validateSchemaFields } from './field-validation.js';
import type { JsonSchema, SchemaField } from '../types.js';

function fieldOf(property: Record<string, unknown>): SchemaField {
  const schema = { type: 'object', properties: { f: property } } as unknown as JsonSchema;
  return jsonSchemaToVisualSchema(schema).fields[0];
}

function roundTrip(property: Record<string, unknown>): unknown {
  return fieldToJsonSchemaProperty(fieldOf(property));
}

describe('keywords the panel edits', () => {
  it('reads the text rules into the model', () => {
    const field = fieldOf({
      type: 'string',
      title: 'Case reference',
      pattern: '^[A-Z]{2}-\\d+$',
      minLength: 4,
      maxLength: 40,
      enum: ['AB-1', 'CD-2'],
    });

    expect(field).toMatchObject({
      title: 'Case reference',
      pattern: '^[A-Z]{2}-\\d+$',
      minLength: 4,
      maxLength: 40,
      enum: ['AB-1', 'CD-2'],
    });
    expect(field.extraKeywords).toBeUndefined();
  });

  it('reads unique items and closed objects into the model', () => {
    expect(fieldOf({ type: 'array', items: { type: 'string' }, uniqueItems: true })).toMatchObject({
      uniqueItems: true,
    });
    const closed = fieldOf({ type: 'object', properties: {}, additionalProperties: false });
    expect(closed).toMatchObject({ rejectUnknownFields: true });
    expect(closed.extraKeywords).toBeUndefined();
  });

  it('writes every one of them back unchanged', () => {
    for (const property of [
      { type: 'string', title: 'T', pattern: '^x', minLength: 0, maxLength: 3, enum: ['x', 'xy'] },
      { type: 'number', title: 'Amount' },
      { type: 'array', items: { type: 'string' }, uniqueItems: true },
      { type: 'object', properties: {}, additionalProperties: false },
      { type: ['string', 'null'], enum: ['yes', 'no', null] },
      { type: ['integer', 'null'], minimum: 0 },
      { type: ['string', 'null'], format: 'date' },
      { type: ['boolean', 'null'] },
    ]) {
      expect(roundTrip(property), JSON.stringify(property)).toEqual(property);
    }
  });

  it('keeps a value the panel cannot show, unchanged, as another keyword', () => {
    const cases: Array<[Record<string, unknown>, string]> = [
      [
        { type: 'object', properties: {}, additionalProperties: { type: 'string' } },
        'additionalProperties',
      ],
      [{ type: 'object', properties: {}, additionalProperties: true }, 'additionalProperties'],
      [{ type: 'array', items: { type: 'string' }, uniqueItems: false }, 'uniqueItems'],
      [{ type: 'string', enum: [1, 2] }, 'enum'],
      [{ type: 'string', enum: ['a', null] }, 'enum'],
      [{ type: ['string', 'null'], enum: ['a'] }, 'enum'],
      [{ type: 'string', enum: [] }, 'enum'],
      [{ type: 'string', enum: ['', 'a'] }, 'enum'],
      [{ type: 'string', enum: [' a'] }, 'enum'],
      [{ type: 'string', enum: ['a\nb'] }, 'enum'],
      [{ type: 'string', enum: ['a', 'a'] }, 'enum'],
      [{ type: 'string', title: 5 }, 'title'],
      [{ type: 'string', minLength: -1 }, 'minLength'],
      [{ type: 'string', maxLength: 2.5 }, 'maxLength'],
      [{ type: 'integer', enum: [1, 2] }, 'enum'],
    ];
    for (const [property, keyword] of cases) {
      const field = fieldOf(property);
      expect(field.extraKeywords, JSON.stringify(property)).toHaveProperty(keyword);
      expect(roundTrip(property), JSON.stringify(property)).toEqual(property);
    }
  });

  it('reads null as allowed whichever way round the type lists it', () => {
    const field = fieldOf({ type: ['null', 'string'], format: 'date' });
    expect(field).toMatchObject({ type: 'date', nullable: true });
    expect(fieldToJsonSchemaProperty(field)).toEqual({ type: ['string', 'null'], format: 'date' });
  });
});

describe('editing them', () => {
  it('adds null to the allowed values when the field may be null, and takes it out again', () => {
    const field = fieldOf({ type: 'string', enum: ['yes', 'no'] });

    const nullable = applyFieldUpdate(field, { nullable: true });
    expect(fieldToJsonSchemaProperty(nullable)).toEqual({
      type: ['string', 'null'],
      enum: ['yes', 'no', null],
    });
    expect(fieldToJsonSchemaProperty(applyFieldUpdate(nullable, { nullable: false }))).toEqual({
      type: 'string',
      enum: ['yes', 'no'],
    });
  });

  it('writes the edited values and drops what is cleared', () => {
    const field = fieldOf({ type: 'string' });
    const edited = applyFieldUpdate(field, {
      title: 'Code',
      pattern: '^\\d+$',
      minLength: 1,
      maxLength: 9,
      enum: ['1', '2'],
    });
    expect(fieldToJsonSchemaProperty(edited)).toEqual({
      type: 'string',
      title: 'Code',
      pattern: '^\\d+$',
      minLength: 1,
      maxLength: 9,
      enum: ['1', '2'],
    });

    const cleared = applyFieldUpdate(edited, {
      title: undefined,
      pattern: undefined,
      minLength: undefined,
      maxLength: undefined,
      enum: undefined,
    });
    expect(fieldToJsonSchemaProperty(cleared)).toEqual({ type: 'string' });
  });

  it('writes unique items and closed objects', () => {
    const list = fieldOf({ type: 'array', items: { type: 'string' } });
    expect(fieldToJsonSchemaProperty(applyFieldUpdate(list, { uniqueItems: true }))).toEqual({
      type: 'array',
      items: { type: 'string' },
      uniqueItems: true,
    });
    const object = fieldOf({ type: 'object', properties: {} });
    expect(
      fieldToJsonSchemaProperty(applyFieldUpdate(object, { rejectUnknownFields: true })),
    ).toEqual({ type: 'object', properties: {}, additionalProperties: false });
  });

  it('keeps the title through a type change and drops the rules of the old type', () => {
    const field = fieldOf({
      type: 'string',
      title: 'Count',
      pattern: '^\\d+$',
      enum: ['1'],
      maxLength: 3,
    });
    const changed = applyFieldUpdate(field, { type: 'integer' });
    expect(fieldToJsonSchemaProperty(changed)).toEqual({ type: 'integer', title: 'Count' });
  });

  it('keeps null allowed through a change between types that can be null', () => {
    const field = fieldOf({ type: ['string', 'null'] });
    expect(fieldToJsonSchemaProperty(applyFieldUpdate(field, { type: 'integer' }))).toEqual({
      type: ['integer', 'null'],
    });
    expect(fieldToJsonSchemaProperty(applyFieldUpdate(field, { type: 'object' }))).toEqual({
      type: 'object',
    });
  });

  it('replaces a kept value when the panel sets the keyword', () => {
    const field = fieldOf({ type: 'string', enum: ['a', null] });
    const edited = applyFieldUpdate(field, { enum: ['b'] });
    expect(edited.extraKeywords).toBeUndefined();
    expect(fieldToJsonSchemaProperty(edited)).toEqual({ type: 'string', enum: ['b'] });
  });
});

describe('schemas with these keywords stay visual', () => {
  it('accepts a type that also allows null on a scalar field', () => {
    for (const type of ['string', 'number', 'integer', 'boolean']) {
      const schema = { type: 'object', properties: { f: { type: [type, 'null'] } } };
      expect(checkSchemaCompatibility(schema).issues, type).toEqual([]);
    }
  });

  it('still refuses other combinations of types', () => {
    for (const type of [['string', 'number'], ['object', 'null'], ['array', 'null'], ['null']]) {
      const schema = { type: 'object', properties: { f: { type } } };
      expect(checkSchemaCompatibility(schema).issues, JSON.stringify(type)).toHaveLength(1);
    }
  });

  it('round-trips a whole contract that uses them', () => {
    const schema = {
      $schema: 'http://json-schema.org/draft-07/schema#',
      type: 'object',
      properties: {
        reference: { type: 'string', title: 'Reference', pattern: '^Z-\\d+$', maxLength: 12 },
        decision: { type: ['string', 'null'], enum: ['upheld', 'rejected', null] },
        tags: { type: 'array', items: { type: 'string' }, uniqueItems: true },
        address: {
          type: 'object',
          properties: { city: { type: 'string' } },
          additionalProperties: false,
        },
      },
      required: ['reference'],
    };
    expect(checkSchemaCompatibility(schema).issues).toEqual([]);
    expect(
      visualSchemaToJsonSchema(jsonSchemaToVisualSchema(schema as unknown as JsonSchema)),
    ).toEqual(schema);
  });
});

function errorsOf(property: Record<string, unknown>): string[] {
  return validateSchemaFields([fieldOf(property)]).map((error) => error.message);
}

describe('checks on the values entered', () => {
  it('rejects a negative length entered in the panel and a maximum below the minimum', () => {
    const negative = applyFieldUpdate(fieldOf({ type: 'string' }), { minLength: -1 });
    expect(validateSchemaFields([negative]).map((error) => error.message)).toEqual([
      '"Min length" (-1) must not be negative',
    ]);
    expect(errorsOf({ type: 'string', minLength: 3, maxLength: 2 })).toEqual([
      '"Max length" (2) must not be less than "Min length" (3)',
    ]);
  });

  it('rejects a default that is not one of the allowed values', () => {
    expect(errorsOf({ type: 'string', enum: ['a', 'b'], default: 'c' })).toEqual([
      '"Default value" must be one of: a, b',
    ]);
  });

  it('rejects a default that breaks the text rules it can check', () => {
    expect(errorsOf({ type: 'string', maxLength: 2, default: 'abc' })).toEqual([
      '"Default value" must be at most 2 characters',
    ]);
  });
});

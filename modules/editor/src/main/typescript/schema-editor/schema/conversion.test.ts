// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import {
  applyFieldUpdate,
  createEmptyField,
  FIELD_TYPE_LABELS,
  generateSchemaFromData,
  getSchemaFieldPaths,
  isValidFieldName,
  jsonSchemaToVisualSchema,
  visualSchemaToJsonSchema,
} from './conversion.js';
import { RICH_TEXT_BLOCK_SCHEMA_REF, RICH_TEXT_INLINE_SCHEMA_REF } from '../types.js';
import type { JsonSchema, PrimitiveField, SchemaField, VisualSchema } from '../types.js';

describe('visualSchemaToJsonSchema', () => {
  it('converts empty visual schema', () => {
    const visual: VisualSchema = { fields: [] };
    const result = visualSchemaToJsonSchema(visual);

    expect(result.$schema).toBe('http://json-schema.org/draft-07/schema#');
    expect(result.type).toBe('object');
    expect(result.properties).toEqual({});
    expect(result.required).toBeUndefined();
  });

  it('converts primitive fields', () => {
    const visual: VisualSchema = {
      fields: [
        { id: '1', name: 'name', type: 'string', required: true },
        { id: '2', name: 'age', type: 'integer', required: false },
        { id: '3', name: 'score', type: 'number', required: true, description: 'User score' },
        { id: '4', name: 'active', type: 'boolean', required: false },
      ],
    };
    const result = visualSchemaToJsonSchema(visual);

    expect(result.properties?.name).toEqual({ type: 'string' });
    expect(result.properties?.age).toEqual({ type: 'integer' });
    expect(result.properties?.score).toEqual({ type: 'number', description: 'User score' });
    expect(result.properties?.active).toEqual({ type: 'boolean' });
    expect(result.required).toEqual(['name', 'score']);
  });

  it('converts array field with primitive items', () => {
    const visual: VisualSchema = {
      fields: [{ id: '1', name: 'tags', type: 'array', arrayItemType: 'string', required: false }],
    };
    const result = visualSchemaToJsonSchema(visual);

    expect(result.properties?.tags).toEqual({
      type: 'array',
      items: { type: 'string' },
    });
  });

  it('converts array of date / date-time items to string+format (not a bare type)', () => {
    const visual: VisualSchema = {
      fields: [
        { id: '1', name: 'holidays', type: 'array', arrayItemType: 'date', required: false },
        { id: '2', name: 'reminders', type: 'array', arrayItemType: 'datetime', required: false },
      ],
    };
    const result = visualSchemaToJsonSchema(visual);

    expect(result.properties?.holidays).toEqual({
      type: 'array',
      items: { type: 'string', format: 'date' },
    });
    expect(result.properties?.reminders).toEqual({
      type: 'array',
      items: { type: 'string', format: 'date-time' },
    });
  });

  it('round-trips an array of date-time items through both directions', () => {
    const visual: VisualSchema = {
      fields: [
        { id: '1', name: 'reminders', type: 'array', arrayItemType: 'datetime', required: false },
      ],
    };
    const back = jsonSchemaToVisualSchema(visualSchemaToJsonSchema(visual));
    const field = back.fields[0];
    expect(field.type).toBe('array');
    if (field.type === 'array') {
      expect(field.arrayItemType).toBe('datetime');
    }
  });

  it('converts array field with object items', () => {
    const visual: VisualSchema = {
      fields: [
        {
          id: '1',
          name: 'items',
          type: 'array',
          arrayItemType: 'object',
          required: true,
          nestedFields: [
            { id: 'n1', name: 'name', type: 'string', required: true },
            { id: 'n2', name: 'price', type: 'number', required: false },
          ],
        },
      ],
    };
    const result = visualSchemaToJsonSchema(visual);

    expect(result.properties?.items?.type).toBe('array');
    expect(result.properties?.items?.items?.type).toBe('object');
    expect(result.properties?.items?.items?.properties?.name).toEqual({ type: 'string' });
    expect(result.properties?.items?.items?.properties?.price).toEqual({ type: 'number' });
    expect(result.properties?.items?.items?.required).toEqual(['name']);
    expect(result.required).toEqual(['items']);
  });

  it('converts date field to string with format:date', () => {
    const visual: VisualSchema = {
      fields: [{ id: '1', name: 'birthDate', type: 'date', required: true }],
    };
    const result = visualSchemaToJsonSchema(visual);

    expect(result.properties?.birthDate).toEqual({ type: 'string', format: 'date' });
    expect(result.required).toEqual(['birthDate']);
  });

  it('converts datetime field to string with format:date-time', () => {
    const visual: VisualSchema = {
      fields: [{ id: '1', name: 'createdAt', type: 'datetime', required: true }],
    };
    const result = visualSchemaToJsonSchema(visual);

    expect(result.properties?.createdAt).toEqual({ type: 'string', format: 'date-time' });
    expect(result.required).toEqual(['createdAt']);
  });

  it('converts object field with nested fields', () => {
    const visual: VisualSchema = {
      fields: [
        {
          id: '1',
          name: 'address',
          type: 'object',
          required: false,
          nestedFields: [
            { id: 'n1', name: 'street', type: 'string', required: true },
            { id: 'n2', name: 'city', type: 'string', required: true },
          ],
        },
      ],
    };
    const result = visualSchemaToJsonSchema(visual);

    expect(result.properties?.address?.type).toBe('object');
    expect(result.properties?.address?.properties?.street).toEqual({ type: 'string' });
    expect(result.properties?.address?.properties?.city).toEqual({ type: 'string' });
    expect(result.properties?.address?.required).toEqual(['street', 'city']);
  });
});

describe('jsonSchemaToVisualSchema', () => {
  it('converts null/undefined to empty schema', () => {
    expect(jsonSchemaToVisualSchema(null)).toEqual({ fields: [] });
    expect(jsonSchemaToVisualSchema(undefined as unknown as JsonSchema)).toEqual({ fields: [] });
  });

  it('converts non-object schema to empty', () => {
    const schema = { type: 'array' } as unknown as JsonSchema;
    expect(jsonSchemaToVisualSchema(schema).fields).toEqual([]);
  });

  it('converts primitive properties', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        name: { type: 'string' },
        age: { type: 'integer', description: 'User age' },
      },
      required: ['name'],
    };
    const result = jsonSchemaToVisualSchema(schema);

    expect(result.fields).toHaveLength(2);
    expect(result.fields.find((f) => f.name === 'name')).toMatchObject({
      id: 'field:name',
      name: 'name',
      type: 'string',
      required: true,
    });
    expect(result.fields.find((f) => f.name === 'age')).toMatchObject({
      id: 'field:age',
      name: 'age',
      type: 'integer',
      required: false,
      description: 'User age',
    });
  });

  it('generates deterministic IDs based on field path', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        name: { type: 'string' },
        address: {
          type: 'object',
          properties: {
            street: { type: 'string' },
            city: { type: 'string' },
          },
        },
      },
    };
    const result1 = jsonSchemaToVisualSchema(schema);
    const result2 = jsonSchemaToVisualSchema(schema);

    // IDs are deterministic — same schema produces same IDs
    expect(result1.fields[0].id).toBe(result2.fields[0].id);
    expect(result1.fields[1].id).toBe(result2.fields[1].id);

    // IDs are path-based
    expect(result1.fields[0].id).toBe('field:name');
    expect(result1.fields[1].id).toBe('field:address');
    const addressField = result1.fields[1];
    if (addressField.type === 'object') {
      expect(addressField.nestedFields?.[0].id).toBe('field:address.street');
      expect(addressField.nestedFields?.[1].id).toBe('field:address.city');
    }
  });

  it('converts array property', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        tags: { type: 'array', items: { type: 'string' } },
      },
    };
    const result = jsonSchemaToVisualSchema(schema);
    const tagsField = result.fields[0];

    expect(tagsField.type).toBe('array');
    if (tagsField.type === 'array') {
      expect(tagsField.arrayItemType).toBe('string');
    }
  });

  it('converts array of objects', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        items: {
          type: 'array',
          items: {
            type: 'object',
            properties: {
              id: { type: 'integer' },
            },
            required: ['id'],
          },
        },
      },
    };
    const result = jsonSchemaToVisualSchema(schema);
    const itemsField = result.fields[0];

    expect(itemsField.type).toBe('array');
    if (itemsField.type === 'array') {
      expect(itemsField.arrayItemType).toBe('object');
      expect(itemsField.nestedFields).toHaveLength(1);
      expect(itemsField.nestedFields?.[0].name).toBe('id');
      expect(itemsField.nestedFields?.[0].required).toBe(true);
    }
  });

  it('converts string with format:date to date field', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        birthDate: { type: 'string', format: 'date' },
      },
      required: ['birthDate'],
    };
    const result = jsonSchemaToVisualSchema(schema);

    expect(result.fields[0]).toMatchObject({
      id: 'field:birthDate',
      name: 'birthDate',
      type: 'date',
      required: true,
    });
  });

  it('converts string with format:date-time to datetime field', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        createdAt: { type: 'string', format: 'date-time' },
      },
      required: ['createdAt'],
    };
    const result = jsonSchemaToVisualSchema(schema);

    expect(result.fields[0]).toMatchObject({
      id: 'field:createdAt',
      name: 'createdAt',
      type: 'datetime',
      required: true,
    });
    // date-time is surfaced as its own type, not a leftover string `format`.
    expect(result.fields[0]).not.toHaveProperty('format');
  });

  it('handles union types (picks first)', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        // Our schema only supports standard types, not "null"
        value: { type: ['string', 'integer'] },
      },
    };
    const result = jsonSchemaToVisualSchema(schema);

    expect(result.fields[0].type).toBe('string');
  });
});

describe('generateSchemaFromData', () => {
  it('generates schema from simple object', () => {
    const data = { name: 'John', age: 30, active: true };
    const result = generateSchemaFromData(data);

    expect(result.fields).toHaveLength(3);
    expect(result.fields.find((f) => f.name === 'name')?.type).toBe('string');
    expect(result.fields.find((f) => f.name === 'name')?.id).toBe('field:name');
    expect(result.fields.find((f) => f.name === 'age')?.type).toBe('integer');
    expect(result.fields.find((f) => f.name === 'active')?.type).toBe('boolean');
    // All fields should default to optional
    expect(result.fields.every((f) => !f.required)).toBe(true);
  });

  it('infers number vs integer correctly', () => {
    const data = { wholeNumber: 42, decimal: 3.14 };
    const result = generateSchemaFromData(data);

    expect(result.fields.find((f) => f.name === 'wholeNumber')?.type).toBe('integer');
    expect(result.fields.find((f) => f.name === 'decimal')?.type).toBe('number');
  });

  it('generates schema for arrays', () => {
    const data = { tags: ['a', 'b'], counts: [1, 2, 3] };
    const result = generateSchemaFromData(data);

    const tagsField = result.fields.find((f) => f.name === 'tags');
    const countsField = result.fields.find((f) => f.name === 'counts');

    expect(tagsField?.type).toBe('array');
    expect(countsField?.type).toBe('array');
    if (tagsField?.type === 'array') expect(tagsField.arrayItemType).toBe('string');
    if (countsField?.type === 'array') expect(countsField.arrayItemType).toBe('integer');
  });

  it('generates schema for array of objects', () => {
    const data = {
      items: [
        { name: 'Item 1', price: 100 },
        { name: 'Item 2', price: 200 },
      ],
    };
    const result = generateSchemaFromData(data);
    const itemsField = result.fields[0];

    expect(itemsField.type).toBe('array');
    if (itemsField.type === 'array') {
      expect(itemsField.arrayItemType).toBe('object');
      expect(itemsField.nestedFields).toHaveLength(2);
    }
  });

  it('generates schema for nested objects', () => {
    const data = {
      user: {
        name: 'John',
        address: { city: 'NYC' },
      },
    };
    const result = generateSchemaFromData(data);
    const userField = result.fields[0];

    expect(userField.type).toBe('object');
    if (userField.type === 'object') {
      expect(userField.nestedFields).toHaveLength(2);
    }
  });

  it('infers date from ISO date string', () => {
    const data = { birthDate: '2026-02-18', name: 'John' };
    const result = generateSchemaFromData(data);

    expect(result.fields.find((f) => f.name === 'birthDate')?.type).toBe('date');
    expect(result.fields.find((f) => f.name === 'name')?.type).toBe('string');
  });

  it('infers datetime from ISO date-time string', () => {
    const data = { createdAt: '2026-02-18T09:30:00Z', name: 'John' };
    const result = generateSchemaFromData(data);

    expect(result.fields.find((f) => f.name === 'createdAt')?.type).toBe('datetime');
    expect(result.fields.find((f) => f.name === 'name')?.type).toBe('string');
  });

  it('infers datetime from a seconds-less ISO date-time string', () => {
    // The picker and validator both accept `…Thh:mm`; inference must agree
    // rather than falling back to `string`.
    const data = { createdAt: '2026-02-18T09:30' };
    const result = generateSchemaFromData(data);

    expect(result.fields.find((f) => f.name === 'createdAt')?.type).toBe('datetime');
  });

  it('handles null values as string', () => {
    const data = { nullable: null };
    const result = generateSchemaFromData(data);

    expect(result.fields[0].type).toBe('string');
  });

  it('handles empty arrays', () => {
    const data = { empty: [] };
    const result = generateSchemaFromData(data);
    const emptyField = result.fields[0];

    expect(emptyField.type).toBe('array');
    if (emptyField.type === 'array') {
      expect(emptyField.arrayItemType).toBe('string'); // Default for empty
    }
  });
});

describe('createEmptyField', () => {
  it('creates field with default values', () => {
    const field = createEmptyField();

    expect(field.id).toBeDefined();
    expect(field.name).toBe('newField');
    expect(field.type).toBe('string');
    expect(field.required).toBe(false);
  });

  it('creates field with custom name', () => {
    const field = createEmptyField('customField');

    expect(field.name).toBe('customField');
  });

  it('generates unique IDs', () => {
    const field1 = createEmptyField();
    const field2 = createEmptyField();

    expect(field1.id).not.toBe(field2.id);
  });
});

describe('applyFieldUpdate', () => {
  it('updates primitive field name', () => {
    const field: SchemaField = { id: '1', name: 'old', type: 'string', required: false };
    const result = applyFieldUpdate(field, { name: 'new' });

    expect(result.name).toBe('new');
    expect(result.type).toBe('string');
    expect(result.id).toBe('1');
  });

  it('updates required flag', () => {
    const field: SchemaField = { id: '1', name: 'field', type: 'string', required: false };
    const result = applyFieldUpdate(field, { required: true });

    expect(result.required).toBe(true);
  });

  it('changes primitive to array type', () => {
    const field: SchemaField = { id: '1', name: 'field', type: 'string', required: false };
    const result = applyFieldUpdate(field, { type: 'array', arrayItemType: 'number' });

    expect(result.type).toBe('array');
    if (result.type === 'array') {
      expect(result.arrayItemType).toBe('number');
    }
  });

  it('changes primitive to object type', () => {
    const field: SchemaField = { id: '1', name: 'field', type: 'string', required: false };
    const result = applyFieldUpdate(field, { type: 'object' });

    expect(result.type).toBe('object');
  });

  it('changes array to primitive type', () => {
    const field: SchemaField = {
      id: '1',
      name: 'field',
      type: 'array',
      arrayItemType: 'string',
      required: false,
    };
    const result = applyFieldUpdate(field, { type: 'integer' });

    expect(result.type).toBe('integer');
    expect('arrayItemType' in result).toBe(false);
  });

  it('updates array item type', () => {
    const field: SchemaField = {
      id: '1',
      name: 'field',
      type: 'array',
      arrayItemType: 'string',
      required: false,
    };
    const result = applyFieldUpdate(field, { arrayItemType: 'object' });

    expect(result.type).toBe('array');
    if (result.type === 'array') {
      expect(result.arrayItemType).toBe('object');
    }
  });

  it('updates nested fields', () => {
    const field: SchemaField = {
      id: '1',
      name: 'obj',
      type: 'object',
      required: false,
      nestedFields: [],
    };
    const newNested: SchemaField[] = [{ id: 'n1', name: 'child', type: 'string', required: true }];
    const result = applyFieldUpdate(field, { nestedFields: newNested });

    expect(result.type).toBe('object');
    if (result.type === 'object') {
      expect(result.nestedFields).toHaveLength(1);
      expect(result.nestedFields?.[0].name).toBe('child');
    }
  });

  it('preserves existing nested fields when updating other properties', () => {
    const nested: SchemaField[] = [{ id: 'n1', name: 'child', type: 'string', required: true }];
    const field: SchemaField = {
      id: '1',
      name: 'obj',
      type: 'object',
      required: false,
      nestedFields: nested,
    };
    const result = applyFieldUpdate(field, { name: 'newName' });

    expect(result.type).toBe('object');
    if (result.type === 'object') {
      expect(result.nestedFields).toEqual(nested);
    }
  });

  it('defaults arrayItemType to string when changing to array', () => {
    const field: SchemaField = { id: '1', name: 'field', type: 'string', required: false };
    const result = applyFieldUpdate(field, { type: 'array' });

    expect(result.type).toBe('array');
    if (result.type === 'array') {
      expect(result.arrayItemType).toBe('string');
    }
  });
});

describe('getSchemaFieldPaths', () => {
  it('returns empty set for empty schema', () => {
    const schema: VisualSchema = { fields: [] };
    const paths = getSchemaFieldPaths(schema);

    expect(paths.size).toBe(0);
  });

  it('returns paths for primitive fields', () => {
    const schema: VisualSchema = {
      fields: [
        { id: '1', name: 'name', type: 'string', required: true },
        { id: '2', name: 'age', type: 'integer', required: false },
      ],
    };
    const paths = getSchemaFieldPaths(schema);

    expect(paths.has('name')).toBe(true);
    expect(paths.has('age')).toBe(true);
    expect(paths.size).toBe(2);
  });

  it('returns paths for nested object fields', () => {
    const schema: VisualSchema = {
      fields: [
        {
          id: '1',
          name: 'address',
          type: 'object',
          required: false,
          nestedFields: [
            { id: 'n1', name: 'street', type: 'string', required: true },
            { id: 'n2', name: 'city', type: 'string', required: true },
          ],
        },
      ],
    };
    const paths = getSchemaFieldPaths(schema);

    expect(paths.has('address')).toBe(true);
    expect(paths.has('address.street')).toBe(true);
    expect(paths.has('address.city')).toBe(true);
  });

  it('returns paths for array fields with bracket notation', () => {
    const schema: VisualSchema = {
      fields: [
        {
          id: '1',
          name: 'items',
          type: 'array',
          arrayItemType: 'object',
          required: false,
          nestedFields: [
            { id: 'n1', name: 'name', type: 'string', required: true },
            { id: 'n2', name: 'price', type: 'number', required: true },
          ],
        },
      ],
    };
    const paths = getSchemaFieldPaths(schema);

    expect(paths.has('items')).toBe(true);
    expect(paths.has('items[]')).toBe(true);
    expect(paths.has('items[].name')).toBe(true);
    expect(paths.has('items[].price')).toBe(true);
  });
});

describe('FIELD_TYPE_LABELS', () => {
  it('has labels for all types', () => {
    expect(FIELD_TYPE_LABELS.string).toBe('Text');
    expect(FIELD_TYPE_LABELS.number).toBe('Number');
    expect(FIELD_TYPE_LABELS.integer).toBe('Integer');
    expect(FIELD_TYPE_LABELS.boolean).toBe('Yes/No');
    expect(FIELD_TYPE_LABELS.date).toBe('Date');
    expect(FIELD_TYPE_LABELS.datetime).toBe('Date-time');
    expect(FIELD_TYPE_LABELS.richTextInline).toBe('Rich text (inline)');
    expect(FIELD_TYPE_LABELS.richTextBlock).toBe('Rich text (block)');
    expect(FIELD_TYPE_LABELS.array).toBe('List');
    expect(FIELD_TYPE_LABELS.object).toBe('Object');
  });
});

describe('richText round-trip — block', () => {
  it('emits a $ref to the block schema for richTextBlock fields', () => {
    const visual: VisualSchema = {
      fields: [
        {
          id: 'f1',
          name: 'bio',
          type: 'richTextBlock',
          required: false,
          description: 'Customer bio',
        },
      ],
    };
    const result = visualSchemaToJsonSchema(visual);
    expect(result.properties?.bio).toEqual({
      $ref: RICH_TEXT_BLOCK_SCHEMA_REF,
      description: 'Customer bio',
    });
  });

  it('hydrates a $ref to the block schema as a richTextBlock field', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        bio: { $ref: RICH_TEXT_BLOCK_SCHEMA_REF, description: 'Customer bio' },
      },
    };
    const visual = jsonSchemaToVisualSchema(schema);
    expect(visual.fields).toHaveLength(1);
    expect(visual.fields[0]).toMatchObject({
      name: 'bio',
      type: 'richTextBlock',
      description: 'Customer bio',
    });
  });

  it('round-trips an array of richTextBlock items via $ref in items', () => {
    const visual: VisualSchema = {
      fields: [
        {
          id: 'f1',
          name: 'snippets',
          type: 'array',
          arrayItemType: 'richTextBlock',
          required: false,
        },
      ],
    };
    const result = visualSchemaToJsonSchema(visual);
    expect(result.properties?.snippets).toMatchObject({
      type: 'array',
      items: { $ref: RICH_TEXT_BLOCK_SCHEMA_REF },
    });
    const restored = jsonSchemaToVisualSchema(result);
    expect(restored.fields[0]).toMatchObject({
      name: 'snippets',
      type: 'array',
      arrayItemType: 'richTextBlock',
    });
  });
});

describe('richText round-trip — inline', () => {
  it('emits a $ref to the inline schema for richTextInline fields', () => {
    const visual: VisualSchema = {
      fields: [
        {
          id: 'f1',
          name: 'greeting',
          type: 'richTextInline',
          required: false,
          description: 'Customer greeting',
        },
      ],
    };
    const result = visualSchemaToJsonSchema(visual);
    expect(result.properties?.greeting).toEqual({
      $ref: RICH_TEXT_INLINE_SCHEMA_REF,
      description: 'Customer greeting',
    });
  });

  it('hydrates a $ref to the inline schema as a richTextInline field', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        greeting: { $ref: RICH_TEXT_INLINE_SCHEMA_REF },
      },
    };
    const visual = jsonSchemaToVisualSchema(schema);
    expect(visual.fields).toHaveLength(1);
    expect(visual.fields[0]).toMatchObject({
      name: 'greeting',
      type: 'richTextInline',
    });
  });

  it('round-trips an array of richTextInline items via $ref in items', () => {
    const visual: VisualSchema = {
      fields: [
        {
          id: 'f1',
          name: 'titles',
          type: 'array',
          arrayItemType: 'richTextInline',
          required: false,
        },
      ],
    };
    const result = visualSchemaToJsonSchema(visual);
    expect(result.properties?.titles).toMatchObject({
      type: 'array',
      items: { $ref: RICH_TEXT_INLINE_SCHEMA_REF },
    });
    const restored = jsonSchemaToVisualSchema(result);
    expect(restored.fields[0]).toMatchObject({
      name: 'titles',
      type: 'array',
      arrayItemType: 'richTextInline',
    });
  });
});

describe('inferType for rich text', () => {
  it('classifies a single-paragraph doc as richTextInline', () => {
    const visual = generateSchemaFromData({
      greeting: { type: 'doc', content: [{ type: 'paragraph' }] },
    });
    expect(visual.fields[0]).toMatchObject({ name: 'greeting', type: 'richTextInline' });
  });

  it('classifies a multi-paragraph doc as richTextBlock', () => {
    const visual = generateSchemaFromData({
      bio: {
        type: 'doc',
        content: [{ type: 'paragraph' }, { type: 'paragraph' }],
      },
    });
    expect(visual.fields[0]).toMatchObject({ name: 'bio', type: 'richTextBlock' });
  });

  it('classifies a doc with a list as richTextBlock', () => {
    const visual = generateSchemaFromData({
      bio: { type: 'doc', content: [{ type: 'bullet_list' }] },
    });
    expect(visual.fields[0]).toMatchObject({ name: 'bio', type: 'richTextBlock' });
  });
});

// =============================================================================
// Constraint round-trip tests (minimum, maximum, minItems, format)
// =============================================================================

describe('constraint round-trips', () => {
  describe('visualSchemaToJsonSchema with constraints', () => {
    it('emits minimum and maximum for number fields', () => {
      const visual: VisualSchema = {
        fields: [
          { id: '1', name: 'score', type: 'number', required: false, minimum: 0, maximum: 100 },
        ],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.score).toEqual({ type: 'number', minimum: 0, maximum: 100 });
    });

    it('emits minimum and maximum for integer fields', () => {
      const visual: VisualSchema = {
        fields: [
          { id: '1', name: 'age', type: 'integer', required: false, minimum: 0, maximum: 150 },
        ],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.age).toEqual({ type: 'integer', minimum: 0, maximum: 150 });
    });

    it('emits only maximum when minimum is undefined', () => {
      const visual: VisualSchema = {
        fields: [
          { id: '1', name: 'price', type: 'number', required: false, maximum: 50 },
          { id: '2', name: 'age', type: 'integer', required: false, maximum: 120 },
        ],
      };
      expect(visualSchemaToJsonSchema(visual).properties).toEqual({
        price: { type: 'number', maximum: 50 },
        age: { type: 'integer', maximum: 120 },
      });
    });

    it('emits only minimum when maximum is undefined', () => {
      const visual: VisualSchema = {
        fields: [{ id: '1', name: 'price', type: 'number', required: false, minimum: 0 }],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.price?.minimum).toBe(0);
      expect(result.properties?.price?.maximum).toBeUndefined();
    });

    it('emits minItems for array fields', () => {
      const visual: VisualSchema = {
        fields: [
          {
            id: '1',
            name: 'items',
            type: 'array',
            arrayItemType: 'string',
            required: false,
            minItems: 1,
          },
        ],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.items?.minItems).toBe(1);
    });

    it('does not emit minItems when undefined', () => {
      const visual: VisualSchema = {
        fields: [
          { id: '1', name: 'items', type: 'array', arrayItemType: 'string', required: false },
        ],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.items?.minItems).toBeUndefined();
    });

    it('emits maxItems for array fields', () => {
      const visual: VisualSchema = {
        fields: [
          {
            id: '1',
            name: 'items',
            type: 'array',
            arrayItemType: 'string',
            required: false,
            maxItems: 5,
          },
        ],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.items?.maxItems).toBe(5);
    });

    it('emits both minItems and maxItems together', () => {
      const visual: VisualSchema = {
        fields: [
          {
            id: '1',
            name: 'items',
            type: 'array',
            arrayItemType: 'string',
            required: false,
            minItems: 1,
            maxItems: 5,
          },
        ],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.items?.minItems).toBe(1);
      expect(result.properties?.items?.maxItems).toBe(5);
    });

    it('does not emit maxItems when undefined', () => {
      const visual: VisualSchema = {
        fields: [
          { id: '1', name: 'items', type: 'array', arrayItemType: 'string', required: false },
        ],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.items?.maxItems).toBeUndefined();
    });

    it('emits format:email for string fields', () => {
      const visual: VisualSchema = {
        fields: [{ id: '1', name: 'email', type: 'string', required: false, format: 'email' }],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.email).toEqual({ type: 'string', format: 'email' });
    });

    it('emits format:date for date fields (not email)', () => {
      const visual: VisualSchema = {
        fields: [{ id: '1', name: 'created', type: 'date', required: false }],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.created).toEqual({ type: 'string', format: 'date' });
    });

    it('does not emit constraints for non-applicable types', () => {
      const visual: VisualSchema = {
        fields: [
          { id: '1', name: 'flag', type: 'boolean', required: false },
          { id: '2', name: 'obj', type: 'object', required: false },
        ],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.flag).toEqual({ type: 'boolean' });
      expect(result.properties?.obj).toEqual({ type: 'object' });
    });

    it('emits default for a string field', () => {
      const visual: VisualSchema = {
        fields: [{ id: '1', name: 'country', type: 'string', required: false, default: 'NL' }],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.country).toEqual({ type: 'string', default: 'NL' });
    });

    it('emits default for a boolean field, including false', () => {
      const visual: VisualSchema = {
        fields: [{ id: '1', name: 'active', type: 'boolean', required: false, default: false }],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.active).toEqual({ type: 'boolean', default: false });
    });

    it('emits default for a number field, including zero', () => {
      const visual: VisualSchema = {
        fields: [{ id: '1', name: 'score', type: 'number', required: false, default: 0 }],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.score).toEqual({ type: 'number', default: 0 });
    });

    it('does not emit default when undefined', () => {
      const visual: VisualSchema = {
        fields: [{ id: '1', name: 'name', type: 'string', required: false }],
      };
      const result = visualSchemaToJsonSchema(visual);
      expect(result.properties?.name).not.toHaveProperty('default');
    });
  });

  describe('jsonSchemaToVisualSchema with constraints', () => {
    it('reads minimum and maximum from number property', () => {
      const schema: JsonSchema = {
        type: 'object',
        properties: {
          score: { type: 'number', minimum: 0, maximum: 100 },
        },
      };
      const result = jsonSchemaToVisualSchema(schema);
      const field = result.fields[0] as PrimitiveField;
      expect(field.minimum).toBe(0);
      expect(field.maximum).toBe(100);
    });

    it('reads minimum from integer property', () => {
      const schema: JsonSchema = {
        type: 'object',
        properties: {
          quantity: { type: 'integer', minimum: 1 },
        },
      };
      const result = jsonSchemaToVisualSchema(schema);
      const field = result.fields[0] as PrimitiveField;
      expect(field.minimum).toBe(1);
      expect(field.maximum).toBeUndefined();
    });

    it('reads minItems from array property', () => {
      const schema: JsonSchema = {
        type: 'object',
        properties: {
          items: { type: 'array', items: { type: 'string' }, minItems: 1 },
        },
      };
      const result = jsonSchemaToVisualSchema(schema);
      const field = result.fields[0];
      expect(field.type).toBe('array');
      if (field.type === 'array') {
        expect(field.minItems).toBe(1);
      }
    });

    it('reads maxItems from array property', () => {
      const schema: JsonSchema = {
        type: 'object',
        properties: {
          items: { type: 'array', items: { type: 'string' }, maxItems: 5 },
        },
      };
      const result = jsonSchemaToVisualSchema(schema);
      const field = result.fields[0];
      expect(field.type).toBe('array');
      if (field.type === 'array') {
        expect(field.maxItems).toBe(5);
      }
    });

    it('reads format:email from string property', () => {
      const schema: JsonSchema = {
        type: 'object',
        properties: {
          email: { type: 'string', format: 'email' },
        },
      };
      const result = jsonSchemaToVisualSchema(schema);
      const field = result.fields[0] as PrimitiveField;
      expect(field.type).toBe('string');
      expect(field.format).toBe('email');
    });

    it('converts string+format:date to date type (not string+format)', () => {
      const schema: JsonSchema = {
        type: 'object',
        properties: {
          birthDate: { type: 'string', format: 'date' },
        },
      };
      const result = jsonSchemaToVisualSchema(schema);
      expect(result.fields[0].type).toBe('date');
    });

    it('does not set constraints on types that do not support them', () => {
      const schema: JsonSchema = {
        type: 'object',
        properties: {
          name: { type: 'string' },
          active: { type: 'boolean' },
        },
      };
      const result = jsonSchemaToVisualSchema(schema);
      const nameField = result.fields[0] as PrimitiveField;
      const boolField = result.fields[1] as PrimitiveField;
      expect(nameField.minimum).toBeUndefined();
      expect(nameField.maximum).toBeUndefined();
      expect(boolField.minimum).toBeUndefined();
    });

    it('reads default from a string property', () => {
      const schema: JsonSchema = {
        type: 'object',
        properties: {
          country: { type: 'string', default: 'NL' },
        },
      };
      const result = jsonSchemaToVisualSchema(schema);
      expect(result.fields[0].default).toBe('NL');
    });

    it('reads default:false from a boolean property (falsy but present)', () => {
      const schema: JsonSchema = {
        type: 'object',
        properties: {
          active: { type: 'boolean', default: false },
        },
      };
      const result = jsonSchemaToVisualSchema(schema);
      expect(result.fields[0].default).toBe(false);
    });

    it('leaves default undefined when absent', () => {
      const schema: JsonSchema = {
        type: 'object',
        properties: {
          name: { type: 'string' },
        },
      };
      const result = jsonSchemaToVisualSchema(schema);
      expect(result.fields[0].default).toBeUndefined();
    });
  });

  describe('full round-trip: visual → JSON → visual', () => {
    it('preserves numeric constraints through round-trip', () => {
      const original: VisualSchema = {
        fields: [
          { id: '1', name: 'price', type: 'number', required: true, minimum: 0, maximum: 9999.99 },
        ],
      };
      const json = visualSchemaToJsonSchema(original);
      const restored = jsonSchemaToVisualSchema(json);

      const field = restored.fields[0] as PrimitiveField;
      expect(field.name).toBe('price');
      expect(field.type).toBe('number');
      expect(field.required).toBe(true);
      expect(field.minimum).toBe(0);
      expect(field.maximum).toBe(9999.99);
    });

    it('preserves minItems through round-trip', () => {
      const original: VisualSchema = {
        fields: [
          {
            id: '1',
            name: 'tags',
            type: 'array',
            arrayItemType: 'string',
            required: false,
            minItems: 1,
          },
        ],
      };
      const json = visualSchemaToJsonSchema(original);
      const restored = jsonSchemaToVisualSchema(json);

      const field = restored.fields[0];
      expect(field.type).toBe('array');
      if (field.type === 'array') {
        expect(field.minItems).toBe(1);
      }
    });

    it('preserves minItems and maxItems together through round-trip', () => {
      const original: VisualSchema = {
        fields: [
          {
            id: '1',
            name: 'tags',
            type: 'array',
            arrayItemType: 'string',
            required: false,
            minItems: 1,
            maxItems: 5,
          },
        ],
      };
      const json = visualSchemaToJsonSchema(original);
      const restored = jsonSchemaToVisualSchema(json);

      const field = restored.fields[0];
      expect(field.type).toBe('array');
      if (field.type === 'array') {
        expect(field.minItems).toBe(1);
        expect(field.maxItems).toBe(5);
      }
    });

    it('preserves email format through round-trip', () => {
      const original: VisualSchema = {
        fields: [{ id: '1', name: 'email', type: 'string', required: false, format: 'email' }],
      };
      const json = visualSchemaToJsonSchema(original);
      const restored = jsonSchemaToVisualSchema(json);

      const field = restored.fields[0] as PrimitiveField;
      expect(field.type).toBe('string');
      expect(field.format).toBe('email');
    });

    it('preserves a default value through round-trip', () => {
      const original: VisualSchema = {
        fields: [{ id: '1', name: 'country', type: 'string', required: false, default: 'NL' }],
      };
      const json = visualSchemaToJsonSchema(original);
      const restored = jsonSchemaToVisualSchema(json);

      const field = restored.fields[0] as PrimitiveField;
      expect(field.default).toBe('NL');
    });
  });
});

// =============================================================================
// applyFieldUpdate with constraints
// =============================================================================

describe('applyFieldUpdate with constraints', () => {
  it('sets minimum on a number field', () => {
    const field: SchemaField = { id: '1', name: 'score', type: 'number', required: false };
    const result = applyFieldUpdate(field, { minimum: 0 });
    expect(result.type).toBe('number');
    expect((result as PrimitiveField).minimum).toBe(0);
  });

  it('sets maximum on a number field', () => {
    const field: SchemaField = { id: '1', name: 'score', type: 'number', required: false };
    const result = applyFieldUpdate(field, { maximum: 100 });
    expect((result as PrimitiveField).maximum).toBe(100);
  });

  it('clears minimum by setting undefined', () => {
    const field: SchemaField = {
      id: '1',
      name: 'score',
      type: 'number',
      required: false,
      minimum: 0,
    };
    const result = applyFieldUpdate(field, { minimum: undefined });
    expect((result as PrimitiveField).minimum).toBeUndefined();
  });

  it('preserves existing constraints when updating other properties', () => {
    const field: SchemaField = {
      id: '1',
      name: 'score',
      type: 'number',
      required: false,
      minimum: 0,
      maximum: 100,
    };
    const result = applyFieldUpdate(field, { name: 'newScore' });
    expect(result.name).toBe('newScore');
    expect((result as PrimitiveField).minimum).toBe(0);
    expect((result as PrimitiveField).maximum).toBe(100);
  });

  it('sets format on a string field', () => {
    const field: SchemaField = { id: '1', name: 'email', type: 'string', required: false };
    const result = applyFieldUpdate(field, { format: 'email' });
    expect((result as PrimitiveField).format).toBe('email');
  });

  it('clears format by setting undefined', () => {
    const field: SchemaField = {
      id: '1',
      name: 'email',
      type: 'string',
      required: false,
      format: 'email',
    };
    const result = applyFieldUpdate(field, { format: undefined });
    expect((result as PrimitiveField).format).toBeUndefined();
  });

  it('sets minItems on an array field', () => {
    const field: SchemaField = {
      id: '1',
      name: 'tags',
      type: 'array',
      arrayItemType: 'string',
      required: false,
    };
    const result = applyFieldUpdate(field, { minItems: 1 });
    if (result.type === 'array') {
      expect(result.minItems).toBe(1);
    }
  });

  it('clears minItems by setting undefined', () => {
    const field: SchemaField = {
      id: '1',
      name: 'tags',
      type: 'array',
      arrayItemType: 'string',
      required: false,
      minItems: 1,
    };
    const result = applyFieldUpdate(field, { minItems: undefined });
    if (result.type === 'array') {
      expect(result.minItems).toBeUndefined();
    }
  });

  it('sets maxItems on an array field', () => {
    const field: SchemaField = {
      id: '1',
      name: 'tags',
      type: 'array',
      arrayItemType: 'string',
      required: false,
    };
    const result = applyFieldUpdate(field, { maxItems: 5 });
    if (result.type === 'array') {
      expect(result.maxItems).toBe(5);
    }
  });

  it('clears maxItems by setting undefined', () => {
    const field: SchemaField = {
      id: '1',
      name: 'tags',
      type: 'array',
      arrayItemType: 'string',
      required: false,
      maxItems: 5,
    };
    const result = applyFieldUpdate(field, { maxItems: undefined });
    if (result.type === 'array') {
      expect(result.maxItems).toBeUndefined();
    }
  });

  it('preserves minItems when only maxItems is updated', () => {
    const field: SchemaField = {
      id: '1',
      name: 'tags',
      type: 'array',
      arrayItemType: 'string',
      required: false,
      minItems: 1,
    };
    const result = applyFieldUpdate(field, { maxItems: 5 });
    if (result.type === 'array') {
      expect(result.minItems).toBe(1);
      expect(result.maxItems).toBe(5);
    }
  });

  it('drops constraints when changing type from number to string', () => {
    const field: SchemaField = {
      id: '1',
      name: 'value',
      type: 'number',
      required: false,
      minimum: 0,
      maximum: 100,
    };
    const result = applyFieldUpdate(field, { type: 'string' });
    expect(result.type).toBe('string');
    // numeric constraints should not carry over
    expect((result as PrimitiveField).minimum).toBeUndefined();
    expect((result as PrimitiveField).maximum).toBeUndefined();
  });

  it('drops format when changing type from string to number', () => {
    const field: SchemaField = {
      id: '1',
      name: 'value',
      type: 'string',
      required: false,
      format: 'email',
    };
    const result = applyFieldUpdate(field, { type: 'number' });
    expect(result.type).toBe('number');
    expect((result as PrimitiveField).format).toBeUndefined();
  });

  it('sets a default value', () => {
    const field: SchemaField = { id: '1', name: 'country', type: 'string', required: false };
    const result = applyFieldUpdate(field, { default: 'NL' });
    expect(result.default).toBe('NL');
  });

  it('clears a default value by setting undefined', () => {
    const field: SchemaField = {
      id: '1',
      name: 'country',
      type: 'string',
      required: false,
      default: 'NL',
    };
    const result = applyFieldUpdate(field, { default: undefined });
    expect(result.default).toBeUndefined();
  });

  it('preserves an existing default when updating an unrelated property', () => {
    const field: SchemaField = {
      id: '1',
      name: 'country',
      type: 'string',
      required: false,
      default: 'NL',
    };
    const result = applyFieldUpdate(field, { description: 'ISO country code' });
    expect(result.default).toBe('NL');
  });

  it('drops the default value when changing type', () => {
    const field: SchemaField = {
      id: '1',
      name: 'value',
      type: 'string',
      required: false,
      default: 'hello',
    };
    const result = applyFieldUpdate(field, { type: 'number' });
    expect(result.type).toBe('number');
    expect(result.default).toBeUndefined();
  });

  it('drops minItems when changing type from array to string', () => {
    const field: SchemaField = {
      id: '1',
      name: 'value',
      type: 'array',
      arrayItemType: 'string',
      required: false,
      minItems: 1,
    };
    const result = applyFieldUpdate(field, { type: 'string' });
    expect(result.type).toBe('string');
    expect('minItems' in result).toBe(false);
  });

  it('drops maxItems when changing type from array to string', () => {
    const field: SchemaField = {
      id: '1',
      name: 'value',
      type: 'array',
      arrayItemType: 'string',
      required: false,
      maxItems: 5,
    };
    const result = applyFieldUpdate(field, { type: 'string' });
    expect(result.type).toBe('string');
    expect('maxItems' in result).toBe(false);
  });
});

// ---------------------------------------------------------------------------
// isValidFieldName
// ---------------------------------------------------------------------------

describe('isValidFieldName', () => {
  it('accepts camelCase names', () => {
    expect(isValidFieldName('firstName')).toBe(true);
  });

  it('accepts snake_case names', () => {
    expect(isValidFieldName('first_name')).toBe(true);
  });

  it('accepts names starting with underscore', () => {
    expect(isValidFieldName('_private')).toBe(true);
  });

  it('accepts single letter', () => {
    expect(isValidFieldName('x')).toBe(true);
  });

  it('accepts names with digits', () => {
    expect(isValidFieldName('field1')).toBe(true);
  });

  it('rejects names with dashes', () => {
    expect(isValidFieldName('Some-Property')).toBe(false);
  });

  it('rejects names with dots', () => {
    expect(isValidFieldName('a.b')).toBe(false);
  });

  it('rejects names starting with digit', () => {
    expect(isValidFieldName('1field')).toBe(false);
  });

  it('rejects empty string', () => {
    expect(isValidFieldName('')).toBe(false);
  });

  it('rejects names with spaces', () => {
    expect(isValidFieldName('my field')).toBe(false);
  });
});

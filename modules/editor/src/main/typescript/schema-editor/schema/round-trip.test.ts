// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * A schema the visual editor accepts must come back unchanged when nothing was
 * edited: every edit rewrites the whole schema from the visual model, so a
 * keyword the model does not carry is lost on the next save.
 */

import { describe, expect, it } from 'vitest';
import { checkSchemaCompatibility } from './compatibility.js';
import {
  applyFieldUpdate,
  jsonSchemaToVisualSchema,
  visualSchemaToJsonSchema,
} from './conversion.js';
import { executeSchemaCommand } from './commands.js';
import { RICH_TEXT_BLOCK_SCHEMA_REF, type ArrayField, type JsonSchema } from '../types.js';

function roundTrip(schema: Record<string, unknown>): JsonSchema {
  return visualSchemaToJsonSchema(jsonSchemaToVisualSchema(schema as unknown as JsonSchema));
}

function expectLossless(schema: Record<string, unknown>): void {
  expect(checkSchemaCompatibility(schema).issues).toEqual([]);
  expect(roundTrip(schema)).toEqual(schema);
}

describe('round trip of schemas the visual editor accepts', () => {
  it('keeps a typed map declared through additionalProperties on a nested object', () => {
    expectLossless({
      $schema: 'http://json-schema.org/draft-07/schema#',
      type: 'object',
      properties: {
        tags: { type: 'object', additionalProperties: { type: 'string' } },
      },
    });
  });

  it('keeps a schema-valued additionalProperties on the root', () => {
    expectLossless({
      $schema: 'http://json-schema.org/draft-07/schema#',
      type: 'object',
      properties: { name: { type: 'string' } },
      additionalProperties: { type: 'string' },
    });
  });

  it('keeps the keywords next to a rich-text reference', () => {
    expectLossless({
      $schema: 'http://json-schema.org/draft-07/schema#',
      type: 'object',
      properties: {
        body: {
          $ref: RICH_TEXT_BLOCK_SCHEMA_REF,
          title: 'Body',
          default: { type: 'doc', content: [] },
        },
      },
    });
  });

  it('keeps the declared dialect', () => {
    expectLossless({
      $schema: 'https://json-schema.org/draft/2020-12/schema',
      type: 'object',
      properties: { name: { type: 'string' } },
    });
  });

  it('does not add a dialect or additionalProperties to a schema that declared neither', () => {
    expectLossless({
      type: 'object',
      properties: { name: { type: 'string' } },
    });
  });

  it('keeps the format of the items of a list', () => {
    expectLossless({
      type: 'object',
      properties: {
        recipients: { type: 'array', items: { type: 'string', format: 'email' } },
      },
    });
  });

  it('keeps a list that does not say what its items are', () => {
    expectLossless({
      type: 'object',
      properties: { anything: { type: 'array' } },
    });
  });
});

describe('round trip of keywords the visual editor keeps without editing', () => {
  it('keeps the keywords of every kind of field, the items of lists and the root', () => {
    expectLossless({
      $schema: 'https://json-schema.org/draft/2020-12/schema',
      $id: 'https://example.com/letter.json',
      title: 'Letter',
      type: 'object',
      properties: {
        reference: {
          type: 'string',
          title: 'Reference',
          pattern: '^[A-Z]{2}-\\d+$',
          maxLength: 40,
        },
        decision: { type: 'string', enum: ['upheld', 'rejected'], 'x-label': 'Decision' },
        id: { type: 'string', format: 'uuid' },
        amount: { type: 'number', exclusiveMinimum: 0, multipleOf: 0.01, format: 'double' },
        agreed: { type: 'boolean', const: true },
        sent: { type: 'string', format: 'date', examples: ['2026-12-05'] },
        body: { $ref: RICH_TEXT_BLOCK_SCHEMA_REF, title: 'Body' },
        lines: {
          type: 'array',
          uniqueItems: true,
          items: {
            type: 'object',
            title: 'Line',
            properties: { sku: { type: 'string', minLength: 3 } },
            required: ['sku'],
            additionalProperties: false,
          },
        },
        tags: { type: 'array', items: { type: 'string', maxLength: 20 } },
        address: {
          type: 'object',
          properties: { city: { type: 'string' } },
          additionalProperties: false,
          minProperties: 1,
        },
      },
      required: ['reference'],
      additionalProperties: false,
    });
  });
});

describe('edits next to kept keywords', () => {
  const schema = {
    type: 'object',
    properties: {
      code: { type: 'string', title: 'Code', examples: ['1234'], 'x-hint': 'digits' },
      tags: { type: 'array', items: { type: 'string', title: 'Tag', maxLength: 20 } },
      anything: { type: 'array' },
    },
  } as unknown as JsonSchema;

  it('removes a description that is emptied, and keeps one the edit does not mention', () => {
    const described = {
      type: 'object',
      properties: { code: { type: 'string', description: 'Four digits' } },
    } as unknown as JsonSchema;
    const [code] = jsonSchemaToVisualSchema(described).fields;

    expect(applyFieldUpdate(code, { name: 'zip' }).description).toBe('Four digits');
    const cleared = applyFieldUpdate(code, { description: undefined });
    expect(visualSchemaToJsonSchema({ fields: [cleared] }).properties?.code).toEqual({
      type: 'string',
    });
  });

  it('keeps every kept keyword when the field is renamed', () => {
    const [code] = jsonSchemaToVisualSchema(schema).fields;
    const renamed = applyFieldUpdate(code, { name: 'postalCode' });
    expect(renamed.extraKeywords).toEqual({ examples: ['1234'], 'x-hint': 'digits' });
  });

  it('keeps only the type-independent keywords when the type changes', () => {
    const [code] = jsonSchemaToVisualSchema(schema).fields;
    const changed = applyFieldUpdate(code, { type: 'integer' });
    expect(changed.extraKeywords).toEqual({ 'x-hint': 'digits' });
  });

  it('keeps only the type-independent item keywords when the item type changes', () => {
    const tags = jsonSchemaToVisualSchema(schema).fields[1] as ArrayField;
    expect(applyFieldUpdate(tags, { minItems: 1 })).toMatchObject({
      itemExtraKeywords: { title: 'Tag', maxLength: 20 },
    });
    const changed = applyFieldUpdate(tags, { arrayItemType: 'integer' }) as ArrayField;
    expect(changed.itemExtraKeywords).toEqual({ title: 'Tag' });
  });

  it('gives a list without items the item type that is chosen', () => {
    const anything = jsonSchemaToVisualSchema(schema).fields[2] as ArrayField;
    expect(anything.itemsUnspecified).toBe(true);
    expect(applyFieldUpdate(anything, { minItems: 1 })).toMatchObject({ itemsUnspecified: true });

    const typed = applyFieldUpdate(anything, { arrayItemType: 'string' });
    expect(typed).not.toHaveProperty('itemsUnspecified');
    expect(visualSchemaToJsonSchema({ fields: [typed] }).properties?.anything).toEqual({
      type: 'array',
      items: { type: 'string' },
    });
  });

  it('keeps the root keywords through adding, editing and deleting fields', () => {
    const rooted = {
      $schema: 'https://json-schema.org/draft/2020-12/schema',
      title: 'Letter',
      type: 'object',
      properties: { name: { type: 'string' } },
      additionalProperties: false,
    } as unknown as JsonSchema;
    let visual = jsonSchemaToVisualSchema(rooted);
    visual = executeSchemaCommand(visual, { type: 'addField', parentFieldId: null, name: 'city' });
    visual = executeSchemaCommand(visual, {
      type: 'updateField',
      fieldId: visual.fields[0].id,
      updates: { description: 'Full name' },
    });
    visual = executeSchemaCommand(visual, { type: 'deleteField', fieldId: visual.fields[1].id });

    expect(visualSchemaToJsonSchema(visual)).toEqual({
      $schema: 'https://json-schema.org/draft/2020-12/schema',
      title: 'Letter',
      type: 'object',
      properties: { name: { type: 'string', description: 'Full name' } },
      additionalProperties: false,
    });
  });
});

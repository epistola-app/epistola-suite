// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { checkSchemaCompatibility } from './compatibility.js';
import { RICH_TEXT_BLOCK_SCHEMA_REF, RICH_TEXT_INLINE_SCHEMA_REF } from '../types.js';

describe('checkSchemaCompatibility — registered $ref handling', () => {
  it('accepts a property whose $ref is the inline rich-text URL', () => {
    const result = checkSchemaCompatibility({
      type: 'object',
      properties: {
        greeting: { $ref: RICH_TEXT_INLINE_SCHEMA_REF },
      },
    });
    expect(result.compatible).toBe(true);
    expect(result.issues).toHaveLength(0);
  });

  it('accepts a property whose $ref is the block rich-text URL', () => {
    const result = checkSchemaCompatibility({
      type: 'object',
      properties: {
        bio: { $ref: RICH_TEXT_BLOCK_SCHEMA_REF, description: 'Customer bio' },
      },
    });
    expect(result.compatible).toBe(true);
    expect(result.issues).toHaveLength(0);
  });

  it('flags a $ref whose URL is not registered', () => {
    const result = checkSchemaCompatibility({
      type: 'object',
      properties: {
        thing: { $ref: 'https://example.com/other.json' },
      },
    });
    expect(result.compatible).toBe(false);
    expect(result.issues.some((i) => i.feature === '$ref')).toBe(true);
  });

  it('flags a property that mixes $ref with a competing type', () => {
    const result = checkSchemaCompatibility({
      type: 'object',
      properties: {
        bio: { $ref: RICH_TEXT_BLOCK_SCHEMA_REF, type: 'string' },
      },
    });
    expect(result.compatible).toBe(false);
    expect(result.issues.some((i) => i.feature === '$ref-with-type')).toBe(true);
  });

  it('flags a property that mixes $ref with properties or items', () => {
    const result = checkSchemaCompatibility({
      type: 'object',
      properties: {
        bio: {
          $ref: RICH_TEXT_INLINE_SCHEMA_REF,
          properties: { extra: { type: 'string' } },
        },
      },
    });
    expect(result.compatible).toBe(false);
    expect(result.issues.some((i) => i.feature === '$ref-with-type')).toBe(true);
  });
});

describe('checkSchemaCompatibility', () => {
  // ===========================================================================
  // Valid / compatible schemas
  // ===========================================================================

  describe('compatible schemas', () => {
    it('accepts minimal valid schema', () => {
      const result = checkSchemaCompatibility({ type: 'object', properties: {} });
      expect(result.compatible).toBe(true);
      expect(result.issues).toHaveLength(0);
    });

    it('accepts schema with $schema and additionalProperties', () => {
      const result = checkSchemaCompatibility({
        $schema: 'http://json-schema.org/draft-07/schema#',
        type: 'object',
        properties: {},
        additionalProperties: true,
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts schema with primitive property types', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          name: { type: 'string' },
          age: { type: 'integer' },
          score: { type: 'number' },
          active: { type: 'boolean' },
        },
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts schema with required array', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          name: { type: 'string' },
        },
        required: ['name'],
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts string with format:date', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          birthDate: { type: 'string', format: 'date' },
        },
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts string with format:email', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          email: { type: 'string', format: 'email' },
        },
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts array with items', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          tags: { type: 'array', items: { type: 'string' } },
        },
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts array with object items', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          items: {
            type: 'array',
            items: {
              type: 'object',
              properties: {
                name: { type: 'string' },
                price: { type: 'number' },
              },
              required: ['name'],
            },
          },
        },
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts nested objects', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          address: {
            type: 'object',
            properties: {
              street: { type: 'string' },
              city: { type: 'string' },
            },
          },
        },
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts description on properties', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          name: { type: 'string', description: 'The user name' },
        },
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts numeric constraints (minimum, maximum)', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          age: { type: 'integer', minimum: 0, maximum: 150 },
          score: { type: 'number', minimum: 0 },
        },
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts array constraint (minItems)', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          items: { type: 'array', items: { type: 'string' }, minItems: 1 },
        },
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts array constraints (minItems and maxItems together)', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          items: { type: 'array', items: { type: 'string' }, minItems: 1, maxItems: 5 },
        },
      });
      expect(result.compatible).toBe(true);
    });

    it('accepts deeply nested compatible schema', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          level1: {
            type: 'object',
            properties: {
              level2: {
                type: 'object',
                properties: {
                  value: { type: 'string' },
                },
              },
            },
          },
        },
      });
      expect(result.compatible).toBe(true);
    });
  });

  // ===========================================================================
  // Invalid / incompatible schemas
  // ===========================================================================

  describe('non-schema inputs', () => {
    it('rejects non-object input', () => {
      expect(checkSchemaCompatibility('string')).toMatchObject({ compatible: false });
      expect(checkSchemaCompatibility(42)).toMatchObject({ compatible: false });
      expect(checkSchemaCompatibility(null)).toMatchObject({ compatible: false });
      expect(checkSchemaCompatibility([1, 2])).toMatchObject({ compatible: false });
    });
  });

  describe('root-level issues', () => {
    it('flags non-object root type', () => {
      const result = checkSchemaCompatibility({ type: 'array', items: { type: 'string' } });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === 'non-object-root')).toBe(true);
    });

    it('flags definitions, which only an import inlines', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {},
        $defs: { foo: { type: 'string' } },
      });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === '$defs')).toBe(true);
    });

    it('flags a root reference', () => {
      const result = checkSchemaCompatibility({ type: 'object', $ref: '#/$defs/root' });
      expect(result.issues.some((i) => i.feature === '$ref')).toBe(true);
    });

    it('flags a required name that has no field', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: { name: { type: 'string' } },
        required: ['name', 'email'],
      });
      expect(result.issues).toEqual([
        {
          path: '$.required',
          feature: 'required-without-property',
          description: '"email" is required but has no field of its own',
        },
      ]);
    });
  });

  describe('composition keywords', () => {
    it('flags allOf', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {},
        allOf: [{ required: ['name'] }],
      });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === 'allOf')).toBe(true);
    });

    it('flags anyOf', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {},
        anyOf: [{ type: 'object' }],
      });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === 'anyOf')).toBe(true);
    });

    it('flags oneOf', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {},
        oneOf: [{ type: 'object' }],
      });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === 'oneOf')).toBe(true);
    });

    it('flags not', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          name: { type: 'string', not: { maxLength: 0 } },
        },
      });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === 'not')).toBe(true);
    });

    it('flags if/then/else', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {},
        if: { properties: { type: { const: 'a' } } },
        then: { required: ['a'] },
        else: { required: ['b'] },
      });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === 'if')).toBe(true);
      expect(result.issues.some((i) => i.feature === 'then')).toBe(true);
      expect(result.issues.some((i) => i.feature === 'else')).toBe(true);
    });
  });

  describe('field-level issues', () => {
    it('flags $ref', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          address: { $ref: '#/$defs/Address' },
        },
      });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === '$ref')).toBe(true);
    });

    it('flags type unions', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          value: { type: ['string', 'number'] },
        },
      });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === 'type-union')).toBe(true);
    });

    it('flags a field without a type', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: { status: { enum: ['a', 'b'] } },
      });
      expect(result.issues.some((i) => i.feature === 'missing-type')).toBe(true);
    });

    it('flags a field described by true or false', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: { anything: true },
      });
      expect(result.issues.some((i) => i.feature === 'boolean-schema')).toBe(true);
    });

    it('flags patternProperties', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          data: { type: 'object', patternProperties: { '^S_': { type: 'string' } } },
        },
      });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === 'patternProperties')).toBe(true);
    });

    it('flags dependentRequired, which names other fields', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: { a: { type: 'string' }, b: { type: 'string' } },
        dependentRequired: { a: ['b'] },
      });
      expect(result.issues.some((i) => i.feature === 'dependentRequired')).toBe(true);
    });

    it('flags tuple-form items', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          pair: { type: 'array', items: [{ type: 'string' }, { type: 'number' }] },
        },
      });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === 'tuple-items')).toBe(true);
    });

    it('flags prefixItems', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          pair: { type: 'array', prefixItems: [{ type: 'string' }, { type: 'number' }] },
        },
      });
      expect(result.issues.some((i) => i.feature === 'prefixItems')).toBe(true);
    });
  });

  describe('keywords kept unchanged on their field', () => {
    it.each([
      ['enum', { type: 'string', enum: ['active', 'inactive'] }],
      ['const', { type: 'string', const: '1.0' }],
      ['pattern', { type: 'string', pattern: '^\\d{5}$' }],
      ['minLength and maxLength', { type: 'string', minLength: 1, maxLength: 100 }],
      ['exclusive bounds', { type: 'number', exclusiveMinimum: 0, exclusiveMaximum: 100 }],
      ['multipleOf', { type: 'integer', multipleOf: 5 }],
      ['title', { type: 'string', title: 'User Name' }],
      ['examples', { type: 'string', examples: ['Ada'] }],
      ['a format the panel does not offer', { type: 'string', format: 'hostname' }],
      ['a format on a number', { type: 'integer', format: 'int32' }],
      [
        'uniqueItems',
        { type: 'array', items: { type: 'string' }, maxItems: 10, uniqueItems: true },
      ],
      ['readOnly and writeOnly', { type: 'string', readOnly: true, writeOnly: false }],
      ['deprecated', { type: 'string', deprecated: true }],
      ['additionalProperties: false', { type: 'object', additionalProperties: false }],
      ['a typed map', { type: 'object', additionalProperties: { type: 'string' } }],
      ['minProperties', { type: 'object', minProperties: 1 }],
      ['contains', { type: 'array', items: { type: 'string' }, contains: { const: 'x' } }],
      ['a custom keyword', { type: 'string', 'x-label': 'Name', nullable: true }],
      ['the keywords of list items', { type: 'array', items: { type: 'string', maxLength: 5 } }],
    ])('keeps %s', (_name, field) => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: { field },
      });
      expect(result.issues).toEqual([]);
    });

    it('keeps root keywords such as title, description and additionalProperties: false', () => {
      const result = checkSchemaCompatibility({
        $schema: 'https://json-schema.org/draft/2020-12/schema',
        $id: 'https://example.com/letter.json',
        title: 'Letter',
        description: 'Data for a letter',
        type: 'object',
        properties: { name: { type: 'string' } },
        additionalProperties: false,
      });
      expect(result.issues).toEqual([]);
    });

    it('allows default', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          name: { type: 'string', default: 'unknown' },
        },
      });
      expect(result.compatible).toBe(true);
      expect(result.issues).toHaveLength(0);
    });
  });

  describe('nested issues', () => {
    it('detects issues in nested object properties', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          address: {
            type: 'object',
            properties: {
              zipCode: { type: ['string', 'number'] },
            },
          },
        },
      });
      expect(result.compatible).toBe(false);
      expect(result.issues[0].path).toBe('$.properties.address.properties.zipCode.type');
    });

    it('detects issues in array items', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          items: {
            type: 'array',
            items: {
              type: 'object',
              properties: {
                status: { oneOf: [{ type: 'string' }, { type: 'integer' }] },
              },
            },
          },
        },
      });
      expect(result.compatible).toBe(false);
      expect(result.issues.some((i) => i.feature === 'oneOf')).toBe(true);
      expect(result.issues[0].path).toContain('items');
    });

    it('detects a required name without a field in a nested object', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          data: {
            type: 'object',
            properties: { name: { type: 'string' } },
            required: ['nme'],
          },
        },
      });
      expect(result.issues.map((i) => i.path)).toEqual(['$.properties.data.required']);
    });
  });

  describe('references inside kept keywords', () => {
    it.each([
      ['a definition', '#/$defs/price', '$.properties.prices.additionalProperties.$ref'],
      ['another field', '#/properties/total', '$.properties.prices.additionalProperties.$ref'],
      ['an anchor', '#price', '$.properties.prices.additionalProperties.$ref'],
      ['another document', 'price.json', '$.properties.prices.additionalProperties.$ref'],
    ])('detects a reference to %s in the values of a map', (_name, $ref, path) => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          total: { type: 'number' },
          prices: { type: 'object', additionalProperties: { $ref } },
        },
      });
      expect(result.issues.map((i) => i.path)).toEqual([path]);
    });

    it('detects one on the root, in list items and below other keywords', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        unevaluatedProperties: { $ref: '#/$defs/a' },
        properties: {
          lines: {
            type: 'array',
            contains: { type: 'object', properties: { default: { $ref: '#/$defs/b' } } },
            items: { type: 'object', additionalProperties: { anyOf: [{ $ref: '#/$defs/c' }] } },
          },
        },
      });
      expect(result.issues.map((i) => i.path)).toEqual([
        '$.unevaluatedProperties.$ref',
        '$.properties.lines.contains.properties.default.$ref',
        '$.properties.lines.items.additionalProperties.anyOf[0].$ref',
      ]);
    });

    it('detects a dynamic reference', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: { a: { type: 'object', additionalProperties: { $dynamicRef: '#node' } } },
      });
      expect(result.issues.map((i) => i.path)).toEqual([
        '$.properties.a.additionalProperties.$dynamicRef',
      ]);
    });

    it('keeps rich text and data types, whose references name no part of the schema', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          texts: { type: 'object', additionalProperties: { $ref: RICH_TEXT_INLINE_SCHEMA_REF } },
          homes: { type: 'object', additionalProperties: { $ref: 'epistola:dataType/address' } },
        },
      });
      expect(result.issues).toEqual([]);
    });

    it('does not take data for a reference', () => {
      const data = { $ref: '#/$defs/price' };
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          a: { type: 'object', default: data, examples: [data], 'x-source': data },
          b: { type: 'object', const: data },
          c: { type: 'object', enum: [data] },
        },
      });
      expect(result.issues).toEqual([]);
    });
  });

  describe('multiple issues', () => {
    it('collects all issues from a complex schema', () => {
      const result = checkSchemaCompatibility({
        type: 'object',
        properties: {
          name: { type: ['string', 'number'] },
          status: { oneOf: [{ type: 'string' }, { type: 'integer' }] },
          score: { type: 'number', not: { const: 0 } },
        },
        $defs: { Foo: { type: 'string' } },
      });
      expect(result.issues.map((i) => i.feature)).toEqual(
        expect.arrayContaining(['$defs', 'missing-type', 'not', 'oneOf', 'type-union']),
      );
      expect(result.issues).toHaveLength(5);
    });
  });
});

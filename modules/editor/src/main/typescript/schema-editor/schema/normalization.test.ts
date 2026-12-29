// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { checkSchemaCompatibility } from './compatibility.js';
import { normalizeSchemaForVisualEditor } from './normalization.js';

describe('normalizeSchemaForVisualEditor', () => {
  it('inlines nested local references and removes definitions', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      $defs: {
        address: {
          type: 'object',
          properties: {
            city: { type: 'string' },
          },
          required: ['city'],
        },
      },
      properties: {
        addresses: {
          type: 'array',
          items: { $ref: '#/$defs/address' },
        },
      },
    });

    expect(result.issues).toEqual([]);
    expect(result.schema).toMatchObject({
      type: 'object',
      properties: {
        addresses: {
          type: 'array',
          items: {
            type: 'object',
            properties: { city: { type: 'string' } },
            required: ['city'],
          },
        },
      },
    });
    expect(result.schema).not.toHaveProperty('$defs');
    expect(checkSchemaCompatibility(result.schema).compatible).toBe(true);
  });

  it('flattens compatible allOf object composition', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      properties: {
        contact: {
          type: 'object',
          properties: { name: { type: 'string' } },
          required: ['name'],
          allOf: [
            {
              type: 'object',
              properties: { email: { type: 'string', format: 'email' } },
              required: ['email'],
            },
          ],
        },
      },
    });

    expect(result.issues).toEqual([]);
    expect(result.schema?.properties?.contact).toEqual({
      type: 'object',
      properties: {
        name: { type: 'string' },
        email: { type: 'string', format: 'email' },
      },
      required: ['name', 'email'],
    });
  });

  it('merges allOf numeric bounds by narrowing (max/maxItems take the min, min/minItems take the max)', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      properties: {
        tags: {
          type: 'array',
          items: { type: 'string' },
          minItems: 1,
          maxItems: 10,
          allOf: [{ type: 'array', items: { type: 'string' }, minItems: 3, maxItems: 5 }],
        },
      },
    });

    expect(result.issues).toEqual([]);
    expect(result.schema?.properties?.tags).toEqual({
      type: 'array',
      items: { type: 'string' },
      minItems: 3,
      maxItems: 5,
    });
  });

  it('retains reference sibling annotations while inlining', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      $defs: {
        address: {
          type: 'object',
          description: 'Generic address',
          properties: { city: { type: 'string' } },
        },
      },
      properties: {
        postalAddress: {
          $ref: '#/$defs/address',
          description: 'Postal address',
        },
      },
    });

    expect(result.issues).toEqual([]);
    expect(result.schema?.properties?.postalAddress).toMatchObject({
      type: 'object',
      description: 'Postal address',
      properties: { city: { type: 'string' } },
    });
  });

  it('collapses single-member compositions and type unions', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      properties: {
        name: {
          anyOf: [{ type: ['string'] }],
        },
      },
    });

    expect(result.issues).toEqual([]);
    expect(result.schema?.properties?.name).toEqual({ type: 'string' });
  });

  it('rejects multi-branch unions instead of weakening their semantics', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      properties: {
        subject: {
          oneOf: [
            { type: 'object', properties: { personName: { type: 'string' } } },
            { type: 'object', properties: { organizationName: { type: 'string' } } },
          ],
        },
      },
    });

    expect(result.schema).toBeNull();
    expect(result.issues).toEqual(
      expect.arrayContaining([expect.objectContaining({ path: '$.properties.subject.oneOf' })]),
    );
  });

  it('rejects nullable unions instead of silently dropping null', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      properties: {
        address: {
          anyOf: [{ type: 'null' }, { type: 'object', properties: { city: { type: 'string' } } }],
        },
      },
    });

    expect(result.schema).toBeNull();
    expect(result.issues.some((issue) => issue.feature === 'anyOf')).toBe(true);
  });

  it('rejects arrays directly containing arrays because the visual model cannot round-trip them', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      properties: {
        matrix: {
          type: 'array',
          items: {
            type: 'array',
            items: { type: 'string' },
          },
        },
      },
    });

    expect(result.schema).toBeNull();
    expect(result.issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          path: '$.properties.matrix.items.type',
          feature: 'nested-array',
        }),
      ]),
    );
  });

  it('rejects unconstrained properties that have no visual field type', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      properties: {
        anything: {},
      },
    });

    expect(result.schema).toBeNull();
    expect(result.issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          path: '$.properties.anything.type',
          feature: 'missing-type',
        }),
      ]),
    );
  });

  it('rejects recursive references with a useful path', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      $defs: {
        node: {
          type: 'object',
          properties: {
            child: { $ref: '#/$defs/node' },
          },
        },
      },
      properties: {
        root: { $ref: '#/$defs/node' },
      },
    });

    expect(result.schema).toBeNull();
    expect(result.issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          path: '$.$defs.node.properties.child.$ref',
          feature: 'recursive-ref',
        }),
      ]),
    );
  });

  it('rejects a reference it keeps, as the definition it names is removed', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      $defs: {
        price: { type: 'number', minimum: 0 },
        prices: { type: 'object', additionalProperties: { $ref: '#/$defs/price' } },
      },
      properties: { prices: { $ref: '#/$defs/prices' } },
    });

    expect(result.schema).toBeNull();
    expect(result.issues.map((issue) => issue.path)).toEqual([
      '$.properties.prices.additionalProperties.$ref',
    ]);
  });

  it('rejects conflicting allOf assertions', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      properties: {
        value: {
          allOf: [{ type: 'string' }, { type: 'integer' }],
        },
      },
    });

    expect(result.schema).toBeNull();
    expect(result.issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          path: '$.properties.value.type',
          feature: 'composition-conflict',
        }),
      ]),
    );
  });

  it('does not merge a member that forbids the fields another member adds', () => {
    // The first member rejects `b`; merged into one object, `b` would be allowed.
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      allOf: [
        { type: 'object', properties: { a: { type: 'string' } }, additionalProperties: false },
        { type: 'object', properties: { b: { type: 'string' } } },
      ],
    });

    expect(result.schema).toBeNull();
    expect(result.issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ path: '$', feature: 'composition-additional-properties' }),
      ]),
    );
  });

  it('merges a member that restricts extra fields when the others add none', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      allOf: [
        {
          type: 'object',
          properties: { a: { type: 'string' }, b: { type: 'string' } },
          additionalProperties: false,
        },
        { type: 'object', required: ['b'] },
      ],
    });

    expect(result.issues).toEqual([]);
    expect(result.schema).toEqual({
      type: 'object',
      properties: { a: { type: 'string' }, b: { type: 'string' } },
      additionalProperties: false,
      required: ['b'],
    });
  });

  it('merges text and number bounds by narrowing, and keeps one title', () => {
    const result = normalizeSchemaForVisualEditor({
      type: 'object',
      properties: {
        code: {
          allOf: [
            { type: 'string', title: 'Code', minLength: 2, maxLength: 10 },
            { type: 'string', title: 'Postal code', minLength: 4, maxLength: 6 },
          ],
        },
        amount: {
          allOf: [
            { type: 'number', exclusiveMinimum: 0, exclusiveMaximum: 100 },
            { type: 'number', exclusiveMinimum: 5, exclusiveMaximum: 50 },
          ],
        },
      },
    });

    expect(result.issues).toEqual([]);
    expect(result.schema?.properties).toEqual({
      code: { type: 'string', title: 'Postal code', minLength: 4, maxLength: 6 },
      amount: { type: 'number', exclusiveMinimum: 5, exclusiveMaximum: 50 },
    });
  });

  describe('keywords beside a reference', () => {
    const beside = ($schema: string | undefined, siblings: Record<string, unknown>) =>
      normalizeSchemaForVisualEditor({
        ...($schema ? { $schema } : {}),
        type: 'object',
        definitions: { code: { type: 'string', maxLength: 50 } },
        properties: { code: { $ref: '#/definitions/code', ...siblings } },
      });

    it.each([
      'http://json-schema.org/draft-04/schema#',
      'http://json-schema.org/draft-06/schema#',
      'http://json-schema.org/draft-07/schema#',
    ])('rejects a rule the dialect ignores there: %s', ($schema) => {
      const result = beside($schema, { maxLength: 5 });

      expect(result.schema).toBeNull();
      expect(result.issues.map(({ path, feature }) => ({ path, feature }))).toEqual([
        { path: '$.properties.code.maxLength', feature: 'ref-sibling' },
      ]);
    });

    it.each([
      undefined,
      'https://json-schema.org/draft/2019-09/schema',
      'https://json-schema.org/draft/2020-12/schema',
    ])('applies the rule where the dialect does: %s', ($schema) => {
      const result = beside($schema, { maxLength: 5 });

      expect(result.issues).toEqual([]);
      expect(result.schema?.properties?.code).toEqual({ type: 'string', maxLength: 5 });
    });

    it('keeps annotations and extensions in Draft 7, as they constrain no data', () => {
      const annotations = { title: 'Code', description: 'A code', default: 'x', 'x-hint': 'y' };
      const result = beside('http://json-schema.org/draft-07/schema#', annotations);

      expect(result.issues).toEqual([]);
      expect(result.schema?.properties?.code).toEqual({
        type: 'string',
        maxLength: 50,
        ...annotations,
      });
    });

    it('keeps a Draft 7 root that is only a reference with its definitions', () => {
      const result = normalizeSchemaForVisualEditor({
        $schema: 'http://json-schema.org/draft-07/schema#',
        $id: 'https://example.com/letter.json',
        $ref: '#/definitions/letter',
        definitions: { letter: { type: 'object', properties: { a: { type: 'string' } } } },
      });

      expect(result.issues).toEqual([]);
      expect(result.schema?.properties).toEqual({ a: { type: 'string' } });
    });
  });
});

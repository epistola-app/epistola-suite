// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { formatValidationErrors, validateDataAgainstSchema } from './validation.js';
import { RICH_TEXT_BLOCK_SCHEMA_REF, RICH_TEXT_INLINE_SCHEMA_REF } from '../types.js';
import type { JsonObject, JsonSchema } from '../types.js';

describe('validateDataAgainstSchema', () => {
  it('returns valid for null schema', () => {
    const data: JsonObject = { name: 'John' };

    const result = validateDataAgainstSchema(data, null);

    expect(result.valid).toBe(true);
    expect(result.errors).toHaveLength(0);
  });

  it('returns valid for non-object schema', () => {
    const data: JsonObject = { name: 'John' };
    const schema = { type: 'array' } as unknown as JsonSchema;

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(true);
  });

  it('validates required fields', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        name: { type: 'string' },
        email: { type: 'string' },
      },
      required: ['name', 'email'],
    };
    const data: JsonObject = { name: 'John' };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors).toHaveLength(1);
    expect(result.errors[0].path).toBe('$.email');
    expect(result.errors[0].message).toBe('is required');
  });

  it('validates string type', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        name: { type: 'string' },
      },
    };
    const data: JsonObject = { name: 123 };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].message).toContain('must be string');
  });

  it('validates number type', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        price: { type: 'number' },
      },
    };
    const data: JsonObject = { price: 'expensive' };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].message).toContain('must be number');
  });

  it('validates integer type', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        count: { type: 'integer' },
      },
    };
    const data: JsonObject = { count: 3.14 };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].message).toContain('must be integer');
  });

  it('allows integer for number type', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        value: { type: 'number' },
      },
    };
    const data: JsonObject = { value: 42 };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(true);
  });

  it('validates boolean type', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        active: { type: 'boolean' },
      },
    };
    const data: JsonObject = { active: 'yes' };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].message).toContain('must be boolean');
  });

  it('validates array type', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        items: { type: 'array', items: { type: 'string' } },
      },
    };
    const data: JsonObject = { items: 'not-an-array' };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].message).toContain('must be array');
  });

  it('validates array items', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        numbers: { type: 'array', items: { type: 'integer' } },
      },
    };
    const data: JsonObject = { numbers: [1, 'two', 3] };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].path).toBe('$.numbers[1]');
  });

  it('validates nested objects', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        user: {
          type: 'object',
          properties: {
            name: { type: 'string' },
          },
          required: ['name'],
        },
      },
    };
    const data: JsonObject = { user: {} };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].path).toBe('$.user.name');
  });

  it('validates deeply nested objects', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        level1: {
          type: 'object',
          properties: {
            level2: {
              type: 'object',
              properties: {
                value: { type: 'integer' },
              },
            },
          },
        },
      },
    };
    const data: JsonObject = { level1: { level2: { value: 'not-int' } } };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].path).toBe('$.level1.level2.value');
  });

  it('validates required fields through references, compositions, and partial unions', () => {
    const schema: JsonSchema = {
      type: 'object',
      $defs: {
        contact: {
          type: 'object',
          properties: { email: { type: 'string', format: 'email' } },
          required: ['email'],
        },
        organization: {
          type: 'object',
          allOf: [{ $ref: '#/$defs/contact' }],
          properties: {
            organizationName: { type: 'string' },
            registrationNumber: { type: 'string' },
          },
          required: ['organizationName', 'registrationNumber'],
        },
      },
      properties: {
        subject: {
          oneOf: [
            {
              type: 'object',
              properties: { firstName: { type: 'string' } },
              required: ['firstName'],
            },
            { $ref: '#/$defs/organization' },
          ],
        },
      },
    };

    const result = validateDataAgainstSchema(
      { subject: { organizationName: 'Epistola', registrationNumber: '', email: '' } },
      schema,
    );

    expect(result.valid).toBe(false);
    expect(result.errors).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ path: '$.subject.registrationNumber' }),
        expect.objectContaining({ path: '$.subject.email' }),
      ]),
    );
  });

  it('allows null on a non-required field only where its type allows null, as the backend does', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        optional: { type: 'string' },
        nullable: { type: ['string', 'null'] },
      },
    };

    expect(validateDataAgainstSchema({ nullable: null }, schema).valid).toBe(true);
    expect(validateDataAgainstSchema({ optional: null }, schema).errors).toEqual([
      { path: '$.optional', message: 'must not be null; leave the field out instead' },
    ]);
  });

  it('flags null on a required field as missing', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        name: { type: 'string' },
      },
      required: ['name'],
    };
    const data: JsonObject = { name: null };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].path).toBe('$.name');
    expect(result.errors[0].message).toBe('is required');
  });

  it('flags empty string on a required field as missing', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        name: { type: 'string' },
      },
      required: ['name'],
    };
    const data: JsonObject = { name: '' };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].path).toBe('$.name');
    expect(result.errors[0].message).toBe('is required');
  });

  it('flags null on a required nested field as missing', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        address: {
          type: 'object',
          properties: {
            city: { type: 'string' },
          },
          required: ['city'],
        },
      },
    };
    const data: JsonObject = { address: { city: null } };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].path).toBe('$.address.city');
    expect(result.errors[0].message).toBe('is required');
  });

  it('validates date format (string with format:date)', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        birthDate: { type: 'string', format: 'date' },
      },
    };
    const valid = validateDataAgainstSchema({ birthDate: '2026-02-18' }, schema);
    expect(valid.valid).toBe(true);

    const invalid = validateDataAgainstSchema({ birthDate: 'not-a-date' }, schema);
    expect(invalid.valid).toBe(false);
    expect(invalid.errors[0].message).toContain('valid date');
  });

  // Mirror of the backend corpus in
  // `SchemaCompatibilityTest.DateTimeFormatTest` — these two validators (plus
  // the renderer's `JsonataEvaluator.parseDateTime`) must accept/reject the
  // same date-time strings. Keep the two lists in sync when either changes.
  describe('date-time format (string with format:date-time)', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        at: { type: 'string', format: 'date-time' },
      },
    };
    const isValid = (value: string) => validateDataAgainstSchema({ at: value }, schema).valid;

    it.each([
      '2026-06-24T14:14:10', // naive, with seconds
      '2026-06-24T14:14:10Z', // offset-bearing instant
      '2026-06-24T14:14:10+02:00',
      '2026-06-24T14:14', // naive, without seconds (the P1 case: backend + renderer accept this)
      '2026-06-24T14:14:10.123Z', // fractional seconds when seconds present
    ])('accepts %s', (value) => {
      expect(isValid(value)).toBe(true);
    });

    it.each([
      'not a date',
      '2026-06-24T14:14.123Z', // fractional seconds without seconds
      '2026-06-24t14:14:10', // lowercase t — render-time parsing is case-sensitive
      '2026-06-24T14:14:10z', // lowercase z
    ])('rejects %s', (value) => {
      expect(isValid(value)).toBe(false);
    });
  });

  describe('numeric range (minimum/maximum)', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        score: { type: 'number', minimum: 0, maximum: 100 },
      },
    };

    it('accepts a value within range', () => {
      expect(validateDataAgainstSchema({ score: 50 }, schema).valid).toBe(true);
    });

    it('accepts a value at the boundary', () => {
      expect(validateDataAgainstSchema({ score: 0 }, schema).valid).toBe(true);
      expect(validateDataAgainstSchema({ score: 100 }, schema).valid).toBe(true);
    });

    it('rejects a value below minimum', () => {
      const result = validateDataAgainstSchema({ score: -1 }, schema);
      expect(result.valid).toBe(false);
      expect(result.errors[0].message).toContain('>= 0');
    });

    it('rejects a value above maximum', () => {
      const result = validateDataAgainstSchema({ score: 101 }, schema);
      expect(result.valid).toBe(false);
      expect(result.errors[0].message).toContain('<= 100');
    });
  });

  it('allows empty string on a non-required field', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        nickname: { type: 'string' },
      },
    };
    const data: JsonObject = { nickname: '' };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(true);
  });

  it('handles union types (picks first matching)', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        value: { type: ['string', 'integer'] },
      },
    };

    expect(validateDataAgainstSchema({ value: 'text' }, schema).valid).toBe(true);
    expect(validateDataAgainstSchema({ value: 42 }, schema).valid).toBe(true);
    expect(validateDataAgainstSchema({ value: true }, schema).valid).toBe(false);
  });

  it('returns valid for data with extra properties', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        name: { type: 'string' },
      },
    };
    const data: JsonObject = { name: 'John', extra: 'field' };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(true);
  });

  it('flags an array with more items than maxItems', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        children: { type: 'array', items: { type: 'string' }, maxItems: 2 },
      },
    };
    const data: JsonObject = { children: ['a', 'b', 'c'] };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].path).toBe('$.children');
    expect(result.errors[0].message).toContain('at most 2 items');
  });

  it('flags an array with fewer items than minItems', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        children: { type: 'array', items: { type: 'string' }, minItems: 2 },
      },
    };
    const data: JsonObject = { children: ['a'] };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].path).toBe('$.children');
    expect(result.errors[0].message).toContain('at least 2 items');
  });

  it('allows an array within minItems/maxItems bounds', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        children: { type: 'array', items: { type: 'string' }, minItems: 1, maxItems: 2 },
      },
    };
    const data: JsonObject = { children: ['a', 'b'] };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(true);
  });

  it('validates complex nested structure', () => {
    const schema: JsonSchema = {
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
      required: ['items'],
    };
    const data: JsonObject = {
      items: [
        { name: 'Item 1', price: 100 },
        { price: 200 }, // missing name
      ],
    };

    const result = validateDataAgainstSchema(data, schema);

    expect(result.valid).toBe(false);
    expect(result.errors[0].path).toBe('$.items[1].name');
  });
});

describe('formatValidationErrors', () => {
  it('formats errors as path: message', () => {
    const errors = [
      { path: '$.name', message: 'is required' },
      { path: '$.age', message: 'must be integer' },
    ];

    const formatted = formatValidationErrors(errors);

    expect(formatted).toEqual(['$.name: is required', '$.age: must be integer']);
  });

  it('returns empty array for no errors', () => {
    const formatted = formatValidationErrors([]);

    expect(formatted).toEqual([]);
  });
});

describe('rich-text block $ref shape check', () => {
  const schema: JsonSchema = {
    type: 'object',
    properties: {
      bio: { $ref: RICH_TEXT_BLOCK_SCHEMA_REF },
    },
  };

  it('accepts a doc-shaped value', () => {
    const result = validateDataAgainstSchema({ bio: { type: 'doc', content: [] } }, schema);
    expect(result.valid).toBe(true);
  });

  it('rejects a plain string for a richTextBlock field', () => {
    const result = validateDataAgainstSchema(
      { bio: 'just a string' as unknown as JsonObject },
      schema,
    );
    expect(result.valid).toBe(false);
    expect(result.errors[0].message).toMatch(/rich-text document/);
  });

  it('rejects an array for a richTextBlock field', () => {
    const result = validateDataAgainstSchema(
      { bio: [{ type: 'doc' }] as unknown as JsonObject },
      schema,
    );
    expect(result.valid).toBe(false);
  });

  it('rejects an object that is not type doc', () => {
    const result = validateDataAgainstSchema({ bio: { type: 'paragraph', content: [] } }, schema);
    expect(result.valid).toBe(false);
  });
});

describe('rich-text inline $ref shape check', () => {
  const schema: JsonSchema = {
    type: 'object',
    properties: {
      greeting: { $ref: RICH_TEXT_INLINE_SCHEMA_REF },
    },
  };

  const docOf = (content: unknown[]) => ({ greeting: { type: 'doc', content } });

  it('accepts a single-paragraph doc', () => {
    const result = validateDataAgainstSchema(docOf([{ type: 'paragraph' }]), schema);
    expect(result.valid).toBe(true);
  });

  it('rejects an empty content array', () => {
    const result = validateDataAgainstSchema(docOf([]), schema);
    expect(result.valid).toBe(false);
    expect(result.errors[0].message).toMatch(/exactly one paragraph/);
  });

  it('rejects multiple paragraphs', () => {
    const result = validateDataAgainstSchema(
      docOf([{ type: 'paragraph' }, { type: 'paragraph' }]),
      schema,
    );
    expect(result.valid).toBe(false);
    expect(result.errors[0].message).toMatch(/exactly one paragraph/);
  });

  it('rejects a non-paragraph block (bullet_list)', () => {
    const result = validateDataAgainstSchema(docOf([{ type: 'bullet_list' }]), schema);
    expect(result.valid).toBe(false);
    expect(result.errors[0].message).toMatch(/single paragraph node/);
  });

  it('rejects a plain string for a richTextInline field', () => {
    const result = validateDataAgainstSchema(
      { greeting: 'just a string' as unknown as JsonObject },
      schema,
    );
    expect(result.valid).toBe(false);
    expect(result.errors[0].message).toMatch(/inline rich-text document/);
  });
});

describe('rules beside a reference', () => {
  const withDialect = ($schema: string) =>
    ({
      $schema,
      type: 'object',
      properties: { code: { $ref: '#/definitions/code', maxLength: 5 } },
      definitions: { code: { type: 'string', maxLength: 50 } },
    }) as unknown as JsonSchema;
  const data = { code: 'ten chars.' };

  it('are ignored in Draft 7, as the server does', () => {
    const schema = withDialect('http://json-schema.org/draft-07/schema#');
    expect(validateDataAgainstSchema(data, schema).errors).toEqual([]);
  });

  it('apply in 2020-12', () => {
    const schema = withDialect('https://json-schema.org/draft/2020-12/schema');
    expect(validateDataAgainstSchema(data, schema).valid).toBe(false);
  });
});

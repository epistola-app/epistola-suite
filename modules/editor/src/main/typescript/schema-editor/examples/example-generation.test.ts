// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import {
  RICH_TEXT_INLINE_SCHEMA_REF,
  type JsonObject,
  type JsonSchema,
  type JsonValue,
} from '../types.js';
import { validateDataAgainstSchema } from '../schema/validation.js';
import { applySchemaDefaults, completeExampleFromSchema } from './example-generation.js';
import { createSemanticExampleValues } from './semantic-example-values.js';

function complete(schema: JsonSchema, existing: JsonObject) {
  return completeExampleFromSchema(schema, existing, createSemanticExampleValues('test-example'));
}

describe('completeExampleFromSchema', () => {
  it('fills in what the items of a list that is a default value lack', () => {
    const schema = {
      type: 'object',
      properties: {
        people: {
          type: 'array',
          default: [{ name: 'Ada' }],
          items: {
            type: 'object',
            properties: { name: { type: 'string' }, active: { type: 'boolean' } },
          },
        },
      },
    } as JsonSchema;

    expect(completeExampleFromSchema(schema, {})).toEqual({
      people: [{ name: 'Ada', active: false }],
    });
  });

  it('keeps generic schema completion independent from semantic providers', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: { name: { type: 'string' }, active: { type: 'boolean' } },
    };

    expect(completeExampleFromSchema(schema, {})).toEqual({
      name: 'Example value',
      active: false,
    });
  });

  it('generates deterministic values that respect schema hints and constraints', () => {
    const schema: JsonSchema = {
      type: 'object',
      required: ['name', 'status', 'createdOn', 'amount', 'active'],
      properties: {
        name: { type: 'string', minLength: 15 },
        status: { type: 'string', enum: ['draft', 'final'] },
        country: { type: 'string', default: 'NL' },
        createdOn: { type: 'string', format: 'date' },
        updatedAt: { type: 'string', format: 'date-time' },
        email: { type: 'string', format: 'email' },
        website: { type: 'string', format: 'uri' },
        amount: { type: 'number', minimum: 2.5 },
        count: { type: 'integer', exclusiveMinimum: 3 },
        active: { type: 'boolean' },
      },
    };

    const generated = complete(schema, {});

    expect(generated.name).not.toBe('Example valuexx');
    expect((generated.name as string).length).toBeGreaterThanOrEqual(15);
    expect(generated).toMatchObject({
      status: 'draft',
      country: 'NL',
      createdOn: '2024-01-01',
      updatedAt: '2024-01-01T12:00:00Z',
      amount: 125.5,
      count: 4,
      active: true,
    });
    expect(generated.email).toMatch(/@example\.(com|net|org)$/);
    expect(() => new URL(generated.website as string)).not.toThrow();
    expect(complete(schema, {})).toEqual(generated);
    expect(validateDataAgainstSchema(generated, schema).valid).toBe(true);
  });

  it('preserves authored values while completing nested objects and arrays', () => {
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
          required: ['street', 'city'],
        },
        contacts: {
          type: 'array',
          minItems: 2,
          items: {
            type: 'object',
            properties: {
              label: { type: 'string' },
              preferred: { type: 'boolean' },
            },
            required: ['label', 'preferred'],
          },
        },
      },
    };

    const generated = complete(schema, {
      name: 'Authored name',
      address: { city: 'Amsterdam' },
      contacts: [{ label: 'Personal' }],
      custom: 'keep me',
    });

    expect(generated).toMatchObject({
      name: 'Authored name',
      address: { street: expect.any(String), city: 'Amsterdam' },
      custom: 'keep me',
    });
    const contacts = generated.contacts as JsonValue[];
    expect(contacts.length).toBeGreaterThanOrEqual(2);
    expect(contacts.length).toBeLessThanOrEqual(3);
    expect(contacts[0]).toEqual({ label: 'Personal', preferred: false });
    for (const [index, contact] of contacts.slice(1).entries()) {
      expect(contact).toEqual({ label: `Example label ${index + 2}`, preferred: false });
    }
    expect(validateDataAgainstSchema(generated, schema).valid).toBe(true);
  });

  it('uses defaults as a base and completes their missing nested values', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        settings: {
          type: 'object',
          default: { locale: 'nl-NL' },
          properties: {
            locale: { type: 'string' },
            notifications: { type: 'boolean' },
          },
        },
      },
    };

    expect(complete(schema, {})).toEqual({
      settings: { locale: 'nl-NL', notifications: false },
    });
  });

  it('supports local schema references and registered rich-text references', () => {
    const schema: JsonSchema = {
      type: 'object',
      $defs: {
        address: {
          type: 'object',
          properties: { city: { type: 'string' } },
          required: ['city'],
        },
      },
      properties: {
        address: { $ref: '#/$defs/address' },
        introduction: { $ref: RICH_TEXT_INLINE_SCHEMA_REF },
      },
    };

    const generated = complete(schema, {});

    expect(generated.address).toEqual({ city: expect.any(String) });
    expect(generated.introduction).toMatchObject({ type: 'doc' });
  });

  it('completes referenced compositions and unions in advanced nested schemas', () => {
    const schema: JsonSchema = {
      type: 'object',
      $defs: {
        contactDetails: {
          type: 'object',
          properties: {
            email: { type: 'string', format: 'email' },
            phoneNumber: { type: 'string' },
          },
          required: ['email'],
        },
        person: {
          type: 'object',
          allOf: [{ $ref: '#/$defs/contactDetails' }],
          properties: {
            firstName: { type: 'string' },
            lastName: { type: 'string' },
            address: {
              type: 'object',
              properties: { city: { type: 'string' } },
              required: ['city'],
            },
          },
          required: ['firstName', 'lastName', 'address'],
        },
      },
      properties: {
        applicant: { $ref: '#/$defs/person' },
        subject: {
          oneOf: [
            { $ref: '#/$defs/person' },
            {
              type: 'object',
              properties: {
                organizationName: { type: 'string' },
                registrationNumber: { type: 'string' },
              },
              required: ['organizationName', 'registrationNumber'],
            },
          ],
        },
        alternateSubjects: {
          type: 'array',
          minItems: 2,
          items: {
            oneOf: [
              { $ref: '#/$defs/person' },
              {
                type: 'object',
                properties: {
                  organizationName: { type: 'string' },
                  registrationNumber: { type: 'string' },
                },
                required: ['organizationName', 'registrationNumber'],
              },
            ],
          },
        },
        correspondenceAddress: {
          anyOf: [
            { type: 'null' },
            {
              type: 'object',
              properties: { city: { type: 'string' } },
            },
          ],
        },
      },
    };

    const generated = complete(schema, {
      applicant: {
        firstName: 'Authored name',
        lastName: '',
        email: '',
        phoneNumber: null,
        address: { city: '' },
      },
      subject: { organizationName: 'Authored organization', registrationNumber: '' },
      correspondenceAddress: null,
    });

    expect(generated.applicant).toMatchObject({
      firstName: 'Authored name',
      lastName: expect.any(String),
      email: expect.stringMatching(/@example\./),
      phoneNumber: expect.any(String),
      address: { city: expect.any(String) },
    });
    expect(generated.subject).toMatchObject({
      organizationName: 'Authored organization',
      registrationNumber: expect.any(String),
    });
    expect((generated.alternateSubjects as JsonObject[]).length).toBeGreaterThanOrEqual(2);
    expect((generated.alternateSubjects as JsonObject[]).length).toBeLessThanOrEqual(3);
    for (const item of generated.alternateSubjects as JsonObject[]) {
      expect(item).toMatchObject({
        firstName: expect.any(String),
        email: expect.stringMatching(/@example\./),
        phoneNumber: expect.any(String),
        address: { city: expect.any(String) },
      });
    }
    expect(generated.correspondenceAddress).toBeNull();
    expect(validateDataAgainstSchema(generated, schema).valid).toBe(true);
  });

  it('repairs primitive values left by earlier autofill for object unions', () => {
    const schema: JsonSchema = {
      type: 'object',
      $defs: {
        address: {
          type: 'object',
          properties: { city: { type: 'string' } },
          required: ['city'],
        },
        person: {
          type: 'object',
          properties: {
            name: { type: 'string' },
            address: { $ref: '#/$defs/address' },
          },
          required: ['name', 'address'],
        },
      },
      properties: {
        subject: { oneOf: [{ $ref: '#/$defs/person' }] },
        alternateSubjects: {
          type: 'array',
          minItems: 2,
          items: { oneOf: [{ $ref: '#/$defs/person' }] },
        },
      },
    };

    const generated = complete(schema, {
      subject: 'Example subject 1',
      alternateSubjects: ['Example alternateSubjects 1'],
    });

    expect(generated.subject).toMatchObject({
      name: expect.any(String),
      address: { city: expect.any(String) },
    });
    expect((generated.alternateSubjects as JsonObject[]).length).toBeGreaterThanOrEqual(2);
    expect((generated.alternateSubjects as JsonObject[]).length).toBeLessThanOrEqual(3);
    for (const subject of generated.alternateSubjects as JsonObject[]) {
      expect(subject).toMatchObject({
        name: expect.any(String),
        address: { city: expect.any(String) },
      });
    }
    expect(validateDataAgainstSchema(generated, schema).valid).toBe(true);
  });

  it('honors array minimum and maximum constraints', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        values: { type: 'array', items: { type: 'string' }, maxItems: 0 },
        single: { type: 'array', items: { type: 'string' }, maxItems: 1 },
        requiredItems: { type: 'array', items: { type: 'string' }, minItems: 5 },
      },
    };

    const generated = complete(schema, {});

    expect(generated.values).toEqual([]);
    expect(generated.single).toHaveLength(1);
    expect(generated.requiredItems).toHaveLength(5);
    expect(validateDataAgainstSchema(generated, schema).valid).toBe(true);
  });

  it('generates distinct items where a list must not repeat one', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        colours: {
          type: 'array',
          uniqueItems: true,
          minItems: 3,
          items: { type: 'string', enum: ['red', 'green', 'blue'] },
        },
        codes: { type: 'array', uniqueItems: true, minItems: 3, items: { type: 'integer' } },
        steps: {
          type: 'array',
          uniqueItems: true,
          minItems: 3,
          items: { type: 'number', minimum: 1, multipleOf: 0.5 },
        },
        dates: {
          type: 'array',
          uniqueItems: true,
          minItems: 2,
          items: { type: 'string', format: 'date' },
        },
        labels: { type: 'array', uniqueItems: true, minItems: 3, items: { type: 'string' } },
      },
    };

    const generated = completeExampleFromSchema(schema, {});

    for (const name of ['colours', 'codes', 'steps', 'dates', 'labels']) {
      const items = generated[name] as JsonValue[];
      expect(new Set(items).size, name).toBe(items.length);
    }
    expect(validateDataAgainstSchema(generated, schema).errors).toEqual([]);
  });

  it('stops a list that must not repeat an item once its allowed values run out', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        answers: { type: 'array', uniqueItems: true, items: { enum: ['yes', 'no'] } },
      },
    };
    const wantsFour = {
      string: () => undefined,
      number: () => undefined,
      boolean: () => undefined,
      arrayLength: () => 4,
    };

    const generated = completeExampleFromSchema(schema, {}, wantsFour);

    expect(generated.answers).toEqual(['yes', 'no']);
  });

  it('generates distinct formatted values for primitive array items', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        recipients: {
          type: 'array',
          minItems: 3,
          items: { type: 'string', format: 'email' },
        },
      },
    };

    const generated = complete(schema, {});
    const recipients = generated.recipients as string[];

    expect(recipients).toHaveLength(3);
    expect(new Set(recipients)).toHaveProperty('size', 3);
    for (const email of recipients) expect(email).toMatch(/@example\./);
    expect(validateDataAgainstSchema(generated, schema).valid).toBe(true);
  });

  it('generates a distinct coherent person for every object array item', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        people: {
          type: 'array',
          minItems: 3,
          items: {
            type: 'object',
            properties: {
              firstName: { type: 'string' },
              lastName: { type: 'string' },
              name: { type: 'string' },
              email: { type: 'string', format: 'email' },
            },
            required: ['firstName', 'lastName', 'name', 'email'],
          },
        },
      },
    };

    const generated = complete(schema, {});
    const people = generated.people as JsonObject[];

    expect(people).toHaveLength(3);
    expect(new Set(people.map((person) => person.name))).toHaveProperty('size', 3);
    expect(new Set(people.map((person) => person.email))).toHaveProperty('size', 3);
    for (const person of people) {
      if (typeof person.firstName !== 'string' || typeof person.lastName !== 'string') {
        throw new TypeError('Generated person names must be strings');
      }
      expect(person.name).toBe(`${person.firstName} ${person.lastName}`);
    }
    expect(validateDataAgainstSchema(generated, schema).valid).toBe(true);
  });

  it('keeps explicit schema formats and numeric constraints authoritative', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        phoneNumber: { type: 'string', format: 'email' },
        website: { type: 'string', format: 'date' },
        amount: { type: 'number', maximum: 100 },
        age: { type: 'integer', minimum: 50 },
      },
    };

    const generated = complete(schema, {});

    expect(generated.phoneNumber).toMatch(/@example\.(com|net|org)$/);
    expect(generated.website).toBe('2024-01-01');
    expect(generated.amount).toBe(100);
    expect(generated.age).toBe(50);
    expect(validateDataAgainstSchema(generated, schema).valid).toBe(true);
  });

  it('generates through recursively nested arrays and objects', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        arr: {
          type: 'array',
          items: {
            type: 'object',
            properties: {
              arr: {
                type: 'array',
                items: {
                  type: 'object',
                  properties: { name: { type: 'string' } },
                  required: ['name'],
                },
              },
            },
            required: ['arr'],
          },
        },
      },
      required: ['arr'],
    };

    const generated = complete(schema, {});

    const outerItems = generated.arr as JsonValue[];
    expect(outerItems.length).toBeGreaterThanOrEqual(2);
    expect(outerItems.length).toBeLessThanOrEqual(3);
    for (const outerItem of outerItems) {
      const innerItems = (outerItem as JsonObject).arr as JsonValue[];
      expect(innerItems.length).toBeGreaterThanOrEqual(2);
      expect(innerItems.length).toBeLessThanOrEqual(3);
      for (const innerItem of innerItems) {
        expect(innerItem).toEqual({ name: expect.any(String) });
      }
    }
    expect(validateDataAgainstSchema(generated, schema).valid).toBe(true);
  });
});

describe('applySchemaDefaults', () => {
  it('fills a required property default but leaves an undefaulted property absent', () => {
    const schema: JsonSchema = {
      type: 'object',
      required: ['greeting'],
      properties: {
        greeting: { type: 'string', default: 'Hello' },
        note: { type: 'string' },
      },
    };

    expect(applySchemaDefaults(schema, {})).toEqual({ greeting: 'Hello' });
  });

  it('leaves an optional property default unfilled, for the example generation tool to fill instead', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: { greeting: { type: 'string', default: 'Hello' } },
    };

    expect(applySchemaDefaults(schema, {})).toEqual({});
  });

  it('leaves an existing value untouched', () => {
    const schema: JsonSchema = {
      type: 'object',
      required: ['greeting'],
      properties: { greeting: { type: 'string', default: 'Hello' } },
    };

    expect(applySchemaDefaults(schema, { greeting: 'Hi' })).toEqual({ greeting: 'Hi' });
  });

  it('recurses into a nested object property', () => {
    const schema: JsonSchema = {
      type: 'object',
      properties: {
        address: {
          type: 'object',
          required: ['country'],
          properties: { country: { type: 'string', default: 'NL' } },
        },
      },
    };

    expect(applySchemaDefaults(schema, { address: { city: 'Utrecht' } })).toEqual({
      address: { city: 'Utrecht', country: 'NL' },
    });
  });

  describe('for a schema that refers to itself', () => {
    const person = (relatives: string[]) =>
      ({
        type: 'object',
        properties: { person: { $ref: '#/$defs/person' } },
        $defs: {
          person: {
            type: 'object',
            properties: {
              name: { type: 'string' },
              ...Object.fromEntries(relatives.map((r) => [r, { $ref: '#/$defs/person' }])),
            },
          },
        },
      }) as unknown as JsonSchema;

    it('generates data the schema accepts', () => {
      const schema = person(['partner']);
      expect(validateDataAgainstSchema(complete(schema, {}), schema).valid).toBe(true);
    });

    /** A person with `children`, a list of at least [minItems] of [items]. */
    const family = (minItems: number, items: unknown) =>
      ({
        type: 'object',
        properties: { person: { $ref: '#/$defs/person' } },
        $defs: {
          person: {
            type: 'object',
            properties: { children: { type: 'array', minItems, items } },
            required: ['children'],
          },
        },
      }) as unknown as JsonSchema;

    it('leaves a list of itself empty when it may be', () => {
      const schema = family(0, { $ref: '#/$defs/person' });
      expect(completeExampleFromSchema(schema, {})).toEqual({ person: { children: [] } });
    });

    it('fills a list that needs an item with an alternative that does not refer to it', () => {
      const schema = family(1, { anyOf: [{ $ref: '#/$defs/person' }, { type: 'boolean' }] });
      const example = completeExampleFromSchema(schema, {});
      expect(example).toEqual({ person: { children: [false] } });
      expect(validateDataAgainstSchema(example, schema).valid).toBe(true);
    });

    it.each([
      ['its type allows null', { type: ['object', 'null'] }],
      ['an alternative inside it is null', { anyOf: [{ type: 'object' }, { type: 'null' }] }],
    ])('ends a field it requires of itself with null when %s', (_, { type, anyOf }: any) => {
      const members = {
        required: ['partner'],
        properties: { partner: { $ref: '#/$defs/person' } },
      };
      const schema = {
        type: 'object',
        properties: { person: { $ref: '#/$defs/person' } },
        required: ['person'],
        $defs: {
          person: anyOf ? { anyOf: [{ ...anyOf[0], ...members }, anyOf[1]] } : { type, ...members },
        },
      } as unknown as JsonSchema;
      const example = completeExampleFromSchema(schema, {});
      expect(example).toEqual({ person: { partner: null } });
      expect(validateDataAgainstSchema(example, schema).valid).toBe(true);
    });

    it('generates a small example, however many fields refer to it', () => {
      let generated = 0;
      const counting = {
        string: () => {
          // Stops the test where the editor would hang.
          if (++generated > 1000) throw new Error('More than 1000 values generated');
          return 'Ada';
        },
        number: () => undefined,
        boolean: () => undefined,
        arrayLength: () => undefined,
      };
      expect(() =>
        completeExampleFromSchema(person(['mother', 'father', 'child']), {}, counting),
      ).not.toThrow();
    });
  });
});

describe('a null the author filled in', () => {
  const schemaIn = ($schema: string) =>
    ({
      $schema,
      type: 'object',
      definitions: { code: { type: ['string', 'null'] } },
      properties: { code: { $ref: '#/definitions/code', type: 'string' } },
    }) as unknown as JsonSchema;

  it('stays when only a rule that Draft 7 ignores beside $ref forbids it', () => {
    const schema = schemaIn('http://json-schema.org/draft-07/schema#');
    expect(completeExampleFromSchema(schema, { code: null })).toEqual({ code: null });
  });

  it('is replaced when 2020-12 applies that rule', () => {
    const schema = schemaIn('https://json-schema.org/draft/2020-12/schema');
    expect(completeExampleFromSchema(schema, { code: null }).code).toEqual(expect.any(String));
  });
});

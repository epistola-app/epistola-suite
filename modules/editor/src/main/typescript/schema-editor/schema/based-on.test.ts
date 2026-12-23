// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import type { JsonSchema } from '../types.js';
import { basedOnOf } from './based-on.js';
import { checkSchemaCompatibility } from './compatibility.js';
import { jsonSchemaToVisualSchema, visualSchemaToJsonSchema } from './conversion.js';

const written = {
  $schema: 'http://json-schema.org/draft-07/schema#',
  allOf: [{ $ref: 'epistola:dataType/shared/address' }],
  type: 'object',
  properties: { reference: { type: 'string' } },
  required: ['reference'],
  additionalProperties: true,
} as unknown as JsonSchema;

describe('a schema based on a data type', () => {
  it('is written as an allOf of the data type beside its own fields, in the version it had', () => {
    const visual = jsonSchemaToVisualSchema(written);
    expect(visual.basedOn).toBe('epistola:dataType/shared/address');
    expect(visual.fields.map((f) => f.name)).toEqual(['reference']);
    expect(visualSchemaToJsonSchema(visual)).toEqual(written);
  });

  it('reads the reference at the root, alone or with fields beside it, and writes it as an allOf', () => {
    const alone = { $ref: 'epistola:dataType/shared/address' } as unknown as JsonSchema;
    const beside = {
      $schema: 'https://json-schema.org/draft/2020-12/schema',
      $ref: 'epistola:dataType/shared/address',
      properties: { reference: { type: 'string' } },
    } as unknown as JsonSchema;

    expect(jsonSchemaToVisualSchema(alone)).toMatchObject({
      basedOn: 'epistola:dataType/shared/address',
      fields: [],
    });
    expect(visualSchemaToJsonSchema(jsonSchemaToVisualSchema(beside))).toEqual({
      $schema: 'https://json-schema.org/draft/2020-12/schema',
      allOf: [{ $ref: 'epistola:dataType/shared/address' }],
      type: 'object',
      properties: { reference: { type: 'string' } },
    });
  });

  it('opens in the visual editor, unless it rejects the fields only the data type names', () => {
    expect(checkSchemaCompatibility(written).compatible).toBe(true);
    expect(checkSchemaCompatibility({ $ref: 'epistola:dataType/address' }).compatible).toBe(true);
    const closed = { ...written, additionalProperties: false };
    expect(checkSchemaCompatibility(closed).issues.map((i) => i.feature)).toEqual([
      'closed-based-on',
    ]);
    // A reference that is not a data type, or an allOf of more, is still not a base.
    expect(checkSchemaCompatibility({ $ref: '#/$defs/x' }).compatible).toBe(false);
    expect(
      basedOnOf({ allOf: [{ $ref: 'epistola:dataType/a' }, { $ref: 'epistola:dataType/b' }] }),
    ).toBeNull();
    expect(basedOnOf({ allOf: [{ $ref: 'epistola:dataType/a', type: 'object' }] })).toBeNull();
  });

  it('is not written to reject fields it does not name', () => {
    const visual = jsonSchemaToVisualSchema({
      ...written,
      allOf: undefined,
      additionalProperties: false,
    } as unknown as JsonSchema);
    const based = visualSchemaToJsonSchema({
      ...visual,
      basedOn: 'epistola:dataType/shared/address',
    });
    expect(based).not.toHaveProperty('additionalProperties');
    expect(based).toMatchObject({ allOf: [{ $ref: 'epistola:dataType/shared/address' }] });
  });
});

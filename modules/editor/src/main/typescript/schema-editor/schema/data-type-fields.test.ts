// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import type { JsonSchema } from '../types.js';
import { checkSchemaCompatibility } from './compatibility.js';
import {
  applyFieldUpdate,
  jsonSchemaToVisualSchema,
  visualSchemaToJsonSchema,
} from './conversion.js';

const contract = {
  $schema: 'http://json-schema.org/draft-07/schema#',
  type: 'object',
  properties: {
    to: {
      $ref: 'epistola:dataType/shared/address',
      title: 'Recipient',
      description: 'Who it goes to',
      'x-note': 'kept',
    },
    copies: { type: 'array', items: { $ref: 'epistola:dataType/address' }, minItems: 1 },
  },
  required: ['to'],
} as unknown as JsonSchema;

describe('a field that is a data type', () => {
  it('is shown in the visual editor, as a field or as a list of them', () => {
    expect(checkSchemaCompatibility(contract).compatible).toBe(true);
  });

  it('is a data type field with its own annotations, and is written back unchanged', () => {
    const visual = jsonSchemaToVisualSchema(contract);
    const [to, copies] = visual.fields;
    expect(to).toMatchObject({
      type: 'dataType',
      ref: 'epistola:dataType/shared/address',
      title: 'Recipient',
      required: true,
    });
    expect(to.extraKeywords).toEqual({ 'x-note': 'kept' });
    expect(copies).toMatchObject({
      type: 'array',
      arrayItemType: 'dataType',
      itemRef: 'epistola:dataType/address',
    });
    expect(visualSchemaToJsonSchema(visual)).toEqual(contract);
  });

  it('becomes another data type, or a list of one, by an update', () => {
    const [to] = jsonSchemaToVisualSchema(contract).fields;
    const other = applyFieldUpdate(to, { ref: 'epistola:dataType/salutation' });
    expect(other).toMatchObject({
      type: 'dataType',
      ref: 'epistola:dataType/salutation',
      title: 'Recipient',
    });

    const text = applyFieldUpdate(to, { type: 'string' });
    const list = applyFieldUpdate(text, {
      type: 'array',
      arrayItemType: 'dataType',
      itemRef: 'epistola:dataType/salutation',
    });
    expect(visualSchemaToJsonSchema({ fields: [list] }).properties?.to).toMatchObject({
      type: 'array',
      items: { $ref: 'epistola:dataType/salutation' },
    });

    const made = applyFieldUpdate(text, { type: 'dataType', ref: 'epistola:dataType/salutation' });
    expect(visualSchemaToJsonSchema({ fields: [made] }).properties?.to).toEqual({
      $ref: 'epistola:dataType/salutation',
      title: 'Recipient',
      description: 'Who it goes to',
      // An extension keyword means the same on any type, so it survives the changes.
      'x-note': 'kept',
    });
  });

  it('still keeps a data type that is also given a shape of its own out of the visual editor', () => {
    const mixed = {
      type: 'object',
      properties: { to: { $ref: 'epistola:dataType/address', type: 'object' } },
    } as unknown as JsonSchema;
    expect(checkSchemaCompatibility(mixed).issues.map((i) => i.feature)).toContain(
      '$ref-with-type',
    );
  });

  it('a reference that is not a data type still cannot be shown as a field', () => {
    const web = {
      type: 'object',
      properties: { to: { $ref: 'https://schemas.example.org/address.json' } },
    } as unknown as JsonSchema;
    expect(checkSchemaCompatibility(web).compatible).toBe(false);
  });
});

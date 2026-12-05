// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { DataTypeResolver, isDataTypeReference } from './data-types.js';
import { REACH } from './data-types.fixture.js';
import type { JsonObject } from './types.js';

describe('the data types the schema editor follows', () => {
  it('knows a data type reference from other references', () => {
    expect(isDataTypeReference('epistola:dataType/address')).toBe(true);
    expect(isDataTypeReference('epistola:dataType/shared/address')).toBe(true);
    expect(isDataTypeReference('https://epistola.app/schemas/richtext-block-v1.json')).toBe(false);
    expect(isDataTypeReference('#/$defs/address')).toBe(false);
    expect(isDataTypeReference(undefined)).toBe(false);
  });

  it("offers its own catalog's data types and its declared catalogs', not itself", () => {
    const choices = new DataTypeResolver(REACH, 'salutation').choices();
    expect(choices.map((c) => [c.reference, c.name, c.catalogName])).toEqual([
      ['epistola:dataType/shared/address', 'Address', 'Shared'],
    ]);
    expect(new DataTypeResolver(REACH).choices().map((c) => c.reference)).toEqual([
      'epistola:dataType/salutation',
      'epistola:dataType/shared/address',
    ]);
  });

  it('describes a reference, and nothing for one it did not reach', () => {
    const resolver = new DataTypeResolver(REACH);
    expect(resolver.describe('epistola:dataType/shared/address')?.href).toBe(
      '/tenants/t/catalogs/acme/shared/data-types/address',
    );
    expect(resolver.describe('epistola:dataType/nothing')).toBeNull();
    expect(resolver.describe('epistola:dataType/gone/address')).toBeNull();
    expect(new DataTypeResolver(null).describe('epistola:dataType/salutation')).toBeNull();
  });

  it('follows references into the field view, through each catalog the way its own declarations lead', () => {
    const contract = {
      type: 'object',
      properties: { to: { $ref: 'epistola:dataType/shared/address', title: 'Recipient' } },
    } as JsonObject;
    const resolved = new DataTypeResolver(REACH).resolveSchema(contract) as {
      properties: {
        to: { title: string; properties: Record<string, JsonObject>; required: string[] };
      };
    };
    expect(resolved.properties.to.title).toBe('Recipient');
    expect(resolved.properties.to.required).toEqual(['city']);
    expect(resolved.properties.to.properties.postcode).toEqual({ type: 'string', maxLength: 7 });
  });

  it('leaves a schema that names no data type, and every schema without a reach, as it is', () => {
    const plain = { type: 'object', properties: { name: { type: 'string' } } } as JsonObject;
    expect(new DataTypeResolver(REACH).resolveSchema(plain)).toBe(plain);
    const named = {
      type: 'object',
      properties: { to: { $ref: 'epistola:dataType/salutation' } },
    } as JsonObject;
    expect(new DataTypeResolver(null).resolveSchema(named)).toBe(named);
  });

  it("puts a data type example's data where an example takes it", () => {
    const data = {
      to: { $epistolaExample: 'epistola:dataType/shared/address#utrecht' },
    } as JsonObject;
    expect(new DataTypeResolver(REACH).resolveData(data)).toEqual({
      to: { city: 'Utrecht', postcode: '3511 AB' },
    });
    expect(new DataTypeResolver(null).resolveData(data)).toBe(data);
  });
});

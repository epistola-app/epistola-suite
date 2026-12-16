// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import type { JsonSchema } from '../types.js';
import { DRAFT_2020_12, dialectProblems, inWrittenDialect } from './dialect.js';

const D7 = 'http://json-schema.org/draft-07/schema#';
const REF = { $ref: 'epistola:dataType/address' };
const schema = (value: object) => value as unknown as JsonSchema;

describe('the dialect where a data type is involved (contract ADR 0009 part 2)', () => {
  it('relabels a draft 7 schema whose keywords mean the same in 2020-12', () => {
    const alike = schema({ $schema: D7, type: 'object', properties: { to: REF } });
    expect(inWrittenDialect(alike, false).$schema).toBe(DRAFT_2020_12);
    expect(dialectProblems(inWrittenDialect(alike, false), false)).toEqual([]);
  });

  it('keeps a draft 7 schema whose keywords would mean something else, and names them', () => {
    const differs = schema({
      $schema: D7,
      type: 'object',
      properties: { to: REF },
      dependencies: { to: ['on'] },
    });
    expect(inWrittenDialect(differs, false)).toBe(differs);
    expect(dialectProblems(differs, false).map((p) => p.pointer)).toEqual(['/dependencies']);
  });

  it('relabels past an extension keyword beside a $ref, which no dialect judges data by', () => {
    // A contract made in the editor starts as draft 7; its rich-text field offers standard texts
    // through `x-epistola-texts` beside the `$ref`, and gains a field of a data type.
    const schema = {
      $schema: 'http://json-schema.org/draft-07/schema#',
      type: 'object' as const,
      properties: {
        case: { $ref: 'epistola:dataType/case' },
        explanation: {
          $ref: 'https://epistola.app/schemas/richtext-block-v2.json',
          'x-epistola-texts': { sources: [{ tags: ['decision'] }] },
        },
      },
    } as unknown as JsonSchema;

    expect(inWrittenDialect(schema, false)?.$schema).toBe(DRAFT_2020_12);
    expect(dialectProblems(inWrittenDialect(schema, false), false)).toEqual([]);

    // A keyword that does judge data is still in the way.
    const judged = {
      ...schema,
      properties: { ...schema.properties, note: { $ref: '#/$defs/note', minLength: 2 } },
    } as unknown as JsonSchema;
    expect(dialectProblems(judged, false).map((p) => p.pointer)).toEqual([
      '/properties/note/minLength',
    ]);
    expect(inWrittenDialect(judged, false)?.$schema).toBe(schema.$schema);
  });

  it('asks for 2020-12 where nothing is in the way but the schema was not relabelled (JSON edited by hand)', () => {
    const alike = schema({ $schema: D7, type: 'object', properties: { to: REF } });
    expect(dialectProblems(alike, false).map((p) => p.pointer)).toEqual(['/$schema']);
  });

  it('takes 2020-12 named over http as 2020-12, and leaves its $schema as written', () => {
    const http = schema({
      $schema: 'http://json-schema.org/draft/2020-12/schema',
      type: 'object',
      properties: { to: REF },
    });
    expect(inWrittenDialect(http, true)).toBe(http);
    expect(dialectProblems(http, true)).toEqual([]);
  });

  it('names a dialect it cannot compare', () => {
    const unknown = schema({
      $schema: 'https://example.com/mine',
      type: 'object',
      properties: { to: REF },
    });
    expect(inWrittenDialect(unknown, false)).toBe(unknown);
    expect(dialectProblems(unknown, false).map((p) => p.pointer)).toEqual(['/$schema']);
  });

  it('leaves alone a schema without a data type, or one in 2020-12 or without $schema', () => {
    const plain = schema({ $schema: D7, type: 'object', dependencies: { a: ['b'] } });
    expect(inWrittenDialect(plain, false)).toBe(plain);
    expect(dialectProblems(plain, false)).toEqual([]);
    expect(dialectProblems(schema({ type: 'object', properties: { to: REF } }), false)).toEqual([]);
    expect(
      dialectProblems(schema({ $schema: DRAFT_2020_12, properties: { to: REF } }), false),
    ).toEqual([]);
  });

  it("holds a data type's own schema to it, with or without references", () => {
    const flag = schema({
      $schema: 'http://json-schema.org/draft-04/schema#',
      type: 'number',
      minimum: 0,
      exclusiveMinimum: true,
    });
    expect(inWrittenDialect(flag, true)).toBe(flag);
    expect(dialectProblems(flag, true).map((p) => p.pointer)).toEqual(['/exclusiveMinimum']);
  });
});

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The JSON Schema dialect the editor writes. A data type, and a schema that includes one, is JSON
 * Schema 2020-12 (contract ADR 0009 part 2). A schema written in another dialect is relabelled only
 * when every keyword it uses means the same in 2020-12 (the contract module's `relabelFindings`),
 * so that what it accepts stays what it was; otherwise it keeps its dialect, and what is in the way
 * is named for the author to rewrite. Any other schema keeps the dialect it declares.
 */

import {
  includesDataType,
  relabelFindings,
  SCHEMA_FINDING_CODES,
  schemaDialectOf,
  type SchemaFinding,
  type SchemaObject,
} from '@epistola.app/epistola-catalog';
import type { JsonSchema } from '../types.js';

/** How the editor names JSON Schema 2020-12. */
export const DRAFT_2020_12 = 'https://json-schema.org/draft/2020-12/schema';

/** [schema] as the contract module reads it, as `DataTypeResolver` passes one. */
function asSchemaObject(schema: JsonSchema): SchemaObject {
  return schema as unknown as SchemaObject;
}

/**
 * What keeps [schema] out of 2020-12: the contract module's findings, but for an extension keyword
 * (`x-…`, such as a rich-text field's `x-epistola-texts`). The contract module names every keyword
 * beside a `$ref` it does not list, since draft 7 ignores what stands there; but no dialect judges
 * data by a keyword it does not know, so an extension keyword changes nothing. Without this a
 * contract made here, which starts as draft 7, could not get both a field of a data type and a
 * rich-text field that offers standard texts. The contract module's own rule is to follow.
 */
function findingsOnRelabel(schema: JsonSchema): SchemaFinding[] {
  return relabelFindings(asSchemaObject(schema)).filter((finding) => {
    const keyword = finding.pointer.slice(finding.pointer.lastIndexOf('/') + 1);
    return !(
      finding.code === SCHEMA_FINDING_CODES.KEYWORD_CHANGES_MEANING && keyword.startsWith('x-')
    );
  });
}

/** Whether [schema] must be 2020-12 and declares another dialect: it is a data type or includes one. */
function needsRelabel(schema: JsonSchema, dataType: boolean): boolean {
  const declared = schema.$schema;
  if (declared === undefined || schemaDialectOf(declared) === '2020-12') return false;
  return dataType || includesDataType(asSchemaObject(schema));
}

/**
 * [schema] as the editor writes it: declared 2020-12 when it is a data type ([dataType]) or
 * includes one, declares another dialect, and nothing in it means something else in 2020-12.
 * Otherwise unchanged.
 */
export function inWrittenDialect<T extends JsonSchema | null>(schema: T, dataType: boolean): T {
  if (schema === null || !needsRelabel(schema, dataType)) return schema;
  if (findingsOnRelabel(schema).length > 0) return schema;
  return { ...schema, $schema: DRAFT_2020_12 };
}

/**
 * Why [schema], as it would be saved, is in a dialect a data type does not allow: each keyword that
 * would mean something else in 2020-12, or its `$schema` when nothing else is in the way (a schema
 * edited as JSON is not relabelled). Empty when it involves no data type, is 2020-12, or declares
 * no dialect.
 */
export function dialectProblems(schema: JsonSchema | null, dataType: boolean): SchemaFinding[] {
  if (schema === null || !needsRelabel(schema, dataType)) return [];
  const findings = findingsOnRelabel(schema);
  if (findings.length > 0) return findings;
  return [
    {
      code: SCHEMA_FINDING_CODES.DIALECT_UNSUPPORTED,
      pointer: '/$schema',
      message: `a schema with a data type is JSON Schema 2020-12: set "$schema" to "${DRAFT_2020_12}"`,
    },
  ];
}

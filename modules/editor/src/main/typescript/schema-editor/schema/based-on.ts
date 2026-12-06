// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * A schema based on a data type (ADR 0061 section 5): the data type's fields, and fields of the
 * schema's own beside them. The editor writes it as
 * `{ "allOf": [{ "$ref": "epistola:dataType/address" }], "type": "object", "properties": {…} }`,
 * which every JSON Schema version judges whole: a `$ref` with keywords beside it is judged without
 * them in draft 7, the version the editor writes, which checks formats where 2020-12 does not. It
 * also reads the reference at the root, alone or with keywords beside it, as an import or the API
 * may store it.
 */

import { isDataTypeReference } from '../data-types.js';
import type { JsonObject, JsonSchema } from '../types.js';

/** The data type [schema] is based on, or null. */
export function basedOnOf(schema: JsonSchema | JsonObject | null | undefined): string | null {
  if (!schema || typeof schema !== 'object') return null;
  const node = schema as JsonObject;
  if (isDataTypeReference(node.$ref)) return node.$ref;
  const allOf = node.allOf;
  if (Array.isArray(allOf) && allOf.length === 1) {
    const member = allOf[0];
    if (
      member !== null &&
      typeof member === 'object' &&
      !Array.isArray(member) &&
      Object.keys(member).length === 1 &&
      isDataTypeReference(member.$ref)
    ) {
      return member.$ref;
    }
  }
  return null;
}

/**
 * [schema] without the data type it is based on: the schema's own part, an object of its own
 * fields. Null when it is based on none.
 */
export function ownPart(schema: JsonSchema | JsonObject): JsonObject | null {
  if (basedOnOf(schema) === null) return null;
  const { $ref: _ref, allOf: _allOf, ...own } = schema as JsonObject;
  return { ...own, type: 'object' };
}

/** [own], the schema's own part, based on the data type [ref], as the editor writes it. */
export function basedOn(ref: string, own: JsonObject): JsonObject {
  const { $schema, ...rest } = own;
  return {
    ...($schema !== undefined ? { $schema } : {}),
    allOf: [{ $ref: ref }],
    ...rest,
  };
}

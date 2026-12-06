// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The JSON Schema dialect the editor writes. A data type, and a schema that includes one, is JSON
 * Schema 2020-12 (contract ADR 0009 part 2): there `$ref` keeps the keywords beside it, and formats
 * are checked. Any other schema keeps the dialect it declares, so a contract written in draft 7 is
 * judged as before until it includes a data type.
 */

import { includesDataType, SCHEMA_DIALECTS } from '@epistola.app/epistola-catalog';
import type { JsonObject, JsonSchema } from '../types.js';

/** How the editor names JSON Schema 2020-12. */
export const DRAFT_2020_12 = 'https://json-schema.org/draft/2020-12/schema';

/**
 * [schema] as the editor writes it: a declared `$schema` other than 2020-12 becomes 2020-12 when
 * [schema] is a data type ([dataType]) or includes one. Without a `$schema` it is 2020-12 already.
 */
export function inWrittenDialect<T extends JsonSchema | null>(schema: T, dataType: boolean): T {
  if (schema === null) return schema;
  const declared = schema.$schema;
  if (declared === undefined || SCHEMA_DIALECTS.includes(declared)) return schema;
  if (!dataType && !includesDataType(schema as unknown as JsonObject)) return schema;
  return { ...schema, $schema: DRAFT_2020_12 };
}

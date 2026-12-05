// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Which JSON Schema keywords the visual model edits, and how the others are
 * kept. A keyword is either edited by the model for that kind of field or kept
 * verbatim in the field's `extraKeywords` — never both, so an edited value can
 * never be shadowed by a stale kept one.
 */

import type { JsonObject, JsonValue, SchemaFieldType } from '../types.js';

const ANNOTATIONS_EDITED_ON_EVERY_FIELD = ['description', 'default'];

const FIELD_KEYWORDS: Record<SchemaFieldType, ReadonlySet<string>> = {
  string: new Set(['type', 'format', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  date: new Set(['type', 'format', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  datetime: new Set(['type', 'format', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  number: new Set(['type', 'minimum', 'maximum', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  integer: new Set(['type', 'minimum', 'maximum', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  boolean: new Set(['type', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  richTextInline: new Set(['$ref', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  richTextBlock: new Set(['$ref', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  array: new Set(['type', 'items', 'minItems', 'maxItems', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  object: new Set(['type', 'properties', 'required', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
};

/** The `items` schema of a list carries only its type; everything else on it is kept. */
const ITEM_KEYWORDS: Record<SchemaFieldType, ReadonlySet<string>> = {
  string: new Set(['type']),
  date: new Set(['type', 'format']),
  datetime: new Set(['type', 'format']),
  number: new Set(['type']),
  integer: new Set(['type']),
  boolean: new Set(['type']),
  richTextInline: new Set(['$ref']),
  richTextBlock: new Set(['$ref']),
  array: new Set(['type']),
  object: new Set(['type', 'properties', 'required']),
};

/** Root keywords the visual model edits; the rest are kept in `rootKeywords`. */
export const ROOT_KEYWORDS: ReadonlySet<string> = new Set(['type', 'properties', 'required']);

/**
 * Kept keywords that mean the same whatever the field's type, and so survive a
 * type change: annotations, and `x-` extensions, whose meaning Epistola does not
 * know.
 */
const TYPE_INDEPENDENT_KEYWORDS: ReadonlySet<string> = new Set([
  'title',
  '$comment',
  'deprecated',
  'readOnly',
  'writeOnly',
]);

export function fieldKeywords(type: SchemaFieldType): ReadonlySet<string> {
  return FIELD_KEYWORDS[type] ?? FIELD_KEYWORDS.string;
}

export function itemKeywords(type: SchemaFieldType): ReadonlySet<string> {
  return ITEM_KEYWORDS[type] ?? ITEM_KEYWORDS.string;
}

/** The keywords of `node` that `edited` does not cover, or `undefined` when there are none. */
export function extraKeywordsOf(node: object, edited: ReadonlySet<string>): JsonObject | undefined {
  const extras: JsonObject = {};
  for (const [keyword, value] of Object.entries(node)) {
    if (!edited.has(keyword) && value !== undefined) {
      extras[keyword] = structuredClone(value as JsonValue);
    }
  }
  return Object.keys(extras).length > 0 ? extras : undefined;
}

/** Write kept keywords after the edited ones; an edited keyword is never overwritten. */
export function appendExtraKeywords(target: object, extras: JsonObject | undefined): void {
  if (!extras) return;
  const record = target as Record<string, unknown>;
  for (const [keyword, value] of Object.entries(extras)) {
    if (!(keyword in record)) record[keyword] = structuredClone(value);
  }
}

/** The kept keywords that survive a change of type, or `undefined` when none do. */
export function typeIndependentKeywords(extras: JsonObject | undefined): JsonObject | undefined {
  if (!extras) return undefined;
  const kept = Object.fromEntries(
    Object.entries(extras).filter(
      ([keyword]) => TYPE_INDEPENDENT_KEYWORDS.has(keyword) || keyword.startsWith('x-'),
    ),
  );
  return Object.keys(kept).length > 0 ? kept : undefined;
}

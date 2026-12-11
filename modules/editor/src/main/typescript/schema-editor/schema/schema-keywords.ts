// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Which JSON Schema keywords the visual model edits, and how the others are
 * kept. A keyword is either edited by the model for that kind of field or kept
 * verbatim in the field's `extraKeywords` — never both, so an edited value can
 * never be shadowed by a stale kept one. Some keywords are edited only for the
 * values the detail panel can show, such as `uniqueItems: true`.
 */

import {
  TEXT_OFFERS_KEYWORD,
  type JsonObject,
  type JsonValue,
  type SchemaFieldType,
} from '../types.js';

/**
 * The `x-` keywords Epistola does know: what a rich-text field offers. Kept on the field like any
 * other, but it means nothing on another type, so a type change drops it.
 */
export const TEXT_FIELD_KEYWORDS: ReadonlySet<string> = new Set([TEXT_OFFERS_KEYWORD]);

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
  richTextFields: new Set(['$ref', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  array: new Set(['type', 'items', 'minItems', 'maxItems', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  object: new Set(['type', 'properties', 'required', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
  dataType: new Set(['$ref', ...ANNOTATIONS_EDITED_ON_EVERY_FIELD]),
};

/**
 * Keywords the model edits only when the panel's control can show their value,
 * per field type; any other value is kept verbatim in `extraKeywords` instead
 * of being lost. `title` is edited on every field.
 */
type ValueCheck = (value: unknown, node: Record<string, unknown>) => boolean;

const isText: ValueCheck = (value) => typeof value === 'string';
const isLength: ValueCheck = (value) =>
  typeof value === 'number' && Number.isInteger(value) && value >= 0;

/**
 * Allowed values the panel lists, one text per line: texts an edit of that list
 * gives back unchanged (not empty, no surrounding spaces or line breaks, none
 * twice), plus null exactly when the type allows null — otherwise null in
 * `enum` says something the panel's nullable switch cannot.
 */
const isEditableEnum: ValueCheck = (value, node) => {
  if (!Array.isArray(value)) return false;
  const texts = value.filter((allowed) => allowed !== null);
  return (
    texts.length > 0 &&
    texts.every(isListableText) &&
    new Set(texts).size === texts.length &&
    value.includes(null) === typeAllowsNull(node.type)
  );
};

function isListableText(value: unknown): boolean {
  return (
    typeof value === 'string' && value !== '' && value.trim() === value && !/[\r\n]/.test(value)
  );
}

const CONDITIONALLY_EDITED: Partial<Record<SchemaFieldType, Record<string, ValueCheck>>> = {
  string: { pattern: isText, minLength: isLength, maxLength: isLength, enum: isEditableEnum },
  array: { uniqueItems: (value) => value === true },
  object: { additionalProperties: (value) => value === false },
};

/** Scalar field types whose value may also be null (`type: [type, "null"]`). */
export const NULLABLE_FIELD_TYPES: ReadonlySet<SchemaFieldType> = new Set([
  'string',
  'number',
  'integer',
  'boolean',
  'date',
  'datetime',
]);

/** True when a JSON Schema `type` lists `null` next to one other type. */
export function typeAllowsNull(type: unknown): boolean {
  return Array.isArray(type) && type.length === 2 && type.includes('null');
}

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
  richTextFields: new Set(['$ref']),
  array: new Set(['type']),
  object: new Set(['type', 'properties', 'required']),
  dataType: new Set(['$ref']),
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

/** The keywords of `node` the model edits for a field of `type`; the rest are kept. */
export function fieldKeywords(type: SchemaFieldType, node: object = {}): ReadonlySet<string> {
  const edited = new Set(FIELD_KEYWORDS[type] ?? FIELD_KEYWORDS.string);
  const record = node as Record<string, unknown>;
  const checks: Record<string, ValueCheck> = {
    title: isText,
    ...CONDITIONALLY_EDITED[type],
  };
  for (const [keyword, accepts] of Object.entries(checks)) {
    if (keyword in record && accepts(record[keyword], record)) edited.add(keyword);
  }
  return edited;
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
      ([keyword]) =>
        TYPE_INDEPENDENT_KEYWORDS.has(keyword) ||
        (keyword.startsWith('x-') && !TEXT_FIELD_KEYWORDS.has(keyword)),
    ),
  );
  return Object.keys(kept).length > 0 ? kept : undefined;
}

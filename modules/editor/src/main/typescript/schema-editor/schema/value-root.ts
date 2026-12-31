// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * A schema whose root is not an object — a data type such as a postcode, a plain string with a
 * pattern — edited by an editor that edits fields. Inside the editor such a schema is an object
 * with one field, {@link VALUE_FIELD}, that holds the value, and each example's data is wrapped
 * the same way; what is loaded is wrapped and what is saved, shown or measured is unwrapped, so
 * nothing else in the editor knows the difference.
 */

import type {
  DataExample,
  JsonObject,
  JsonSchema,
  JsonValue,
  SchemaFieldType,
  SchemaFieldUpdate,
  VisualSchema,
} from '../types.js';
import {
  applyFieldUpdate,
  createEmptyField,
  fieldToJsonSchemaProperty,
  jsonSchemaToVisualSchema,
  visualSchemaToJsonSchema,
} from './conversion.js';
import { CONTRACT_FIELD_TYPES } from '../field-types.js';
import { DRAFT_2020_12 } from './dialect.js';

/** The one field that holds a value root inside the editor. */
export const VALUE_FIELD = 'value';

/** The id the visual schema gives {@link VALUE_FIELD} (`field:<path>`). */
export const VALUE_FIELD_ID = `field:${VALUE_FIELD}`;

/** What a schema's root may be: an object, or one of the other field types too. */
export type RootTypes = readonly SchemaFieldType[];

/** A data contract's root: an object, which lists the data's fields. */
export const OBJECT_ROOT: RootTypes = ['object'];

/**
 * Any type the editor offers, an object first: a data type's root (contract ADR 0009). Rich text
 * with fields is not one: what it defines belongs to a template's contract (docs/standard-texts.md).
 */
export const ANY_ROOT: RootTypes = [
  'object',
  ...CONTRACT_FIELD_TYPES.filter((type) => type !== 'object' && type !== 'richTextFields'),
];

/** Whether [rootTypes] allows a root other than an object. */
export function allowsValueRoot(rootTypes: RootTypes): boolean {
  return rootTypes.some((type) => type !== 'object');
}

/**
 * Whether [schema] has a root other than an object: one that declares another type, or a `$ref`
 * such as rich text. A schema that says nothing of its root's type, or only combines others, is
 * not one.
 */
export function isValueRoot(schema: JsonSchema | JsonObject | null): boolean {
  if (!schema || typeof schema !== 'object') return false;
  const type = (schema as JsonObject).type;
  if (type === 'object') return false;
  if (typeof type === 'string') return true;
  if (Array.isArray(type)) return !type.includes('object');
  return typeof (schema as JsonObject).$ref === 'string';
}

/** [schema], a value root, as the editor edits it: an object whose one field holds the value. */
export function wrapSchema(schema: JsonSchema | JsonObject): JsonSchema {
  const { $schema, ...value } = schema as JsonObject;
  const wrapped: JsonObject = {};
  if ($schema !== undefined) wrapped.$schema = $schema;
  wrapped.type = 'object';
  wrapped.properties = { [VALUE_FIELD]: value };
  wrapped.required = [VALUE_FIELD];
  wrapped.additionalProperties = false;
  return wrapped as unknown as JsonSchema;
}

/**
 * The value root [wrapped] holds: its one field's schema, with the root's `$schema`. Null when the
 * field is gone, which the editor does not let happen.
 */
export function unwrapSchema(wrapped: JsonSchema | null): JsonSchema | null {
  if (!wrapped) return null;
  const value = wrapped.properties?.[VALUE_FIELD];
  if (!value) return null;
  const schema: JsonObject = {};
  if (wrapped.$schema !== undefined) schema.$schema = wrapped.$schema;
  return Object.assign(schema, value) as unknown as JsonSchema;
}

/** An example's data as the editor edits it under a value root. */
export function wrapData(data: JsonValue | undefined): JsonObject {
  return data === undefined ? {} : { [VALUE_FIELD]: data };
}

/** An example's data as stored, from the editor's wrapped data; null when there is no value. */
export function unwrapData(data: JsonObject | undefined): JsonValue {
  // Data that never held the value (an example from before the root became one) is sent as it
  // is, for the server to refuse, rather than dropped.
  if (data && !(VALUE_FIELD in data) && Object.keys(data).length > 0) return data;
  return data?.[VALUE_FIELD] ?? null;
}

export function wrapExamples(examples: DataExample[]): DataExample[] {
  return examples.map((example) => ({
    ...example,
    data: wrapData(example.data as JsonValue | undefined),
  }));
}

export function unwrapExamples(examples: DataExample[]): DataExample[] {
  return examples.map((example) => ({
    ...example,
    data: unwrapData(example.data) as unknown as JsonObject,
  }));
}

/**
 * A breaking change's data path as the host measures the stored value (`street`, `[]`, empty for
 * the value as a whole) as the editor names it, under {@link VALUE_FIELD}.
 */
export function wrapDataPath(path: string): string {
  if (path === '') return VALUE_FIELD;
  return path.startsWith('[') ? `${VALUE_FIELD}${path}` : `${VALUE_FIELD}.${path}`;
}

/** [schema], a value root, as the visual editor edits it. */
export function valueRootVisualSchema(schema: JsonSchema | JsonObject): VisualSchema {
  return { ...jsonSchemaToVisualSchema(wrapSchema(schema)), valueRoot: true };
}

/**
 * [visual], an object root, made a value root of [type]: its fields go, which an undo brings
 * back. A value root of another type changes its value field's type instead, by command.
 */
export function toValueRoot(visual: VisualSchema, type: SchemaFieldType): VisualSchema {
  const updates: SchemaFieldUpdate = { type, required: true };
  if (type === 'array') updates.arrayItemType = 'string';
  const field = applyFieldUpdate(createEmptyField(VALUE_FIELD), updates);
  // Only a data type has a value root, and a data type is 2020-12.
  const schema: JsonObject = { $schema: visual.rootKeywords?.$schema ?? DRAFT_2020_12 };
  Object.assign(schema, fieldToJsonSchemaProperty(field));
  return valueRootVisualSchema(schema);
}

/**
 * [visual], a value root, made an object root: an object value's fields become the root's, and
 * a value of another type goes, which an undo brings back.
 */
export function toObjectRoot(visual: VisualSchema): VisualSchema {
  const value = unwrapSchema(visualSchemaToJsonSchema(visual));
  if (value && value.type === 'object') return jsonSchemaToVisualSchema(value);
  return { fields: [], rootKeywords: { $schema: visual.rootKeywords?.$schema ?? DRAFT_2020_12 } };
}

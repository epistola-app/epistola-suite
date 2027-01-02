// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { basedOn, basedOnOf, ownPart } from './based-on.js';
import { nanoid } from 'nanoid';
import {
  TEXT_OFFERS_KEYWORD,
  type JsonObject,
  type JsonSchema,
  type JsonSchemaProperty,
  type JsonValue,
  type PrimitiveField,
  type PrimitiveFieldType,
  type SchemaField,
  type SchemaFieldType,
  type SchemaFieldUpdate,
  type VisualSchema,
} from '../types.js';
import { classifyValue, findRefType, getRefTypeById, type RefTypeId } from '../ref-types.js';
import { isScalarFieldType, scalarFromJsonSchema, scalarToJsonSchema } from '../field-types.js';
import { isDataTypeReference } from '../data-types.js';
import {
  appendExtraKeywords,
  extraKeywordsOf,
  fieldKeywords,
  itemKeywords,
  NULLABLE_FIELD_TYPES,
  ROOT_KEYWORDS,
  typeAllowsNull,
  typeIndependentKeywords,
} from './schema-keywords.js';

/** The root keywords of a schema created in the editor. */
const NEW_SCHEMA_ROOT_KEYWORDS: JsonObject = {
  $schema: 'http://json-schema.org/draft-07/schema#',
  additionalProperties: true,
};

// Re-exported for schema UI consumers; the labels themselves are defined once
// in the field-type registry.
export { FIELD_TYPE_LABELS } from '../field-types.js';

/** True when a SchemaFieldType is one of the registered ref-typed field types. */
function isRefFieldType(type: SchemaFieldType): type is RefTypeId {
  return type === 'richTextInline' || type === 'richTextBlock' || type === 'richTextFields';
}

/**
 * Convert a visual schema to JSON Schema format.
 */
export function visualSchemaToJsonSchema(visual: VisualSchema): JsonSchema {
  const properties: Record<string, JsonSchemaProperty> = {};
  const required: string[] = [];

  for (const field of visual.fields) {
    properties[field.name] = fieldToJsonSchemaProperty(field);
    if (field.required) {
      required.push(field.name);
    }
  }

  const rootKeywords = visual.rootKeywords ?? NEW_SCHEMA_ROOT_KEYWORDS;
  const schema: Record<string, unknown> = {};
  if (rootKeywords.$schema !== undefined) schema.$schema = rootKeywords.$schema;
  schema.type = 'object';
  schema.properties = properties;
  if (required.length > 0) schema.required = required;
  if (visual.basedOn) {
    // Rejecting the fields it does not name would reject the data type's: they are named only in it.
    const { additionalProperties, ...kept } = rootKeywords;
    appendExtraKeywords(schema, additionalProperties === false ? kept : rootKeywords);
    return basedOn(visual.basedOn, schema as JsonObject) as unknown as JsonSchema;
  }
  appendExtraKeywords(schema, rootKeywords);
  return schema as unknown as JsonSchema;
}

/**
 * True when the schema says nothing about the data: it has no fields, is not based on a data type,
 * and its root has only the dialect and an `additionalProperties` that allows any. Such a schema is
 * stored as none. A root keyword such as `title`, or what the values of a map are, is something.
 */
export function saysNothing(visual: VisualSchema): boolean {
  if (visual.fields.length > 0 || visual.basedOn !== undefined) return false;
  return Object.entries(visual.rootKeywords ?? {}).every(
    ([keyword, value]) =>
      keyword === '$schema' || (keyword === 'additionalProperties' && value === true),
  );
}

/**
 * Convert a single field to a JSON Schema property.
 */
export function fieldToJsonSchemaProperty(field: SchemaField): JsonSchemaProperty {
  // A data type is its reference; annotations beside it are the field's own.
  if (field.type === 'dataType') {
    const prop: JsonSchemaProperty = { $ref: field.ref };
    if (field.title !== undefined) prop.title = field.title;
    if (field.description) prop.description = field.description;
    if (field.default !== undefined) prop.default = field.default;
    appendExtraKeywords(prop, field.extraKeywords);
    return prop;
  }

  // Ref-based field types are stored as a `$ref` to their canonical schema URL
  // (no `type` key). The registry resolves the field type to its URL.
  if (isRefFieldType(field.type)) {
    const prop: JsonSchemaProperty = { $ref: getRefTypeById(field.type).url };
    if (field.title !== undefined) prop.title = field.title;
    if (field.description) prop.description = field.description;
    if (field.default !== undefined) prop.default = field.default;
    appendExtraKeywords(prop, field.extraKeywords);
    return prop;
  }

  // Scalars map to a JSON Schema { type, format? } per the field-type registry
  // (date → string/date, date-time → string/date-time, etc.).
  const scalar = isScalarFieldType(field.type) ? scalarToJsonSchema(field.type) : null;
  const baseType = scalar ? scalar.type : field.type;
  const nullable = isNullable(field);
  const prop: JsonSchemaProperty = { type: nullable ? [baseType, 'null'] : baseType };
  if (scalar?.format) {
    prop.format = scalar.format;
  }

  // String format (e.g. "email"/"uri") — the date formats are covered above.
  if (field.type === 'string' && 'format' in field && field.format) {
    prop.format = field.format;
  }

  if (field.title !== undefined) {
    prop.title = field.title;
  }

  if (field.description) {
    prop.description = field.description;
  }

  if (field.default !== undefined) {
    prop.default = field.default;
  }

  // Text rules. Null joins the allowed values when the field may be null, or
  // `enum` would rule out what `type` allows.
  if (field.type === 'string') {
    if (field.pattern !== undefined) prop.pattern = field.pattern;
    if (field.minLength !== undefined) prop.minLength = field.minLength;
    if (field.maxLength !== undefined) prop.maxLength = field.maxLength;
    if (field.enum !== undefined && field.enum.length > 0) {
      prop.enum = nullable ? [...field.enum, null] : [...field.enum];
    }
  }

  // Numeric constraints
  if (field.type === 'number' || field.type === 'integer') {
    if (field.minimum !== undefined) prop.minimum = field.minimum;
    if (field.maximum !== undefined) prop.maximum = field.maximum;
  }

  if (field.type === 'array' && field.arrayItemType && !field.itemsUnspecified) {
    if (field.arrayItemType === 'object' && field.nestedFields) {
      // Array of objects
      const nestedRequired = field.nestedFields.filter((f) => f.required).map((f) => f.name);
      prop.items = {
        type: 'object',
        properties: nestedFieldsToProperties(field.nestedFields),
      };
      if (nestedRequired.length > 0) {
        prop.items.required = nestedRequired;
      }
    } else if (field.arrayItemType === 'dataType' && field.itemRef) {
      prop.items = { $ref: field.itemRef };
    } else if (isRefFieldType(field.arrayItemType)) {
      prop.items = { $ref: getRefTypeById(field.arrayItemType).url };
    } else if (isScalarFieldType(field.arrayItemType)) {
      // Scalars (incl. date / date-time) must map through the registry so a
      // list item serializes to a valid JSON Schema `{ type, format? }` —
      // `{ type: 'string', format: 'date-time' }`, not `{ type: 'datetime' }`.
      const itemScalar = scalarToJsonSchema(field.arrayItemType);
      prop.items = itemScalar.format
        ? { type: itemScalar.type, format: itemScalar.format }
        : { type: itemScalar.type };
    } else {
      prop.items = { type: field.arrayItemType };
    }
    if (prop.items) appendExtraKeywords(prop.items, field.itemExtraKeywords);
  }

  if (field.type === 'array') {
    if (field.minItems !== undefined) {
      prop.minItems = field.minItems;
    }
    if (field.maxItems !== undefined) {
      prop.maxItems = field.maxItems;
    }
    if (field.uniqueItems) {
      prop.uniqueItems = true;
    }
  }

  if (field.type === 'object' && field.nestedFields) {
    prop.properties = nestedFieldsToProperties(field.nestedFields);
    const nestedRequired = field.nestedFields.filter((f) => f.required).map((f) => f.name);
    if (nestedRequired.length > 0) {
      prop.required = nestedRequired;
    }
  }

  if (field.type === 'object' && field.rejectUnknownFields) {
    prop.additionalProperties = false;
  }

  appendExtraKeywords(prop, field.extraKeywords);
  return prop;
}

/** True when the field's value may also be null; only scalar types can say so. */
function isNullable(field: SchemaField): boolean {
  return 'nullable' in field && field.nullable === true && NULLABLE_FIELD_TYPES.has(field.type);
}

/**
 * Convert nested fields to JSON Schema properties.
 */
function nestedFieldsToProperties(fields: SchemaField[]): Record<string, JsonSchemaProperty> {
  const properties: Record<string, JsonSchemaProperty> = {};
  for (const field of fields) {
    properties[field.name] = fieldToJsonSchemaProperty(field);
  }
  return properties;
}

/**
 * Convert a JSON Schema to a visual schema.
 *
 * Field IDs are deterministic based on their path (e.g., `field:name`,
 * `field:address.street`) so that UI state like expanded-fields survives
 * re-renders without stale random IDs.
 */
export function jsonSchemaToVisualSchema(schema: JsonSchema | JsonObject | null): VisualSchema {
  if (!schema || typeof schema !== 'object') {
    return { fields: [] };
  }

  // A schema based on a data type: the data type, and an object of its own fields.
  const base = basedOnOf(schema);
  const own = base === null ? null : ownPart(schema);
  const jsonSchema = (own ?? schema) as JsonSchema;
  const rootKeywords = extraKeywordsOf(jsonSchema, ROOT_KEYWORDS) ?? {};
  if (base !== null) {
    const ownVisual = jsonSchemaToVisualSchema({
      ...jsonSchema,
      properties: jsonSchema.properties ?? {},
    });
    return { ...ownVisual, basedOn: base };
  }
  if (jsonSchema.type !== 'object' || !jsonSchema.properties) {
    return { fields: [], rootKeywords };
  }

  const requiredFields = new Set(jsonSchema.required || []);
  const fields: SchemaField[] = [];

  for (const [name, prop] of Object.entries(jsonSchema.properties)) {
    fields.push(jsonSchemaPropertyToField(name, prop, requiredFields.has(name), name));
  }

  return { fields, rootKeywords };
}

/**
 * Convert a JSON Schema property to a visual field.
 * Uses a deterministic `field:${path}` ID so UI state survives re-renders.
 */
function jsonSchemaPropertyToField(
  name: string,
  prop: JsonSchemaProperty,
  required: boolean,
  path: string,
): SchemaField {
  // A data type: its reference, with the field's own annotations beside it.
  if (isDataTypeReference(prop.$ref)) {
    const edited = fieldKeywords('dataType', prop);
    const extraKeywords = extraKeywordsOf(prop, edited);
    return {
      id: `field:${path}`,
      name,
      required,
      description: prop.description,
      ...(edited.has('title') ? { title: prop.title } : {}),
      type: 'dataType',
      ref: prop.$ref,
      ...(prop.default !== undefined ? { default: prop.default } : {}),
      ...(extraKeywords ? { extraKeywords } : {}),
    };
  }

  // Ref-based property: detected by $ref to one of the registered schema URLs.
  const refType = findRefType(prop.$ref);
  if (refType !== null) {
    const edited = fieldKeywords(refType.id, prop);
    const extraKeywords = extraKeywordsOf(prop, edited);
    return {
      id: `field:${path}`,
      name,
      required,
      description: prop.description,
      ...(edited.has('title') ? { title: prop.title } : {}),
      type: refType.id,
      ...(prop.default !== undefined ? { default: prop.default } : {}),
      ...(extraKeywords ? { extraKeywords } : {}),
    };
  }

  // `[type, "null"]` names the field's type and lets null through as well.
  const rawType = Array.isArray(prop.type)
    ? (prop.type.find((t) => t !== 'null') ?? prop.type[0])
    : prop.type;
  // Resolve scalars (incl. date / date-time) via the registry; everything else
  // (array, object, or a string carrying another format) keeps rawType.
  const type = scalarFromJsonSchema(rawType, prop.format) ?? rawType;
  const edited = fieldKeywords(type as SchemaFieldType, prop);
  const extraKeywords = extraKeywordsOf(prop, edited);
  const baseField = {
    id: `field:${path}`,
    name,
    required,
    description: prop.description,
    default: prop.default,
    ...(edited.has('title') ? { title: prop.title } : {}),
    ...(extraKeywords ? { extraKeywords } : {}),
  };

  if (type === 'array') {
    const itemRefType = findRefType(prop.items?.$ref);
    const itemDataType = isDataTypeReference(prop.items?.$ref) ? prop.items.$ref : undefined;
    const itemRawType = Array.isArray(prop.items?.type) ? prop.items?.type[0] : prop.items?.type;
    const itemType: SchemaFieldType = itemDataType
      ? 'dataType'
      : itemRefType !== null
        ? itemRefType.id
        : // Recover date / date-time list items from `{ type, format }`, mirroring
          // the top-level scalar resolution above.
          ((scalarFromJsonSchema(itemRawType, prop.items?.format) ??
            itemRawType ??
            'string') as SchemaFieldType);
    const itemExtraKeywords = prop.items
      ? extraKeywordsOf(prop.items, itemKeywords(itemType))
      : undefined;
    const nestedFields =
      itemType === 'object' && prop.items?.properties
        ? Object.entries(prop.items.properties).map(([n, p]) =>
            jsonSchemaPropertyToField(
              n,
              p,
              new Set(prop.items?.required || []).has(n),
              `${path}.${n}`,
            ),
          )
        : undefined;
    return {
      ...baseField,
      type: 'array' as const,
      arrayItemType: itemType,
      nestedFields,
      ...(prop.minItems !== undefined ? { minItems: prop.minItems } : {}),
      ...(prop.maxItems !== undefined ? { maxItems: prop.maxItems } : {}),
      ...(edited.has('uniqueItems') ? { uniqueItems: true } : {}),
      ...(itemExtraKeywords ? { itemExtraKeywords } : {}),
      ...(prop.items === undefined ? { itemsUnspecified: true } : {}),
      ...(itemDataType ? { itemRef: itemDataType } : {}),
    };
  }

  if (type === 'object') {
    const nestedRequired = new Set(prop.required || []);
    const nestedFields = prop.properties
      ? Object.entries(prop.properties).map(([n, p]) =>
          jsonSchemaPropertyToField(n, p, nestedRequired.has(n), `${path}.${n}`),
        )
      : undefined;
    return {
      ...baseField,
      type: 'object' as const,
      nestedFields,
      ...(edited.has('additionalProperties') ? { rejectUnknownFields: true } : {}),
    };
  }

  // Primitive types — carry over format, minimum, maximum
  const primitiveField: PrimitiveField = {
    ...baseField,
    type: type as PrimitiveFieldType,
  };

  // A `string` that survived scalar resolution carries a non-date format
  // constraint (email, uri, or any other); the date formats already became
  // their own types.
  if (type === 'string' && prop.format) {
    primitiveField.format = prop.format;
  }

  if (typeAllowsNull(prop.type) && NULLABLE_FIELD_TYPES.has(type as SchemaFieldType)) {
    primitiveField.nullable = true;
  }

  if (type === 'string') {
    if (edited.has('pattern')) primitiveField.pattern = prop.pattern;
    if (edited.has('minLength')) primitiveField.minLength = prop.minLength;
    if (edited.has('maxLength')) primitiveField.maxLength = prop.maxLength;
    if (edited.has('enum')) {
      primitiveField.enum = (prop.enum ?? []).filter((v): v is string => typeof v === 'string');
    }
  }

  // Numeric constraints
  if (type === 'number' || type === 'integer') {
    if (prop.minimum !== undefined) primitiveField.minimum = prop.minimum;
    if (prop.maximum !== undefined) primitiveField.maximum = prop.maximum;
  }

  return primitiveField;
}

/**
 * Generate a draft schema from a data example.
 * Infers types from values and defaults all fields to optional.
 */
export function generateSchemaFromData(data: JsonObject): VisualSchema {
  const fields: SchemaField[] = [];

  for (const [name, value] of Object.entries(data)) {
    fields.push(inferFieldFromValue(name, value, name));
  }

  return { fields };
}

/**
 * Infer a schema field from a value.
 * Uses deterministic path-based IDs for consistency.
 */
function inferFieldFromValue(name: string, value: JsonValue, path: string): SchemaField {
  const baseField = {
    id: `field:${path}`,
    name,
    required: false,
  };
  const type = inferType(value);

  if (type === 'array' && Array.isArray(value)) {
    const firstItem = value.length > 0 ? value[0] : null;
    const arrayItemType = inferType(firstItem);
    const nestedFields =
      typeof firstItem === 'object' && firstItem !== null && !Array.isArray(firstItem)
        ? Object.entries(firstItem).map(([n, v]) => inferFieldFromValue(n, v, `${path}.${n}`))
        : undefined;
    return {
      ...baseField,
      type: 'array' as const,
      arrayItemType,
      nestedFields,
    };
  }

  if (type === 'object' && typeof value === 'object' && value !== null && !Array.isArray(value)) {
    return {
      ...baseField,
      type: 'object' as const,
      nestedFields: Object.entries(value).map(([n, v]) =>
        inferFieldFromValue(n, v, `${path}.${n}`),
      ),
    };
  }

  // Primitive types
  return {
    ...baseField,
    type: type as PrimitiveFieldType,
  };
}

/**
 * Infer the JSON Schema type from a value.
 */
/** ISO date pattern: YYYY-MM-DD */
const ISO_DATE_RE = /^\d{4}-\d{2}-\d{2}$/;

/**
 * ISO date-time pattern: YYYY-MM-DDThh:mm with optional seconds, optional
 * fractional seconds (only when seconds are present), and optional timezone.
 * Seconds are optional to match the `datetime-local` picker and the backend
 * validator, which both accept `…Thh:mm` — otherwise inference would fall back
 * to `string` for seconds-less but valid date-times.
 */
const ISO_DATETIME_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:\d{2})?$/;

function inferType(value: JsonValue): SchemaFieldType {
  if (value === null) {
    return 'string'; // Default null to string
  }
  if (Array.isArray(value)) {
    return 'array';
  }
  if (typeof value === 'object') {
    // Ref-based shapes (rich-text doc, etc.) — first registered type whose
    // shallow shape check passes wins. Falls back to plain `object`.
    const refType = classifyValue(value);
    if (refType !== null) return refType.id;
    return 'object';
  }
  if (typeof value === 'boolean') {
    return 'boolean';
  }
  if (typeof value === 'number') {
    return Number.isInteger(value) ? 'integer' : 'number';
  }
  if (typeof value === 'string' && ISO_DATE_RE.test(value)) {
    return 'date';
  }
  if (typeof value === 'string' && ISO_DATETIME_RE.test(value)) {
    return 'datetime';
  }
  return 'string';
}

/** Valid field name: starts with letter or underscore, contains only letters, digits, underscores. */
const VALID_FIELD_NAME_RE = /^[a-zA-Z_][a-zA-Z0-9_]*$/;

/**
 * Check whether a field name is a valid identifier.
 * Rejects dashes, dots, spaces, and other special characters that break JSONata expressions.
 */
export function isValidFieldName(name: string): boolean {
  return VALID_FIELD_NAME_RE.test(name);
}

/**
 * Create an empty field with default values.
 */
export function createEmptyField(name = 'newField'): SchemaField {
  return {
    id: nanoid(),
    name,
    type: 'string',
    required: false,
  };
}

/**
 * Apply updates to a schema field, returning a properly typed SchemaField.
 * Handles type changes by constructing the appropriate discriminated union variant.
 */
export function applyFieldUpdate(field: SchemaField, updates: SchemaFieldUpdate): SchemaField {
  const type = updates.type ?? field.type;
  // Drop the default on type change, like format/minimum/maximum below.
  const sameType = type === field.type;
  const existingDefault = sameType ? field.default : undefined;
  const defaultValue = 'default' in updates ? updates.default : existingDefault;
  // Kept keywords may only make sense for the old type (a `pattern` on a number),
  // so a type change keeps only the ones that mean the same on any type.
  // A keyword the update sets is edited from now on, so a value kept for it
  // (one the panel could not show) gives way.
  const extraKeywords = withTextFieldKeywords(
    withoutKeywords(
      sameType ? field.extraKeywords : typeIndependentKeywords(field.extraKeywords),
      keywordsSetBy(updates),
    ),
    type,
    updates,
  );
  // The title means the same on any type, so it survives a type change.
  const title = 'title' in updates ? updates.title : field.title;
  const baseField = {
    id: field.id,
    name: updates.name ?? field.name,
    required: updates.required ?? field.required,
    description: 'description' in updates ? updates.description : field.description,
    default: defaultValue,
    ...(title !== undefined ? { title } : {}),
    ...(extraKeywords ? { extraKeywords } : {}),
  };

  if (type === 'dataType') {
    const ref = updates.ref ?? (field.type === 'dataType' ? field.ref : undefined);
    if (ref === undefined) throw new Error('A data type field names its data type');
    return { ...baseField, type: 'dataType' as const, ref };
  }

  if (type === 'array') {
    const arrayItemType =
      updates.arrayItemType ?? (field.type === 'array' ? field.arrayItemType : 'string');
    const itemRef =
      arrayItemType !== 'dataType'
        ? undefined
        : (updates.itemRef ?? (field.type === 'array' ? field.itemRef : undefined));
    const sameItems = field.type === 'array' && arrayItemType === field.arrayItemType;
    const itemExtraKeywords =
      field.type !== 'array'
        ? undefined
        : sameItems
          ? field.itemExtraKeywords
          : typeIndependentKeywords(field.itemExtraKeywords);
    // Choosing an item type gives a list without `items` one.
    const itemsUnspecified =
      field.type === 'array' && field.itemsUnspecified && updates.arrayItemType === undefined;
    const nestedFields =
      updates.nestedFields !== undefined
        ? updates.nestedFields
        : field.type === 'array'
          ? field.nestedFields
          : undefined;
    const minItems =
      'minItems' in updates
        ? updates.minItems
        : field.type === 'array'
          ? field.minItems
          : undefined;
    const maxItems =
      'maxItems' in updates
        ? updates.maxItems
        : field.type === 'array'
          ? field.maxItems
          : undefined;
    const uniqueItems =
      'uniqueItems' in updates
        ? updates.uniqueItems
        : field.type === 'array'
          ? field.uniqueItems
          : undefined;
    return {
      ...baseField,
      type: 'array' as const,
      arrayItemType,
      nestedFields,
      ...(minItems !== undefined ? { minItems } : {}),
      ...(maxItems !== undefined ? { maxItems } : {}),
      ...(uniqueItems ? { uniqueItems: true } : {}),
      ...(itemExtraKeywords ? { itemExtraKeywords } : {}),
      ...(itemsUnspecified ? { itemsUnspecified: true } : {}),
      ...(itemRef !== undefined ? { itemRef } : {}),
    };
  }

  if (type === 'object') {
    const nestedFields =
      updates.nestedFields !== undefined
        ? updates.nestedFields
        : field.type === 'object'
          ? field.nestedFields
          : undefined;
    const rejectUnknownFields =
      'rejectUnknownFields' in updates
        ? updates.rejectUnknownFields
        : field.type === 'object'
          ? field.rejectUnknownFields
          : undefined;
    return {
      ...baseField,
      type: 'object' as const,
      nestedFields,
      ...(rejectUnknownFields ? { rejectUnknownFields: true } : {}),
    };
  }

  // Primitive types — only carry over constraints that are relevant to the new type.
  // When the type changes, constraints from the old type are dropped.
  const old =
    field.type !== 'array' && field.type !== 'object' && field.type !== 'dataType' ? field : null;
  const oldIsPrimitive = old !== null;
  const isNumeric = type === 'number' || type === 'integer';
  const isString = type === 'string' || type === 'date';

  // Format: only relevant for string types, carry over only if type didn't change
  const existingFormat = sameType && isString && oldIsPrimitive ? old?.format : undefined;
  const format = 'format' in updates ? updates.format : existingFormat;

  // Minimum/maximum: only relevant for numeric types, carry over only if type didn't change
  const existingMinimum = sameType && isNumeric && oldIsPrimitive ? old?.minimum : undefined;
  const existingMaximum = sameType && isNumeric && oldIsPrimitive ? old?.maximum : undefined;
  const minimum = 'minimum' in updates ? updates.minimum : existingMinimum;
  const maximum = 'maximum' in updates ? updates.maximum : existingMaximum;

  // Null stays allowed across a change between types that can be null.
  const canBeNull = NULLABLE_FIELD_TYPES.has(type);
  const existingNullable =
    canBeNull && oldIsPrimitive && NULLABLE_FIELD_TYPES.has(field.type) ? old?.nullable : undefined;
  const nullable = canBeNull && ('nullable' in updates ? updates.nullable : existingNullable);

  // Text rules: only for text, carried over only while the type stays text.
  const textRules = type === 'string' && sameType && field.type === 'string' ? field : undefined;
  const pick = <K extends 'enum' | 'pattern' | 'minLength' | 'maxLength'>(key: K) =>
    type !== 'string' ? undefined : key in updates ? updates[key] : textRules?.[key];
  const allowed = pick('enum');
  const pattern = pick('pattern');
  const minLength = pick('minLength');
  const maxLength = pick('maxLength');

  return {
    ...baseField,
    type: type as PrimitiveFieldType,
    ...(format !== undefined ? { format } : {}),
    ...(minimum !== undefined ? { minimum } : {}),
    ...(maximum !== undefined ? { maximum } : {}),
    ...(nullable ? { nullable: true } : {}),
    ...(allowed !== undefined && allowed.length > 0 ? { enum: allowed } : {}),
    ...(pattern !== undefined ? { pattern } : {}),
    ...(minLength !== undefined ? { minLength } : {}),
    ...(maxLength !== undefined ? { maxLength } : {}),
  };
}

/** The JSON Schema keyword each edited model property writes. */
const KEYWORD_OF_UPDATE: Partial<Record<keyof SchemaFieldUpdate, string>> = {
  title: 'title',
  enum: 'enum',
  pattern: 'pattern',
  minLength: 'minLength',
  maxLength: 'maxLength',
  uniqueItems: 'uniqueItems',
  rejectUnknownFields: 'additionalProperties',
};

/**
 * [extras] with what a rich-text field offers as [updates] set it: kept in its kept keywords, where
 * the contract has it, each source's empty lists left out, and the keyword when the field offers none.
 */
function withTextFieldKeywords(
  extras: JsonObject | undefined,
  type: SchemaFieldType,
  updates: SchemaFieldUpdate,
): JsonObject | undefined {
  if (type !== 'richTextFields' || !('textOffer' in updates)) return extras;
  const next: JsonObject = { ...extras };
  const offer = updates.textOffer;
  if (offer) {
    // A source names no catalog for the template's own, and leaves out a selector it does not use:
    // an empty list is refused, and a source with neither takes every text of its catalogs.
    next[TEXT_OFFERS_KEYWORD] = {
      sources: offer.sources.map((source) => ({
        ...(source.catalog ? { catalog: source.catalog } : {}),
        ...(source.texts && source.texts.length > 0 ? { texts: source.texts } : {}),
        ...(source.tags && source.tags.length > 0 ? { tags: source.tags } : {}),
      })),
      // A role left unbound is left out: its values become blanks.
      ...(offer.roles && Object.keys(offer.roles).length > 0 ? { roles: offer.roles } : {}),
    };
  } else {
    delete next[TEXT_OFFERS_KEYWORD];
  }
  return Object.keys(next).length > 0 ? next : undefined;
}

function keywordsSetBy(updates: SchemaFieldUpdate): string[] {
  return Object.entries(KEYWORD_OF_UPDATE)
    .filter(([key]) => key in updates)
    .map(([, keyword]) => keyword);
}

function withoutKeywords(
  extras: JsonObject | undefined,
  keywords: readonly string[],
): JsonObject | undefined {
  if (!extras || keywords.length === 0) return extras;
  const kept = Object.fromEntries(
    Object.entries(extras).filter(([keyword]) => !keywords.includes(keyword)),
  );
  return Object.keys(kept).length > 0 ? kept : undefined;
}

/**
 * Get all paths from a schema (for expression matching).
 */
export function getSchemaFieldPaths(schema: VisualSchema): Set<string> {
  const paths = new Set<string>();

  function traverse(fields: SchemaField[], prefix = '') {
    for (const field of fields) {
      const path = prefix ? `${prefix}.${field.name}` : field.name;
      paths.add(path);

      if (field.type === 'object' && field.nestedFields) {
        traverse(field.nestedFields, path);
      }

      if (field.type === 'array') {
        const arrayPath = `${path}[]`;
        paths.add(arrayPath);

        if (field.arrayItemType === 'object' && field.nestedFields) {
          traverse(field.nestedFields, arrayPath);
        }
      }
    }
  }

  traverse(schema.fields);
  return paths;
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { findRefType } from '../ref-types.js';
import type { JsonArray, JsonObject, JsonSchema, JsonSchemaProperty, JsonValue } from '../types.js';
import {
  resolveSchemaForValue,
  resolveSchemaVariants,
  resolveVariantForValue,
} from '../../json-schema/schema-resolution.js';
import { sameJson } from '../../json-schema/schema-node.js';
import type { ExampleField, ExampleValueProvider } from './example-value-provider.js';

const GENERATED_DATE = '2024-01-01';
const GENERATED_DATE_TIME = '2024-01-01T12:00:00Z';

type SchemaNode = JsonSchemaProperty & {
  type?: string | string[];
};

const NO_SEMANTIC_VALUES: ExampleValueProvider = {
  string: () => undefined,
  number: () => undefined,
  boolean: () => undefined,
  arrayLength: () => undefined,
};

/**
 * Complete example data from a JSON Schema without replacing authored values.
 * Missing nested properties and array items are filled recursively, up to where a schema that
 * refers to itself repeats: what is missing from there on stays out.
 */
export function completeExampleFromSchema(
  schema: JsonSchema | JsonObject,
  existing: JsonObject,
  semanticValues: ExampleValueProvider = NO_SEMANTIC_VALUES,
): JsonObject {
  return completeObject(
    schema as SchemaNode,
    schema as JsonObject,
    existing,
    semanticValues,
    0,
    [],
    new Set(),
  );
}

/**
 * Fills in a *required* property's `default` where `data` has no value for it,
 * recursing into nested `object` properties. Unlike {@link completeExampleFromSchema},
 * a property with no `default` is left absent rather than filled with a generated
 * placeholder — this is for seeding a brand-new example, not for the explicit
 * "generate example data" action. An optional field is left for that action instead:
 * setting its default here would suggest the field was filled in deliberately.
 *
 * With `includeOptional`, optional properties' defaults are filled as well, giving
 * the data exactly as preview and generation see it (the backend's `applyDefaults`).
 */
export function applySchemaDefaults(
  schema: JsonSchema | JsonObject,
  data: JsonObject,
  options: { includeOptional?: boolean } = {},
): JsonObject {
  const result = structuredClone(data);
  applyDefaultsInPlace(schema as SchemaNode, result, options.includeOptional ?? false);
  return result;
}

function applyDefaultsInPlace(
  schema: SchemaNode,
  data: JsonObject,
  includeOptional: boolean,
): void {
  const required = new Set(schema.required ?? []);
  for (const [name, propertySchema] of Object.entries(schema.properties ?? {})) {
    const prop = propertySchema as SchemaNode;

    if (
      (includeOptional || required.has(name)) &&
      !Object.prototype.hasOwnProperty.call(data, name) &&
      Object.prototype.hasOwnProperty.call(prop, 'default')
    ) {
      data[name] = structuredClone(prop.default as JsonValue);
    }

    const nested = data[name];
    if (isJsonObject(nested)) {
      applyDefaultsInPlace(prop, nested, includeOptional);
    }
  }
}

function completeObject(
  schema: SchemaNode,
  rootSchema: JsonObject,
  existing: JsonObject,
  semanticValues: ExampleValueProvider,
  depth: number,
  path: readonly (string | number)[],
  openRefs: ReadonlySet<string>,
): JsonObject {
  if (depth > 20) return structuredClone(existing);

  const result = structuredClone(existing);
  for (const [name, propertySchema] of Object.entries(schema.properties ?? {})) {
    const present = Object.prototype.hasOwnProperty.call(existing, name);
    const value = completeValue(
      propertySchema as SchemaNode,
      rootSchema,
      existing[name],
      present,
      {
        name,
        title: propertySchema.title,
        description: propertySchema.description,
        path: [...path, name],
      },
      semanticValues,
      depth + 1,
      openRefs,
      schema.required?.includes(name) ?? false,
    );
    if (value !== undefined) result[name] = value;
  }
  return result;
}

/**
 * The value of one field or item, or `undefined` to leave it out: a missing one whose schema is
 * already being filled in further up ([openRefs]) would nest without end. One that is [needed] gets
 * a value from an alternative that does not repeat, when its schema has one.
 */
function completeValue(
  originalSchema: SchemaNode,
  rootSchema: JsonObject,
  existing: JsonValue | undefined,
  present: boolean,
  field: ExampleField,
  semanticValues: ExampleValueProvider,
  depth: number,
  openRefs: ReadonlySet<string>,
  needed: boolean,
): JsonValue | undefined {
  if (depth > 20) return present ? structuredClone(existing as JsonValue) : undefined;

  const refType = findRefType(originalSchema.$ref);
  if (refType) {
    const hasUsableRefValue =
      present &&
      existing !== '' &&
      existing !== null &&
      refType.shallowShapeCheck(existing as JsonValue) === null;
    return hasUsableRefValue ? structuredClone(existing as JsonValue) : refType.defaultValue();
  }

  const repeats = (variant: { resolvingRefs: ReadonlySet<string> }) =>
    [...variant.resolvingRefs].some((reference) => openRefs.has(reference));
  let variant = resolveVariantForValue(originalSchema, rootSchema, present ? existing : null);
  if (!present && repeats(variant)) {
    const other = needed
      ? resolveSchemaVariants(originalSchema, rootSchema).find((candidate) => !repeats(candidate))
      : undefined;
    if (!other) return undefined;
    variant = other;
  }
  const schema = variant.schema as SchemaNode;
  const nextRefs = new Set([...openRefs, ...variant.resolvingRefs]);
  const type = resolveType(schema);
  const hasUsableExistingValue =
    present &&
    existing !== '' &&
    (existing === null
      ? schemaAllowsNull(originalSchema, rootSchema, new Set())
      : valueMatchesSchemaType(existing as JsonValue, type));

  if (hasUsableExistingValue) {
    if (type === 'object' && isJsonObject(existing)) {
      return completeObject(
        schema,
        rootSchema,
        existing,
        semanticValues,
        depth,
        field.path ?? [],
        nextRefs,
      );
    }
    if (type === 'array' && Array.isArray(existing)) {
      return completeArray(schema, rootSchema, existing, field, semanticValues, depth, nextRefs);
    }
    return structuredClone(existing as JsonValue);
  }

  if (Object.prototype.hasOwnProperty.call(schema, 'const')) {
    return structuredClone(schema.const as JsonValue);
  }
  if (Object.prototype.hasOwnProperty.call(schema, 'default')) {
    return completeGeneratedContainer(
      schema,
      rootSchema,
      schema.default as JsonValue,
      field,
      semanticValues,
      depth,
      nextRefs,
    );
  }
  if (schema.enum && schema.enum.length > 0) {
    return structuredClone(schema.enum[0]);
  }

  switch (type) {
    case 'object':
      return completeObject(
        schema,
        rootSchema,
        {},
        semanticValues,
        depth,
        field.path ?? [],
        nextRefs,
      );
    case 'array':
      return completeArray(schema, rootSchema, [], field, semanticValues, depth, nextRefs);
    case 'boolean':
      return semanticValues.boolean(field) ?? false;
    case 'integer':
      return generateNumber(schema, true, semanticValues.number(field));
    case 'number':
      return generateNumber(schema, false, semanticValues.number(field));
    case 'null':
      return null;
    case 'string':
    default:
      return generateString(schema, semanticValues.string(field, { format: schema.format }));
  }
}

function completeGeneratedContainer(
  schema: SchemaNode,
  rootSchema: JsonObject,
  generated: JsonValue,
  field: ExampleField,
  semanticValues: ExampleValueProvider,
  depth: number,
  openRefs: ReadonlySet<string>,
): JsonValue {
  const type = resolveType(schema);
  if (type === 'object' && isJsonObject(generated)) {
    return completeObject(
      schema,
      rootSchema,
      generated,
      semanticValues,
      depth,
      field.path ?? [],
      openRefs,
    );
  }
  if (type === 'array' && Array.isArray(generated)) {
    return completeArray(schema, rootSchema, generated, field, semanticValues, depth, openRefs);
  }
  return structuredClone(generated);
}

function completeArray(
  schema: SchemaNode,
  rootSchema: JsonObject,
  existing: JsonArray,
  field: ExampleField,
  semanticValues: ExampleValueProvider,
  depth: number,
  openRefs: ReadonlySet<string>,
): JsonArray {
  const result = structuredClone(existing);
  if (!schema.items) return result;

  for (let index = 0; index < result.length; index += 1) {
    const itemField = arrayItemField(field, index);
    const completed = completeValue(
      schema.items as SchemaNode,
      rootSchema,
      result[index],
      true,
      itemField,
      semanticValues,
      depth + 1,
      openRefs,
      true,
    );
    if (completed !== undefined) result[index] = completed;
  }

  const minimum = Math.max(0, schema.minItems ?? 0);
  const fallbackTarget = Math.max(minimum, result.length === 0 ? 1 : result.length);
  const suggestedTarget = semanticValues.arrayLength(field, {
    minimum,
    maximum: schema.maxItems,
  });
  const unconstrainedTarget = Math.max(fallbackTarget, suggestedTarget ?? 0);
  const target =
    schema.maxItems === undefined
      ? unconstrainedTarget
      : Math.min(unconstrainedTarget, schema.maxItems);
  while (result.length < target) {
    const itemField = arrayItemField(field, result.length);
    const item = completeValue(
      schema.items as SchemaNode,
      rootSchema,
      undefined,
      false,
      itemField,
      semanticValues,
      depth + 1,
      openRefs,
      result.length < minimum,
    );
    if (item === undefined) break;
    if (schema.uniqueItems !== true) {
      result.push(item);
      continue;
    }
    const itemSchema = resolveSchemaForValue(schema.items, rootSchema, item) as SchemaNode;
    const distinct = distinctItem(item, itemSchema, result);
    // No value left that the list does not hold yet: a longer list would repeat one.
    if (distinct === undefined) break;
    result.push(distinct);
  }
  return result;
}

/**
 * A value for a new item of a list whose items must be unique: the generated
 * one when the list does not hold it yet, otherwise a variation the item's
 * schema still allows, or `undefined` when there is none. Objects and lists are
 * kept as generated; their generated members usually differ already.
 */
function distinctItem(
  item: JsonValue,
  schema: SchemaNode,
  taken: JsonArray,
): JsonValue | undefined {
  const isTaken = (candidate: JsonValue) => taken.some((existing) => sameJson(existing, candidate));
  if (!isTaken(item)) return item;

  if (Object.hasOwn(schema, 'const')) return undefined;
  if (Array.isArray(schema.enum)) return schema.enum.find((allowed) => !isTaken(allowed));

  let attempts = 0;
  for (const candidate of variations(item, schema)) {
    if (!isTaken(candidate)) return candidate;
    if (++attempts >= MAX_VARIATIONS) break;
  }
  return undefined;
}

const MAX_VARIATIONS = 100;

/** Variations of a generated scalar that its schema still allows, nearest first. */
function* variations(item: JsonValue, schema: SchemaNode): Generator<JsonValue> {
  if (typeof item === 'boolean') {
    yield !item;
  } else if (typeof item === 'number') {
    const step = schema.multipleOf && schema.multipleOf > 0 ? schema.multipleOf : 1;
    // Step away from the generated value, up and down, until both sides leave the bounds.
    for (let offset = 1; offset <= MAX_VARIATIONS; offset += 1) {
      const up = roundToStep(item + offset * step, step);
      const down = roundToStep(item - offset * step, step);
      const upFits = withinBounds(up, schema);
      const downFits = withinBounds(down, schema);
      if (!upFits && !downFits) return;
      if (upFits) yield up;
      if (downFits) yield down;
    }
  } else if (typeof item === 'string') {
    for (let n = 2; n <= MAX_VARIATIONS + 1; n += 1) {
      switch (schema.format) {
        case 'date':
          yield shiftDays(GENERATED_DATE, n - 1).slice(0, 10);
          break;
        case 'date-time':
          yield shiftDays(GENERATED_DATE_TIME, n - 1).replace('.000Z', 'Z');
          break;
        case 'uuid':
          yield `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
          break;
        case 'email':
          yield item.replace('@', `${n}@`);
          break;
        default: {
          const suffix = ` ${n}`;
          const room =
            schema.maxLength === undefined ? item.length : schema.maxLength - suffix.length;
          if (room < 0) return;
          yield item.slice(0, room) + suffix;
        }
      }
    }
  }
}

function roundToStep(value: number, step: number): number {
  // Keeps 1.5 + 0.5 from drifting into 1.9999999999999998.
  const decimals = (String(step).split('.')[1] ?? '').length;
  return Number(value.toFixed(decimals));
}

function withinBounds(value: number, schema: SchemaNode): boolean {
  if (schema.minimum !== undefined && value < schema.minimum) return false;
  if (schema.maximum !== undefined && value > schema.maximum) return false;
  if (typeof schema.exclusiveMinimum === 'number' && value <= schema.exclusiveMinimum) return false;
  if (typeof schema.exclusiveMaximum === 'number' && value >= schema.exclusiveMaximum) return false;
  return true;
}

function shiftDays(isoDate: string, days: number): string {
  const date = new Date(isoDate.length === 10 ? `${isoDate}T00:00:00Z` : isoDate);
  date.setUTCDate(date.getUTCDate() + days);
  return date.toISOString();
}

function arrayItemField(field: ExampleField, index: number): ExampleField {
  return {
    ...field,
    path: [...(field.path ?? [field.name]), index],
  };
}

function generateString(schema: SchemaNode, semanticValue?: string): string {
  let value: string;
  switch (schema.format) {
    case 'date':
      value = semanticValue?.match(/^\d{4}-\d{2}-\d{2}$/) ? semanticValue : GENERATED_DATE;
      break;
    case 'date-time':
      value = GENERATED_DATE_TIME;
      break;
    case 'time':
      value = '12:00:00';
      break;
    case 'uuid':
      value = '00000000-0000-4000-8000-000000000000';
      break;
    case 'email':
      value = semanticValue?.includes('@') ? semanticValue : 'example@example.com';
      break;
    case 'uri':
      value = semanticValue?.startsWith('http') ? semanticValue : 'https://example.com';
      break;
    default:
      value = semanticValue ?? 'Example value';
  }

  const minimum = Math.max(0, schema.minLength ?? 0);
  if (value.length < minimum) value = value.padEnd(minimum, 'x');
  if (schema.maxLength !== undefined) value = value.slice(0, schema.maxLength);
  return value;
}

function generateNumber(schema: SchemaNode, integer: boolean, semanticValue?: number): number {
  let value = semanticValue ?? 0;
  if (schema.minimum !== undefined) value = Math.max(value, schema.minimum);
  if (schema.exclusiveMinimum !== undefined) {
    value = Math.max(value, schema.exclusiveMinimum + (integer ? 1 : 0.01));
  }
  if (schema.maximum !== undefined) value = Math.min(value, schema.maximum);
  if (schema.exclusiveMaximum !== undefined) {
    value = Math.min(value, schema.exclusiveMaximum - (integer ? 1 : 0.01));
  }
  if (schema.multipleOf && schema.multipleOf > 0) {
    value = Math.ceil(value / schema.multipleOf) * schema.multipleOf;
  }
  return integer ? Math.ceil(value) : value;
}

function resolveType(schema: SchemaNode): string {
  const types: readonly string[] = Array.isArray(schema.type)
    ? schema.type
    : schema.type
      ? [schema.type]
      : [];
  const nonNullType = types.find((type) => type !== 'null');
  if (nonNullType) return nonNullType;
  if (schema.properties) return 'object';
  if (schema.items) return 'array';
  return types[0] ?? 'string';
}

function isJsonObject(value: unknown): value is JsonObject {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function valueMatchesSchemaType(value: JsonValue, type: string): boolean {
  switch (type) {
    case 'object':
      return isJsonObject(value);
    case 'array':
      return Array.isArray(value);
    case 'integer':
      return typeof value === 'number' && Number.isInteger(value);
    case 'number':
      return typeof value === 'number';
    case 'null':
      return value === null;
    default:
      return typeof value === type;
  }
}

function schemaAllowsNull(
  schema: SchemaNode,
  rootSchema: JsonObject,
  resolvingRefs: ReadonlySet<string>,
): boolean {
  if (Object.prototype.hasOwnProperty.call(schema, 'const')) return schema.const === null;
  if (schema.enum) return schema.enum.includes(null);

  const types: readonly string[] = Array.isArray(schema.type)
    ? schema.type
    : schema.type
      ? [schema.type]
      : [];
  const baseAllowsNull = types.length === 0 || types.includes('null');
  if (!baseAllowsNull) return false;

  if (schema.$ref) {
    if (!schema.$ref.startsWith('#/') || resolvingRefs.has(schema.$ref)) return false;
    const target = resolveNullableLocalReference(rootSchema, schema.$ref);
    if (!target) return false;
    const nextRefs = new Set(resolvingRefs);
    nextRefs.add(schema.$ref);
    if (!schemaAllowsNull(target, rootSchema, nextRefs)) return false;
  }

  if (
    schema.allOf?.some(
      (member) => !schemaAllowsNull(member as SchemaNode, rootSchema, resolvingRefs),
    )
  ) {
    return false;
  }

  const alternatives = schema.oneOf ?? schema.anyOf;
  if (alternatives) {
    return alternatives.some((member) =>
      schemaAllowsNull(member as SchemaNode, rootSchema, resolvingRefs),
    );
  }

  return true;
}

function resolveNullableLocalReference(
  rootSchema: JsonObject,
  reference: string,
): SchemaNode | null {
  let current: unknown = rootSchema;
  for (const encodedSegment of reference.slice(2).split('/')) {
    if (!isJsonObject(current)) return null;
    const segment = encodedSegment.replace(/~1/g, '/').replace(/~0/g, '~');
    current = current[segment];
  }
  return isJsonObject(current) ? (current as SchemaNode) : null;
}

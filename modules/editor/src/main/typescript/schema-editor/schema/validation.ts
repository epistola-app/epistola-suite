// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { findRefType } from '../ref-types.js';
import type {
  JsonObject,
  JsonSchema,
  JsonSchemaProperty,
  JsonValue,
  ValidationError,
} from '../types.js';
import {
  resolveSchemaForValue,
  resolveSchemaVariants,
} from '../../json-schema/schema-resolution.js';

/** ISO date pattern: YYYY-MM-DD */
const ISO_DATE_RE = /^\d{4}-\d{2}-\d{2}$/;

/**
 * ISO date-time pattern: YYYY-MM-DDThh:mm with optional seconds, fractional
 * seconds, and timezone offset. Seconds are optional to match the backend
 * validator (`JsonSchemaValidator.LENIENT_DATE_TIME_PATTERN`) and the renderer
 * (`JsonataEvaluator.parseDateTime`), both of which accept seconds-less values;
 * an over-strict editor regex would reject values those two accept.
 */
const ISO_DATETIME_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:\d{2})?$/;

/** URI pattern: scheme://... */
const URI_RE = /^[a-zA-Z][a-zA-Z0-9+.-]*:\/\/.+$/;

/** RFC 4122 textual form: 8-4-4-4-12 hexadecimal digits. */
const UUID_RE = /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;

/**
 * Result of schema validation.
 */
export interface SchemaValidationResult {
  valid: boolean;
  errors: ValidationError[];
}

/** How data is checked. */
export interface ValidationOptions {
  /**
   * Whether values must match their `format` (contract ADR 0009 part 2): the contract's setting,
   * as the server judges it. Default true.
   */
  checkFormats?: boolean;
}

/**
 * Validate data against a JSON Schema.
 * This is a simplified validator that handles the subset of JSON Schema
 * supported by the visual editor.
 */
export function validateDataAgainstSchema(
  data: JsonObject,
  schema: JsonSchema | JsonObject | null,
  options: ValidationOptions = {},
): SchemaValidationResult {
  const errors: ValidationError[] = [];

  if (!schema) {
    return { valid: true, errors: [] };
  }

  const jsonSchema = resolveSchemaForValue(
    schema as JsonSchemaProperty,
    schema as JsonSchema,
    data,
  ) as JsonSchema;
  if (jsonSchema.type !== 'object') {
    return { valid: true, errors: [] };
  }

  errors.push(...validateObjectMembers(data, jsonSchema, '$', jsonSchema, options));

  return {
    valid: errors.length === 0,
    errors,
  };
}

/**
 * Validate the members of an object value: its required fields, each declared
 * field, and the fields the schema does not declare, which `additionalProperties`
 * may forbid or give a schema of their own.
 */
function validateObjectMembers(
  value: JsonObject,
  schema: JsonSchemaProperty | JsonSchema,
  path: string,
  rootSchema: JsonSchema,
  options: ValidationOptions,
): ValidationError[] {
  const errors: ValidationError[] = [];
  const required = new Set(schema.required ?? []);
  const properties = schema.properties ?? {};
  // `required` asks only that a field is there, so null fills in one that may be null.
  const isMissing = (name: string) =>
    isEmptyValue(value[name]) &&
    !(
      value[name] === null &&
      (!properties[name] || schemaAllowsNull(properties[name], rootSchema))
    );

  for (const field of required) {
    if (isMissing(field)) {
      errors.push({ path: `${path}.${field}`, message: 'is required' });
    }
  }

  for (const [name, propSchema] of Object.entries(properties)) {
    if (!(name in value)) continue;
    // An empty required field was reported as missing above.
    if (required.has(name) && isMissing(name)) continue;
    errors.push(
      ...validateProperty(value[name], propSchema, `${path}.${name}`, rootSchema, {
        ...options,
        objectMember: true,
      }),
    );
  }

  // Which names a pattern covers is the server's to say; one it may cover is not judged here.
  const additional = hasPatternProperties(schema) ? undefined : schema.additionalProperties;
  for (const [name, member] of Object.entries(value)) {
    if (Object.hasOwn(properties, name)) continue;
    if (additional === false) {
      errors.push({ path: `${path}.${name}`, message: 'is not a field of the contract' });
    } else if (isSchemaObject(additional)) {
      errors.push(
        ...validateProperty(member, additional, `${path}.${name}`, rootSchema, {
          ...options,
          objectMember: true,
        }),
      );
    }
  }

  const count = Object.keys(value).length;
  const { minProperties, maxProperties } = schema as JsonSchemaProperty;
  if (typeof minProperties === 'number' && count < minProperties) {
    errors.push({ path, message: `must have at least ${minProperties} fields` });
  }
  if (typeof maxProperties === 'number' && count > maxProperties) {
    errors.push({ path, message: `must have at most ${maxProperties} fields` });
  }

  return errors;
}

function hasPatternProperties(schema: object): boolean {
  const { patternProperties } = schema as { patternProperties?: unknown };
  return typeof patternProperties === 'object' && patternProperties !== null;
}

/**
 * Whether [schema] says it accepts fields it does not name, so having one is no mistake. Which names
 * `patternProperties` covers is left to the server, which matches patterns with a work budget.
 */
export function acceptsOtherFields(schema: object): boolean {
  const { additionalProperties } = schema as { additionalProperties?: unknown };
  return (
    additionalProperties === true ||
    isSchemaObject(additionalProperties) ||
    hasPatternProperties(schema)
  );
}

/**
 * Check if a value is effectively empty (missing, null, or empty string).
 * Used by the required field check — these values mean "not provided" in the form.
 */
function isEmptyValue(value: JsonValue | undefined): boolean {
  return value === undefined || value === null || value === '';
}

/**
 * Validate a single property against its schema.
 * Exported for reuse by `field-validation.ts` (default-value checks).
 */
export function validateProperty(
  value: JsonValue,
  originalSchema: JsonSchemaProperty,
  path: string,
  rootSchema: JsonSchema,
  options: ValidationOptions & { objectMember?: boolean } = {},
): ValidationError[] {
  const errors: ValidationError[] = [];

  if (value === undefined) {
    return errors;
  }

  // Ref-based values: defer to the registered type's shallow shape check.
  // (Backend's networknt validator does the rigorous deep check via the IRI.)
  const refType = findRefType(originalSchema.$ref);
  if (refType !== null) {
    if (value === null) return [{ path, message: nullMessage(options) }];
    const reason = refType.shallowShapeCheck(value);
    if (reason !== null) errors.push({ path, message: reason });
    return errors;
  }

  // The backend validates an explicit null as sent: only a schema that allows
  // null accepts it. (A required field that may not be null is reported as missing.)
  // Resolution picks an editable branch for null, for the form's sake, so every
  // branch is asked here.
  if (value === null) {
    return schemaAllowsNull(originalSchema, rootSchema)
      ? errors
      : [{ path, message: nullMessage(options) }];
  }

  const schema = resolveSchemaForValue(originalSchema, rootSchema, value);

  const allowedValuesError = checkAllowedValues(value, schema);
  if (allowedValuesError !== null) {
    errors.push({ path, message: allowedValuesError });
  }

  if (schema.type === undefined) {
    return errors;
  }

  const expectedTypes = Array.isArray(schema.type) ? schema.type : [schema.type];

  // Type checking
  const actualType = getValueType(value);
  const matchesAnyType = expectedTypes.some((expectedType) =>
    typeMatches(actualType, expectedType),
  );
  if (!matchesAnyType) {
    errors.push({
      path,
      message: `must be ${expectedTypes.join(' or ')}, got ${actualType}`,
    });
    return errors; // Don't continue validating if type is wrong
  }

  // Use the first matching type for further validation
  const expectedType = expectedTypes.find((t) => typeMatches(actualType, t)) || expectedTypes[0];

  // Validate string formats
  if (
    expectedType === 'string' &&
    typeof value === 'string' &&
    schema.format &&
    options.checkFormats !== false
  ) {
    if (schema.format === 'date' && !ISO_DATE_RE.test(value)) {
      errors.push({ path, message: 'must be a valid date (YYYY-MM-DD)' });
    }
    if (schema.format === 'date-time' && !ISO_DATETIME_RE.test(value)) {
      errors.push({ path, message: 'must be a valid date-time (ISO 8601)' });
    }
    if (schema.format === 'uri' && !URI_RE.test(value)) {
      errors.push({ path, message: 'must be a valid URI' });
    }
    if (schema.format === 'email' && !/^\S+@\S+\.\S+$/.test(value)) {
      errors.push({ path, message: 'must be a valid email address' });
    }
    if (schema.format === 'uuid' && !UUID_RE.test(value)) {
      errors.push({ path, message: 'must be a valid UUID' });
    }
  }

  // Validate text length. JSON Schema counts characters (code points), not
  // UTF-16 units. `pattern` is left to the backend, which evaluates
  // author-supplied regular expressions with a work budget; the browser has none.
  if (expectedType === 'string' && typeof value === 'string') {
    const length = codePointLength(value);
    if (typeof schema.minLength === 'number' && length < schema.minLength) {
      errors.push({ path, message: `must be at least ${schema.minLength} characters` });
    }
    if (typeof schema.maxLength === 'number' && length > schema.maxLength) {
      errors.push({ path, message: `must be at most ${schema.maxLength} characters` });
    }
  }

  // Validate numeric range
  if ((expectedType === 'number' || expectedType === 'integer') && typeof value === 'number') {
    if (schema.minimum !== undefined && value < schema.minimum) {
      errors.push({ path, message: `must be >= ${schema.minimum}` });
    }
    if (schema.maximum !== undefined && value > schema.maximum) {
      errors.push({ path, message: `must be <= ${schema.maximum}` });
    }
    // Draft 4 wrote these as booleans next to minimum/maximum; only the numeric
    // form of later drafts is checked here.
    if (typeof schema.exclusiveMinimum === 'number' && value <= schema.exclusiveMinimum) {
      errors.push({ path, message: `must be > ${schema.exclusiveMinimum}` });
    }
    if (typeof schema.exclusiveMaximum === 'number' && value >= schema.exclusiveMaximum) {
      errors.push({ path, message: `must be < ${schema.exclusiveMaximum}` });
    }
    if (typeof schema.multipleOf === 'number' && !isMultipleOf(value, schema.multipleOf)) {
      errors.push({ path, message: `must be a multiple of ${schema.multipleOf}` });
    }
  }

  // Validate array length and items
  if (expectedType === 'array' && Array.isArray(value)) {
    if (schema.minItems !== undefined && value.length < schema.minItems) {
      errors.push({ path, message: `must have at least ${schema.minItems} items` });
    }
    if (schema.maxItems !== undefined && value.length > schema.maxItems) {
      errors.push({ path, message: `must have at most ${schema.maxItems} items` });
    }
    if (schema.uniqueItems === true && hasDuplicates(value)) {
      errors.push({ path, message: 'must not contain the same item twice' });
    }
    if (schema.items) {
      for (let i = 0; i < value.length; i++) {
        const itemErrors = validateProperty(value[i], schema.items, `${path}[${i}]`, rootSchema, {
          checkFormats: options.checkFormats,
        });
        errors.push(...itemErrors);
      }
    }
  }

  // Validate object properties
  if (expectedType === 'object' && isSchemaObject(value)) {
    errors.push(
      ...validateObjectMembers(value, schema, path, rootSchema, {
        checkFormats: options.checkFormats,
      }),
    );
  }

  return errors;
}

function nullMessage(options: { objectMember?: boolean }): string {
  return options.objectMember
    ? 'must not be null; leave the field out instead'
    : 'must not be null';
}

/**
 * True when some branch of the field's schema accepts null. Resolution picks an
 * editable branch for a null value, for the form's sake, so every branch is
 * asked here.
 */
export function schemaAllowsNull(schema: JsonSchemaProperty, rootSchema: JsonSchema): boolean {
  if (findRefType(schema.$ref) !== null) return false;
  return resolveSchemaVariants(schema, rootSchema).some((variant) => allowsNull(variant.schema));
}

/** True when every keyword that constrains the value lets null through. */
function allowsNull(schema: JsonSchemaProperty): boolean {
  const types = schema.type === undefined ? [] : [schema.type].flat();
  if (types.length > 0 && !types.includes('null')) return false;
  return checkAllowedValues(null, schema) === null;
}

/** The message when `enum` or `const` rules the value out, or `null` when they allow it. */
function checkAllowedValues(value: JsonValue, schema: JsonSchemaProperty): string | null {
  if (Array.isArray(schema.enum) && !schema.enum.some((allowed) => sameValue(allowed, value))) {
    return `must be one of: ${schema.enum.map(describeValue).join(', ')}`;
  }
  if ('const' in schema && schema.const !== undefined && !sameValue(schema.const, value)) {
    return `must be ${describeValue(schema.const)}`;
  }
  return null;
}

function describeValue(value: JsonValue): string {
  return typeof value === 'string' ? value : JSON.stringify(value);
}

/** JSON equality: objects compare by their members whatever the key order. */
function sameValue(left: JsonValue, right: JsonValue): boolean {
  if (left === right) return true;
  if (Array.isArray(left) || Array.isArray(right)) {
    return (
      Array.isArray(left) &&
      Array.isArray(right) &&
      left.length === right.length &&
      left.every((item, i) => sameValue(item, right[i]))
    );
  }
  if (isSchemaObject(left) && isSchemaObject(right)) {
    const leftKeys = Object.keys(left);
    return (
      leftKeys.length === Object.keys(right).length &&
      leftKeys.every((key) => Object.hasOwn(right, key) && sameValue(left[key], right[key]))
    );
  }
  return false;
}

function hasDuplicates(items: JsonValue[]): boolean {
  return items.some((item, i) => items.slice(i + 1).some((other) => sameValue(item, other)));
}

/** Multiple-of with a tolerance, so 19.99 counts as a multiple of 0.01 in floating point. */
function isMultipleOf(value: number, divisor: number): boolean {
  if (divisor <= 0) return true;
  const quotient = value / divisor;
  return Math.abs(quotient - Math.round(quotient)) < 1e-9 * Math.max(1, Math.abs(quotient));
}

/** Length in code points, which is how JSON Schema counts a string's characters. */
function codePointLength(text: string): number {
  let length = 0;
  for (const _ of text) length++;
  return length;
}

function isSchemaObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/**
 * Get the JSON Schema type of a value.
 */
function getValueType(value: NonNullable<JsonValue>): string {
  if (Array.isArray(value)) return 'array';
  if (typeof value === 'boolean') return 'boolean';
  if (typeof value === 'number') {
    return Number.isInteger(value) ? 'integer' : 'number';
  }
  if (typeof value === 'string') return 'string';
  if (typeof value === 'object') return 'object';
  return 'unknown';
}

/**
 * Check if actual type matches expected type.
 * Allows integer to match number.
 */
function typeMatches(actual: string, expected: string): boolean {
  if (actual === expected) return true;
  // Integer is also a valid number
  if (expected === 'number' && actual === 'integer') return true;
  return false;
}

/**
 * Format validation errors for display.
 */
export function formatValidationErrors(errors: ValidationError[]): string[] {
  return errors.map((e) => `${e.path}: ${e.message}`);
}

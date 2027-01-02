// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import type {
  DataExample,
  JsonObject,
  JsonSchema,
  JsonSchemaProperty,
  JsonValue,
} from '../types.js';
import { ignoresRefSiblings } from '../../json-schema/ref-siblings.js';
import { findRefType } from '../ref-types.js';
import { acceptsOtherFields } from './validation.js';

/**
 * Type of validation issue that can be auto-migrated.
 */
export type MigrationIssueType = 'TYPE_MISMATCH' | 'MISSING_REQUIRED' | 'UNKNOWN_FIELD';

/**
 * A migration suggestion for a single field in an example.
 */
export interface MigrationSuggestion {
  exampleId: string;
  exampleName: string;
  path: string;
  issue: MigrationIssueType;
  currentValue: JsonValue;
  expectedType: string;
  suggestedValue: JsonValue | null;
  autoMigratable: boolean;
}

/**
 * Result of detecting migrations between a schema and examples.
 */
export interface MigrationDetectionResult {
  compatible: boolean;
  migrations: MigrationSuggestion[];
}

/**
 * Detect migrations needed for examples to conform to a new schema.
 * This is a client-side version that complements the backend's validation.
 */
export function detectMigrations(
  schema: JsonSchema | null,
  examples: DataExample[],
): MigrationDetectionResult {
  if (!schema || examples.length === 0) {
    return { compatible: true, migrations: [] };
  }

  const migrations: MigrationSuggestion[] = [];

  for (const example of examples) {
    const exampleMigrations = detectExampleMigrations(
      example.id,
      example.name,
      example.data,
      schema,
      ignoresRefSiblings(schema),
    );
    migrations.push(...exampleMigrations);
  }

  return {
    compatible: migrations.length === 0,
    migrations,
  };
}

/**
 * Detect migrations needed for a single example.
 */
function detectExampleMigrations(
  exampleId: string,
  exampleName: string,
  data: JsonObject,
  schema: JsonSchema,
  /** Whether the contract's dialect ignores the rules beside a `$ref`. */
  onlyRefs: boolean,
  basePath = '$',
): MigrationSuggestion[] {
  const migrations: MigrationSuggestion[] = [];

  if (schema.type !== 'object' || !schema.properties) {
    return migrations;
  }

  // Check each property in the schema
  for (const [propName, written] of Object.entries(schema.properties)) {
    const propSchema = applied(written, onlyRefs);
    const path = `${basePath}.${propName}`;
    const value = data[propName];

    if (value === undefined) {
      // Missing field - check if required
      if (schema.required?.includes(propName)) {
        const refType = findRefType(propSchema.$ref);
        migrations.push({
          exampleId,
          exampleName,
          path,
          issue: 'MISSING_REQUIRED',
          currentValue: undefined as unknown as JsonValue,
          expectedType: refType?.label ?? (propSchema.type as string),
          suggestedValue: null,
          autoMigratable: false,
        });
      }
      continue;
    }

    // Check type mismatch — $ref-based properties use shape checking
    const refType = findRefType(propSchema.$ref);
    if (refType) {
      const reason = refType.shallowShapeCheck(value);
      if (reason !== null) {
        migrations.push({
          exampleId,
          exampleName,
          path,
          issue: 'TYPE_MISMATCH',
          currentValue: value,
          expectedType: refType.label,
          suggestedValue: null,
          autoMigratable: false,
        });
      }
    } else {
      const typeMigration = detectTypeMismatch(exampleId, exampleName, path, value, propSchema);
      if (typeMigration) {
        migrations.push(typeMigration);
      }
    }

    // Recursively check nested objects
    if (
      propSchema.type === 'object' &&
      propSchema.properties &&
      typeof value === 'object' &&
      !Array.isArray(value)
    ) {
      const nested = detectExampleMigrations(
        exampleId,
        exampleName,
        value as JsonObject,
        propSchema as JsonSchema,
        onlyRefs,
        path,
      );
      migrations.push(...nested);
    }

    // Check array items
    if (propSchema.type === 'array' && propSchema.items && Array.isArray(value)) {
      const itemSchema = applied(propSchema.items, onlyRefs);
      for (let i = 0; i < value.length; i++) {
        const item = value[i];
        const itemPath = `${path}[${i}]`;

        const itemRefType = findRefType(itemSchema.$ref);

        // For object items, recurse to check required fields and nested types
        if (
          !itemRefType &&
          itemSchema.type === 'object' &&
          itemSchema.properties &&
          typeof item === 'object' &&
          item !== null &&
          !Array.isArray(item)
        ) {
          const nested = detectExampleMigrations(
            exampleId,
            exampleName,
            item,
            itemSchema as JsonSchema,
            onlyRefs,
            itemPath,
          );
          migrations.push(...nested);
        } else if (itemRefType) {
          const reason = itemRefType.shallowShapeCheck(item);
          if (reason !== null) {
            migrations.push({
              exampleId,
              exampleName,
              path: itemPath,
              issue: 'TYPE_MISMATCH',
              currentValue: item,
              expectedType: itemRefType.label,
              suggestedValue: null,
              autoMigratable: false,
            });
          }
        } else {
          const itemMigration = detectTypeMismatch(
            exampleId,
            exampleName,
            itemPath,
            item,
            itemSchema,
          );
          if (itemMigration) {
            migrations.push(itemMigration);
          }
        }
      }
    }
  }

  // Check for unknown fields (keys in data that aren't in schema)
  for (const key of acceptsOtherFields(schema) ? [] : Object.keys(data)) {
    if (!schema.properties[key]) {
      const path = `${basePath}.${key}`;
      migrations.push({
        exampleId,
        exampleName,
        path,
        issue: 'UNKNOWN_FIELD',
        currentValue: data[key],
        expectedType: 'none',
        suggestedValue: null,
        autoMigratable: true,
      });
    }
  }

  return migrations;
}

/** [schema] as far as its rules apply: beside a `$ref`, Draft 7 and older ignore them ([onlyRefs]). */
function applied(schema: JsonSchemaProperty, onlyRefs: boolean): JsonSchemaProperty {
  return onlyRefs && schema.$ref ? { $ref: schema.$ref } : schema;
}

/**
 * Detect if a value needs type migration and suggest a fix if possible.
 */
function detectTypeMismatch(
  exampleId: string,
  exampleName: string,
  path: string,
  value: JsonValue,
  propSchema: JsonSchemaProperty,
): MigrationSuggestion | null {
  const expectedTypes = [propSchema.type ?? []].flat();
  const actualType = getValueType(value);

  // A field that names no type accepts any as far as this check goes.
  if (
    expectedTypes.length === 0 ||
    expectedTypes.some((expected) => typeMatches(actualType, expected))
  ) {
    return null;
  }

  const expectedType = expectedTypes.find((expected) => expected !== 'null') ?? expectedTypes[0];

  const { suggestedValue, autoMigratable } = tryConvertValue(value, expectedType);

  return {
    exampleId,
    exampleName,
    path,
    issue: 'TYPE_MISMATCH',
    currentValue: value,
    expectedType,
    suggestedValue,
    autoMigratable,
  };
}

/**
 * Get the JSON Schema type of a value.
 */
function getValueType(value: JsonValue): string {
  if (value === null) return 'null';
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
 */
function typeMatches(actual: string, expected: string): boolean {
  if (actual === expected) return true;
  if (expected === 'number' && actual === 'integer') return true;
  return false;
}

/**
 * Try to convert a value to the expected type.
 */
function tryConvertValue(
  value: JsonValue,
  expectedType: string,
): { suggestedValue: JsonValue | null; autoMigratable: boolean } {
  switch (expectedType) {
    case 'string':
      return tryConvertToString(value);
    case 'number':
    case 'integer':
      return tryConvertToNumber(value, expectedType);
    case 'boolean':
      return tryConvertToBoolean(value);
    default:
      return { suggestedValue: null, autoMigratable: false };
  }
}

function tryConvertToString(value: JsonValue): {
  suggestedValue: JsonValue | null;
  autoMigratable: boolean;
} {
  if (typeof value === 'string') {
    return { suggestedValue: value, autoMigratable: true };
  }
  if (typeof value === 'number' || typeof value === 'boolean') {
    return { suggestedValue: String(value), autoMigratable: true };
  }
  // Objects/arrays can't be auto-converted to string
  return { suggestedValue: null, autoMigratable: false };
}

function tryConvertToNumber(
  value: JsonValue,
  expectedType: string,
): { suggestedValue: JsonValue | null; autoMigratable: boolean } {
  if (typeof value === 'number') {
    return { suggestedValue: value, autoMigratable: true };
  }
  if (typeof value === 'string') {
    const parsed = expectedType === 'integer' ? parseInt(value, 10) : parseFloat(value);
    if (!isNaN(parsed)) {
      return { suggestedValue: parsed, autoMigratable: true };
    }
  }
  return { suggestedValue: null, autoMigratable: false };
}

function tryConvertToBoolean(value: JsonValue): {
  suggestedValue: JsonValue | null;
  autoMigratable: boolean;
} {
  if (typeof value === 'boolean') {
    return { suggestedValue: value, autoMigratable: true };
  }
  if (typeof value === 'string') {
    const lower = value.toLowerCase();
    if (lower === 'true' || lower === '1' || lower === 'yes') {
      return { suggestedValue: true, autoMigratable: true };
    }
    if (lower === 'false' || lower === '0' || lower === 'no') {
      return { suggestedValue: false, autoMigratable: true };
    }
  }
  if (typeof value === 'number') {
    return { suggestedValue: value !== 0, autoMigratable: true };
  }
  return { suggestedValue: null, autoMigratable: false };
}

/**
 * Apply a migration to an example's data, returning the updated data.
 * Only applies auto-migratable migrations.
 */
export function applyMigration(data: JsonObject, migration: MigrationSuggestion): JsonObject {
  // Handle UNKNOWN_FIELD by deleting the key
  if (migration.issue === 'UNKNOWN_FIELD' && migration.autoMigratable) {
    const segments = migration.path
      .replace(/^\$\./, '')
      .replace(/\[(\d+)\]/g, '.$1')
      .split('.');
    const newData = JSON.parse(JSON.stringify(data)) as JsonObject;
    let current: Record<string, unknown> = newData;
    for (let i = 0; i < segments.length - 1; i++) {
      current = current[segments[i]] as Record<string, unknown>;
      if (!current) return data;
    }
    delete current[segments[segments.length - 1]];
    return newData;
  }

  if (!migration.autoMigratable || migration.suggestedValue === null) {
    return data;
  }

  // Parse path and set value
  const path = migration.path;
  const segments = path
    .replace(/^\$\./, '')
    .replace(/\[(\d+)\]/g, '.$1')
    .split('.');

  // Deep clone the data
  const newData = JSON.parse(JSON.stringify(data));

  // Navigate to parent and set value
  let current: Record<string, unknown> = newData;
  for (let i = 0; i < segments.length - 1; i++) {
    const segment = segments[i];
    const nextSegment = segments[i + 1];

    if (!(segment in current)) {
      // Create parent objects as needed
      current[segment] = /^\d+$/.test(nextSegment) ? [] : {};
    }
    current = current[segment] as Record<string, unknown>;
  }

  const lastSegment = segments[segments.length - 1];
  current[lastSegment] = migration.suggestedValue;

  return newData;
}

/**
 * Apply all auto-migratable migrations to an example's data.
 */
export function applyAllMigrations(
  data: JsonObject,
  migrations: MigrationSuggestion[],
): JsonObject {
  let result = data;
  for (const migration of migrations) {
    if (migration.autoMigratable) {
      result = applyMigration(result, migration);
    }
  }
  return result;
}

/**
 * Remove keys from example data that are not defined in the schema.
 * Recurses into nested objects and array items with object schemas.
 * Returns a new object — does not mutate the input.
 */
export function stripOrphanedKeys(data: JsonObject, schema: JsonSchema): JsonObject {
  if (!schema.properties) return data;

  const result: JsonObject = {};
  for (const [key, value] of Object.entries(data)) {
    const propSchema = schema.properties[key];
    if (!propSchema) continue;

    if (
      propSchema.type === 'object' &&
      propSchema.properties &&
      typeof value === 'object' &&
      value !== null &&
      !Array.isArray(value)
    ) {
      result[key] = stripOrphanedKeys(value, propSchema as JsonSchema);
    } else if (
      propSchema.type === 'array' &&
      propSchema.items?.type === 'object' &&
      propSchema.items?.properties &&
      Array.isArray(value)
    ) {
      result[key] = value.map((item) =>
        typeof item === 'object' && item !== null && !Array.isArray(item)
          ? stripOrphanedKeys(item, propSchema.items as JsonSchema)
          : item,
      );
    } else {
      result[key] = value;
    }
  }
  return result;
}

/**
 * Remove a key from example data at the given path context: the values of a field removed from the
 * schema. pathSegments identifies the parent objects from root to the object holding the key; for
 * array parents the key is removed from every item. Returns a new object; does not mutate the input.
 */
export function removeExampleKey(
  data: JsonObject,
  pathSegments: string[],
  name: string,
): JsonObject {
  const newData = structuredClone(data);
  removeKeyRecursive(newData, pathSegments, 0, name);
  return newData;
}

function removeKeyRecursive(
  current: unknown,
  pathSegments: string[],
  depth: number,
  name: string,
): void {
  if (current === null || typeof current !== 'object') return;
  if (Array.isArray(current)) {
    for (const item of current) removeKeyRecursive(item, pathSegments, depth, name);
    return;
  }
  const obj = current as Record<string, unknown>;
  if (depth >= pathSegments.length) {
    delete obj[name];
    return;
  }
  const segment = pathSegments[depth];
  if (segment in obj) removeKeyRecursive(obj[segment], pathSegments, depth + 1, name);
}

/**
 * Rename a key in example data at the given path context.
 * pathSegments identifies the parent objects from root to the object containing the key.
 * For array parents, applies the rename to all items.
 * Returns a new object — does not mutate the input.
 */
export function renameExampleKey(
  data: JsonObject,
  pathSegments: string[],
  oldName: string,
  newName: string,
): JsonObject {
  const newData = JSON.parse(JSON.stringify(data)) as JsonObject;
  renameKeyRecursive(newData, pathSegments, 0, oldName, newName);
  return newData;
}

function renameKeyRecursive(
  current: unknown,
  pathSegments: string[],
  depth: number,
  oldName: string,
  newName: string,
): void {
  if (current === null || current === undefined || typeof current !== 'object') return;

  if (depth >= pathSegments.length) {
    // We're at the target — rename the key in object(s)
    if (Array.isArray(current)) {
      for (const item of current) {
        renameKeyRecursive(item, pathSegments, depth, oldName, newName);
      }
    } else {
      const obj = current as Record<string, unknown>;
      if (oldName in obj) {
        obj[newName] = obj[oldName];
        delete obj[oldName];
      }
    }
    return;
  }

  const segment = pathSegments[depth];
  if (Array.isArray(current)) {
    for (const item of current) {
      renameKeyRecursive(item, pathSegments, depth, oldName, newName);
    }
  } else {
    const obj = current as Record<string, unknown>;
    if (segment in obj) {
      renameKeyRecursive(obj[segment], pathSegments, depth + 1, oldName, newName);
    }
  }
}

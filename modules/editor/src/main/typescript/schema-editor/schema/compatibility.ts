// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Schema Compatibility Checker — determines whether a JSON Schema can be
 * edited in the visual editor without changing its meaning.
 *
 * The visual editor edits a tree of fields: one type each (string, number,
 * integer, boolean, object, array, or a registered rich-text `$ref`), with
 * nested object properties and homogeneous list items. Keywords it does not
 * edit itself — `title`, `pattern`, `enum`, a custom `x-` keyword — are kept on
 * their field and written back unchanged (see `schema-keywords.ts`), so they do
 * not stop visual editing.
 *
 * What does stop it is structure the field tree cannot show, or keywords whose
 * meaning depends on other parts of the schema: compositions with several
 * branches, conditionals, `patternProperties`, tuples, unresolved references,
 * and references inside a kept keyword. Renaming, adding or deleting a field
 * next to those could silently change what they mean, so such a schema is shown
 * read-only as JSON instead.
 */

import { ownPart } from './based-on.js';
import { findRefType } from '../ref-types.js';
import { isDataTypeReference } from '../data-types.js';

// =============================================================================
// Types
// =============================================================================

export interface CompatibilityIssue {
  /** JSON path to the issue, e.g. "$.properties.name" */
  path: string;
  /** The unsupported feature keyword, e.g. "oneOf", "type-union" */
  feature: string;
  /** Human-readable explanation */
  description: string;
}

export interface CompatibilityResult {
  compatible: boolean;
  issues: CompatibilityIssue[];
}

type SchemaNode = Record<string, unknown>;

// =============================================================================
// Keywords that require JSON-only mode
// =============================================================================

/**
 * Keywords the field tree cannot show, each with the reason. Every keyword not
 * listed here is either edited by the visual editor or kept unchanged.
 */
const STRUCTURAL_KEYWORDS: Record<string, string> = {
  allOf: '"allOf" composition that cannot be merged into one field',
  anyOf: '"anyOf" with more than one branch',
  oneOf: '"oneOf" with more than one branch',
  not: '"not" can name other fields, which renaming a field would break',
  if: 'Conditional schemas (if/then/else) can name other fields',
  then: 'Conditional schemas (if/then/else) can name other fields',
  else: 'Conditional schemas (if/then/else) can name other fields',
  dependentRequired: '"dependentRequired" names other fields',
  dependentSchemas: '"dependentSchemas" names other fields',
  dependencies: '"dependencies" names other fields',
  patternProperties: '"patternProperties" matches field names by pattern',
  propertyNames: '"propertyNames" constrains field names',
  prefixItems: 'Tuple validation ("prefixItems") gives each list position its own schema',
  $defs: 'Schema definitions ($defs) are only supported through import, which inlines them',
  definitions: 'Schema definitions are only supported through import, which inlines them',
  $dynamicRef: 'Dynamic references ($dynamicRef) are not supported',
  $recursiveRef: 'Recursive references ($recursiveRef) are not supported',
};

/** Supported single-value types */
const SUPPORTED_TYPES = new Set(['string', 'number', 'integer', 'boolean', 'object', 'array']);

// =============================================================================
// Public API
// =============================================================================

/**
 * Check whether a JSON Schema can be edited in the visual editor without
 * changing its meaning. Returns every reason it cannot.
 */
export function checkSchemaCompatibility(schema: unknown): CompatibilityResult {
  const issues: CompatibilityIssue[] = [];

  if (!isSchemaNode(schema)) {
    issues.push({
      path: '$',
      feature: 'invalid-schema',
      description: 'Schema must be a JSON object',
    });
    return { compatible: false, issues };
  }

  // A schema based on a data type: its own part is an object of its own fields, judged as one.
  const own = ownPart(schema as Parameters<typeof ownPart>[0]);
  if (own !== null) {
    if (own.additionalProperties === false) {
      issues.push({
        path: '$.additionalProperties',
        feature: 'closed-based-on',
        description: 'A schema based on a data type rejects the fields only the data type names',
      });
    }
    issues.push(...checkSchemaCompatibility(own).issues);
    return { compatible: issues.length === 0, issues };
  }

  if (schema.type !== 'object') {
    issues.push({
      path: '$.type',
      feature: 'non-object-root',
      description: `Root type must be "object", found "${String(schema.type)}"`,
    });
  }

  if ('$ref' in schema) {
    issues.push({
      path: '$.$ref',
      feature: '$ref',
      description: `Reference "${String(schema.$ref)}" cannot be shown as fields`,
    });
  }

  checkStructuralKeywords(schema, '$', issues);
  checkObjectMembers(schema, '$', issues);

  return { compatible: issues.length === 0, issues };
}

// =============================================================================
// Internal helpers
// =============================================================================

function checkStructuralKeywords(node: SchemaNode, path: string, issues: CompatibilityIssue[]) {
  for (const key of Object.keys(node)) {
    const reason = STRUCTURAL_KEYWORDS[key];
    if (reason !== undefined) {
      issues.push({ path: `${path}.${key}`, feature: key, description: reason });
    } else if (!SHOWN_AS_FIELDS.has(key) && !holdsData(key)) {
      checkKeptReferences(node[key], `${path}.${key}`, false, issues);
    }
  }
}

/** Keywords whose references are judged as those of a field, or replaced by its shape. */
const SHOWN_AS_FIELDS = new Set(['$ref', 'properties', 'items']);

const REFERENCE_KEYWORDS = new Set(['$ref', '$dynamicRef', '$recursiveRef']);

/** Keywords holding a map of schemas by a free name, so its keys are not keywords. */
const SCHEMA_MAPS = new Set([
  'properties',
  'patternProperties',
  'dependentSchemas',
  '$defs',
  'definitions',
]);

/** Keywords holding data, or a meaning Epistola does not know: a `$ref` in there is no reference. */
function holdsData(keyword: string): boolean {
  return ['default', 'const', 'enum', 'examples'].includes(keyword) || keyword.startsWith('x-');
}

/**
 * Check a keyword the visual editor keeps for references to other parts of the schema or to another
 * document. The editor inlines the references of the fields it shows and drops the definitions, so
 * a reference it only keeps would name something that is gone (#1657). Rich text and data types
 * stay: they name no part of the schema.
 */
function checkKeptReferences(
  value: unknown,
  path: string,
  isSchemaMap: boolean,
  issues: CompatibilityIssue[],
): void {
  if (Array.isArray(value)) {
    value.forEach((member, index) =>
      checkKeptReferences(member, `${path}[${index}]`, false, issues),
    );
    return;
  }
  if (!isSchemaNode(value)) return;

  for (const [key, member] of Object.entries(value)) {
    if (isSchemaMap) {
      checkKeptReferences(member, `${path}.${key}`, false, issues);
    } else if (REFERENCE_KEYWORDS.has(key) && typeof member === 'string') {
      if (findRefType(member) !== null || isDataTypeReference(member)) continue;
      issues.push({
        path: `${path}.${key}`,
        feature: key,
        description: `Reference "${member}" is in a part the visual editor keeps but cannot inline`,
      });
    } else if (!holdsData(key)) {
      checkKeptReferences(member, `${path}.${key}`, SCHEMA_MAPS.has(key), issues);
    }
  }
}

/** Check the properties of an object node, and that `required` names only those. */
function checkObjectMembers(node: SchemaNode, path: string, issues: CompatibilityIssue[]) {
  const properties = isSchemaNode(node.properties) ? node.properties : {};
  for (const [name, property] of Object.entries(properties)) {
    checkField(property, `${path}.properties.${name}`, issues);
  }

  if (Array.isArray(node.required)) {
    for (const name of node.required) {
      if (typeof name !== 'string' || !Object.hasOwn(properties, name)) {
        issues.push({
          path: `${path}.required`,
          feature: 'required-without-property',
          description: `"${String(name)}" is required but has no field of its own`,
        });
      }
    }
  }
}

/**
 * Check a property or list-item schema. A property's type may also allow null
 * (`[type, "null"]`) on a scalar; a list item's may not, since the visual
 * model does not carry it for items.
 */
function checkField(
  field: unknown,
  path: string,
  issues: CompatibilityIssue[],
  { item = false }: { item?: boolean } = {},
): void {
  if (!isSchemaNode(field)) {
    issues.push({
      path,
      feature: 'boolean-schema',
      description: 'A field must be described by a schema object, not by true or false',
    });
    return;
  }

  checkStructuralKeywords(field, path, issues);

  if (
    typeof field.$ref === 'string' &&
    (findRefType(field.$ref) !== null || isDataTypeReference(field.$ref))
  ) {
    // A registered rich-text type, or a data type (contract ADR 0009), keeps its
    // shape behind the reference; giving it a shape of its own as well
    // contradicts that.
    const competing = ['type', 'properties', 'items'].filter((k) => k in field);
    if (competing.length > 0) {
      issues.push({
        path: `${path}.$ref`,
        feature: '$ref-with-type',
        description: `Mixing "$ref" with ${competing.map((k) => `"${k}"`).join(' / ')} is not supported`,
      });
    }
    return;
  }

  if ('$ref' in field) {
    issues.push({
      path: `${path}.$ref`,
      feature: '$ref',
      description: `Reference "${String(field.$ref)}" cannot be shown as a field`,
    });
    return;
  }

  if (!('type' in field)) {
    issues.push({
      path: `${path}.type`,
      feature: 'missing-type',
      description: 'A field needs a type to be shown in the visual editor',
    });
    return;
  }

  if (Array.isArray(field.type) && (item || !isNullableScalarType(field.type))) {
    issues.push({
      path: `${path}.type`,
      feature: 'type-union',
      description: item
        ? 'A list item with several types is not supported'
        : 'A field with several types is not supported, except a single type that also allows null',
    });
    return;
  }

  const type = Array.isArray(field.type) ? field.type.find((t) => t !== 'null') : field.type;
  if (typeof type !== 'string' || !SUPPORTED_TYPES.has(type)) {
    issues.push({
      path: `${path}.type`,
      feature: `type-${String(type)}`,
      description: `Type "${String(type)}" is not supported`,
    });
    return;
  }

  if (type === 'object') {
    checkObjectMembers(field, path, issues);
  }

  if (type === 'array') {
    checkItems(field.items, `${path}.items`, issues);
  }
}

/** Scalar types a field may combine with `null`. */
const NULLABLE_TYPES = new Set(['string', 'number', 'integer', 'boolean']);

function isNullableScalarType(type: unknown[]): boolean {
  const others = type.filter((t) => t !== 'null');
  return (
    type.length === 2 &&
    others.length === 1 &&
    typeof others[0] === 'string' &&
    NULLABLE_TYPES.has(others[0])
  );
}

function checkItems(items: unknown, path: string, issues: CompatibilityIssue[]): void {
  if (items === undefined) return;

  if (Array.isArray(items)) {
    issues.push({
      path,
      feature: 'tuple-items',
      description: 'Tuple validation (array-form items) gives each list position its own schema',
    });
    return;
  }

  if (isSchemaNode(items) && items.type === 'array') {
    issues.push({
      path: `${path}.type`,
      feature: 'nested-array',
      description: 'Lists directly containing lists are not supported',
    });
    return;
  }

  checkField(items, path, issues, { item: true });
}

function isSchemaNode(value: unknown): value is SchemaNode {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

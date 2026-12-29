// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { schemaDialectOf } from '@epistola.app/epistola-catalog';
import { basedOnOf } from './based-on.js';
import type { JsonObject, JsonSchema } from '../types.js';
import { checkSchemaCompatibility, type CompatibilityIssue } from './compatibility.js';

type SchemaNode = Record<string, unknown>;

export interface SchemaNormalizationChange {
  path: string;
  feature: '$ref' | '$defs' | 'definitions' | 'allOf' | 'anyOf' | 'oneOf' | 'type-union';
  description: string;
}

export interface SchemaNormalizationResult {
  schema: JsonSchema | null;
  changes: SchemaNormalizationChange[];
  issues: CompatibilityIssue[];
}

interface NormalizationContext {
  root: SchemaNode;
  /** Whether the schema's dialect ignores the keywords beside a `$ref`, as Draft 7 and older do. */
  ignoresRefSiblings: boolean;
  changes: SchemaNormalizationChange[];
  issues: CompatibilityIssue[];
}

/**
 * Convert losslessly representable JSON Schema constructs into the subset used
 * by the visual editor. Constructs that would require guessing or weakening the
 * schema are reported instead of being silently discarded.
 */
export function normalizeSchemaForVisualEditor(schema: unknown): SchemaNormalizationResult {
  if (!isSchemaNode(schema)) {
    return {
      schema: null,
      changes: [],
      issues: [
        {
          path: '$',
          feature: 'invalid-schema',
          description: 'Schema must be a JSON object',
        },
      ],
    };
  }

  const context: NormalizationContext = {
    root: schema,
    ignoresRefSiblings: DIALECTS_IGNORING_REF_SIBLINGS.has(schemaDialectOf(schema.$schema)),
    changes: [],
    issues: [],
  };
  const normalized = normalizeNode(schema, '$', context, new Set());
  const compatibility = checkSchemaCompatibility(normalized);
  const issues = [...context.issues, ...compatibility.issues];

  return {
    schema: issues.length === 0 && isJsonSchema(normalized) ? normalized : null,
    changes: context.changes,
    issues,
  };
}

function normalizeNode(
  node: SchemaNode,
  path: string,
  context: NormalizationContext,
  resolvingRefs: ReadonlySet<string>,
): SchemaNode {
  let normalized = structuredClone(node);
  let activeRefs = resolvingRefs;

  if (typeof normalized.$ref === 'string' && normalized.$ref.startsWith('#/')) {
    const reference = normalized.$ref;
    if (resolvingRefs.has(reference)) {
      context.issues.push({
        path: `${path}.$ref`,
        feature: 'recursive-ref',
        description: `Recursive reference "${reference}" cannot be represented by the visual editor`,
      });
      return normalized;
    }

    const target = resolveLocalReference(context.root, reference);
    if (!target) {
      context.issues.push({
        path: `${path}.$ref`,
        feature: 'unresolved-ref',
        description: `Local reference "${reference}" does not resolve to a schema object`,
      });
      return normalized;
    }

    const nextRefs = new Set(resolvingRefs);
    nextRefs.add(reference);
    activeRefs = nextRefs;
    const resolvedTarget = normalizeNode(target, referenceToPath(reference), context, nextRefs);
    const { $ref: _reference, ...siblings } = normalized;
    if (context.ignoresRefSiblings) rejectIgnoredRules(siblings, reference, path, context);
    const normalizedSiblings = normalizeNode(siblings, path, context, nextRefs);
    normalized = mergeSchemas(resolvedTarget, normalizedSiblings, path, context);
    context.changes.push({
      path,
      feature: '$ref',
      description: `Inlined local reference "${reference}"`,
    });
  }

  if (Array.isArray(normalized.type) && normalized.type.length === 1) {
    normalized.type = normalized.type[0];
    context.changes.push({
      path: `${path}.type`,
      feature: 'type-union',
      description: 'Collapsed a single-value type union',
    });
  }

  if (Array.isArray(normalized.allOf)) {
    const { allOf, ...base } = normalized;
    normalized = normalizeNode(base, path, context, activeRefs);
    for (const [index, member] of allOf.entries()) {
      if (!isSchemaNode(member)) {
        context.issues.push({
          path: `${path}.allOf[${index}]`,
          feature: 'invalid-allOf-member',
          description: 'Composition member must be a schema object',
        });
        continue;
      }
      normalized = mergeSchemas(
        normalized,
        normalizeNode(member, `${path}.allOf[${index}]`, context, activeRefs),
        path,
        context,
      );
    }
    context.changes.push({
      path,
      feature: 'allOf',
      description: 'Flattened compatible allOf members',
    });
  }

  normalized = normalizeSingleMemberComposition(normalized, 'anyOf', path, context, activeRefs);
  normalized = normalizeSingleMemberComposition(normalized, 'oneOf', path, context, activeRefs);

  if (isSchemaNode(normalized.properties)) {
    normalized.properties = Object.fromEntries(
      Object.entries(normalized.properties).map(([name, property]) => [
        name,
        isSchemaNode(property)
          ? normalizeNode(property, `${path}.properties.${name}`, context, activeRefs)
          : property,
      ]),
    );
  }

  if (isSchemaNode(normalized.items)) {
    normalized.items = normalizeNode(normalized.items, `${path}.items`, context, activeRefs);
  }

  for (const definitionsKey of ['$defs', 'definitions'] as const) {
    if (definitionsKey in normalized) {
      delete normalized[definitionsKey];
      context.changes.push({
        path: `${path}.${definitionsKey}`,
        feature: definitionsKey,
        description: 'Removed definitions after inlining local references',
      });
    }
  }

  return normalized;
}

const DIALECTS_IGNORING_REF_SIBLINGS: ReadonlySet<ReturnType<typeof schemaDialectOf>> = new Set([
  'draft-04',
  'draft-06',
  'draft-07',
] as const);

/** Keywords that accept and reject the same data beside a `$ref` whether they are read or ignored. */
const ALIKE_BESIDE_REF = new Set([
  '$schema',
  '$id',
  'id',
  '$defs',
  'definitions',
  '$comment',
  'title',
  'description',
  'default',
  'examples',
  'deprecated',
  'readOnly',
  'writeOnly',
]);

/**
 * Reports the rules beside a `$ref` in a dialect that ignores them there: inlining the reference
 * would put them to work, so the saved schema would reject data it accepted (#1660).
 */
function rejectIgnoredRules(
  siblings: SchemaNode,
  reference: string,
  path: string,
  context: NormalizationContext,
): void {
  for (const keyword of Object.keys(siblings)) {
    if (ALIKE_BESIDE_REF.has(keyword) || keyword.startsWith('x-')) continue;
    context.issues.push({
      path: `${path}.${keyword}`,
      feature: 'ref-sibling',
      description: `"${keyword}" beside the reference "${reference}" is ignored in this schema's dialect, and would apply once inlined`,
    });
  }
}

function normalizeSingleMemberComposition(
  node: SchemaNode,
  keyword: 'anyOf' | 'oneOf',
  path: string,
  context: NormalizationContext,
  resolvingRefs: ReadonlySet<string>,
): SchemaNode {
  const members = node[keyword];
  if (!Array.isArray(members) || members.length !== 1 || !isSchemaNode(members[0])) return node;

  const { [keyword]: _members, ...base } = node;
  context.changes.push({
    path,
    feature: keyword,
    description: `Collapsed a single-member ${keyword} composition`,
  });
  return mergeSchemas(
    normalizeNode(base, path, context, resolvingRefs),
    normalizeNode(members[0], `${path}.${keyword}[0]`, context, resolvingRefs),
    path,
    context,
  );
}

function mergeSchemas(
  base: SchemaNode,
  extension: SchemaNode,
  path: string,
  context: NormalizationContext,
): SchemaNode {
  const merged = structuredClone(base);

  if (addsRestrictedProperties(base, extension) || addsRestrictedProperties(extension, base)) {
    context.issues.push({
      path,
      feature: 'composition-additional-properties',
      description:
        'A composition member restricts the fields it does not name, and another member adds fields',
    });
  }

  for (const [key, extensionValue] of Object.entries(extension)) {
    if (!(key in merged)) {
      merged[key] = structuredClone(extensionValue);
      continue;
    }

    const baseValue = merged[key];
    if (sameJson(baseValue, extensionValue)) continue;

    if (ANNOTATIONS_TAKEN_FROM_EXTENSION.has(key)) {
      merged[key] = extensionValue;
      continue;
    }

    if (key === 'required' && Array.isArray(baseValue) && Array.isArray(extensionValue)) {
      merged[key] = [...new Set([...baseValue, ...extensionValue])];
      continue;
    }

    if (key === 'properties' && isSchemaNode(baseValue) && isSchemaNode(extensionValue)) {
      const properties = structuredClone(baseValue);
      for (const [name, property] of Object.entries(extensionValue)) {
        const existingProperty = properties[name];
        properties[name] =
          isSchemaNode(existingProperty) && isSchemaNode(property)
            ? mergeSchemas(existingProperty, property, `${path}.properties.${name}`, context)
            : structuredClone(property);
      }
      merged[key] = properties;
      continue;
    }

    if (typeof baseValue === 'number' && typeof extensionValue === 'number') {
      if (LOWER_BOUNDS.has(key)) {
        merged[key] = Math.max(baseValue, extensionValue);
        continue;
      }
      if (UPPER_BOUNDS.has(key)) {
        merged[key] = Math.min(baseValue, extensionValue);
        continue;
      }
    }

    context.issues.push({
      path: `${path}.${key}`,
      feature: 'composition-conflict',
      description: `Composition assigns incompatible values to "${key}"`,
    });
  }

  return merged;
}

/** Annotations both members may carry; one of them is kept, as neither constrains data. */
const ANNOTATIONS_TAKEN_FROM_EXTENSION = new Set(['description', 'title', '$comment']);

/** Numeric bounds where both members holding means the stricter one holds. */
const LOWER_BOUNDS = new Set([
  'minimum',
  'exclusiveMinimum',
  'minItems',
  'minLength',
  'minProperties',
]);
const UPPER_BOUNDS = new Set([
  'maximum',
  'exclusiveMaximum',
  'maxItems',
  'maxLength',
  'maxProperties',
]);

/**
 * True when `restricting` limits the fields it does not name (through
 * `additionalProperties` or `unevaluatedProperties`) and `other` names a field
 * it does not. In a composition that restriction only sees its own member's
 * fields, so merging both into one object would allow what it forbade.
 */
function addsRestrictedProperties(restricting: SchemaNode, other: SchemaNode): boolean {
  const restricts = (['additionalProperties', 'unevaluatedProperties'] as const).some(
    (keyword) => keyword in restricting && restricting[keyword] !== true,
  );
  if (!restricts || !isSchemaNode(other.properties)) return false;
  const named = isSchemaNode(restricting.properties) ? restricting.properties : {};
  return Object.keys(other.properties).some((name) => !Object.hasOwn(named, name));
}

function resolveLocalReference(root: SchemaNode, reference: string): SchemaNode | null {
  let current: unknown = root;
  for (const encodedSegment of reference.slice(2).split('/')) {
    if (!isSchemaNode(current)) return null;
    const segment = encodedSegment.replace(/~1/g, '/').replace(/~0/g, '~');
    current = current[segment];
  }
  return isSchemaNode(current) ? current : null;
}

function referenceToPath(reference: string): string {
  return `$.${reference
    .slice(2)
    .split('/')
    .map((segment) => segment.replace(/~1/g, '/').replace(/~0/g, '~'))
    .join('.')}`;
}

function sameJson(left: unknown, right: unknown): boolean {
  return JSON.stringify(left) === JSON.stringify(right);
}

function isSchemaNode(value: unknown): value is SchemaNode {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** An object schema, or one based on a data type (a bare root reference among them), whose own part is one. */
function isJsonSchema(value: unknown): value is JsonSchema {
  return (
    isSchemaNode(value) && (value.type === 'object' || basedOnOf(value as JsonObject) !== null)
  );
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Values an example takes from a data type's example (contract ADR 0009 part 1a): in its data,
 * `{ "$epistolaExample": "epistola:dataType/address#utrecht" }` stands for that example's data.
 * The example form shows where such a value comes from, offers the data type's other examples, and
 * detaches it, copying its data in to be edited as the example's own (ADR 0061 section 5).
 */

import {
  dataTypeReference,
  EXAMPLE_KEYWORD,
  exampleReferenceOf,
} from '@epistola.app/epistola-catalog';
import { type DataTypeChoice, type DataTypeResolver, isDataTypeReference } from '../data-types.js';
import type { JsonObject, JsonSchema, JsonValue } from '../types.js';
import { basedOnOf } from '../schema/based-on.js';

/** One example a field can take, by the reference that names it. */
export interface ExampleChoice {
  reference: string;
  name: string;
}

/** The data type a field is, and the examples it can take. */
export interface ExampleSource {
  dataType: DataTypeChoice;
  examples: ExampleChoice[];
}

/** What the example form asks about values from data type examples. */
export interface ExampleReferences {
  /**
   * The data type the schema names at form path [path] (`to`, `lines.0`), or null. The empty path
   * is the whole example, of a schema based on a data type.
   */
  at(path: string): ExampleSource | null;
  /** The example [value] takes, or null when it takes none. */
  taken(value: JsonValue | undefined): ExampleChoice | null;
  /** The value that takes [reference]. */
  take(reference: string): JsonObject;
  /** [value] with what it takes copied in: its own data from now on. */
  detach(value: JsonValue): JsonValue;
}

type Node = { $ref?: unknown; properties?: Record<string, Node>; items?: Node };

/**
 * The example references of the form for [schema] as stored, reading data types in [dataTypes].
 * A path into a data type's own fields names no source: the references inside it are its catalog's,
 * not the schema's.
 */
export function exampleReferences(
  schema: JsonSchema | null,
  dataTypes: DataTypeResolver,
): ExampleReferences {
  const at = (path: string): ExampleSource | null => {
    const ref = path === '' ? basedOnOf(schema) : referenceAt(path);
    if (ref === null) return null;
    const dataType = dataTypes.describe(ref);
    if (!dataType) return null;
    return {
      dataType,
      examples: dataType.dataType.dataExamples.map((example) => ({
        reference: `${ref}#${example.key}`,
        name: example.name,
      })),
    };
  };

  function referenceAt(path: string): string | null {
    let node: Node | undefined = (schema as Node | null) ?? undefined;
    for (const segment of path.split('.')) {
      if (!node || isDataTypeReference(node.$ref)) return null;
      node = /^\d+$/.test(segment) ? node.items : node.properties?.[segment];
    }
    return node && isDataTypeReference(node.$ref) ? node.$ref : null;
  }

  return {
    at,
    taken(value) {
      const reference = exampleReferenceOf(value);
      if (!reference) return null;
      const choice = dataTypes.describe(dataTypeReference(reference.alias, reference.key));
      const example = choice?.dataType.dataExamples.find((e) => e.key === reference.exampleKey);
      return { reference: reference.raw, name: example?.name ?? reference.exampleKey };
    },
    take: (reference) => ({ [EXAMPLE_KEYWORD]: reference }),
    detach: (value) => dataTypes.resolveData(value),
  };
}

/**
 * [completed], data filled in from [original], with each value [original] took from a data type's
 * example put back as it was: filling one in would break the reference, which stands for all of it.
 */
export function keepExampleReferences(
  original: JsonValue | undefined,
  completed: JsonValue,
): JsonValue {
  if (exampleReferenceOf(original) !== null) return original as JsonValue;
  if (Array.isArray(original) && Array.isArray(completed)) {
    return completed.map((item, index) => keepExampleReferences(original[index], item));
  }
  if (isObject(original) && isObject(completed)) {
    return Object.fromEntries(
      Object.entries(completed).map(([key, value]) => [
        key,
        keepExampleReferences(original[key], value),
      ]),
    );
  }
  return completed;
}

function isObject(value: JsonValue | undefined): value is JsonObject {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/**
 * Whether the value at [path] (`$.to.city`, `$.lines[0].sku`) of [data] lies inside one [data] takes
 * from a data type's example: changing it there would replace the reference, so it is changed by
 * detaching the value first.
 */
export function insideTakenValue(data: JsonValue | undefined, path: string): boolean {
  const segments = path
    .replace(/^\$/, '')
    .split(/\.|\[(\d+)\]/)
    .filter((segment) => segment !== undefined && segment !== '');
  let node: JsonValue | undefined = data;
  for (const segment of [...segments, null]) {
    if (exampleReferenceOf(node) !== null) return true;
    if (segment === null || node === null || typeof node !== 'object') return false;
    node = Array.isArray(node) ? node[Number(segment)] : node[segment];
  }
  return false;
}

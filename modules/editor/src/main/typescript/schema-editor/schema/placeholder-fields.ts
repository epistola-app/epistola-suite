// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The fields a placeholder in rich text with placeholders may name (ADR 0059), as the contract module
 * reads them (`TextFields.simpleFields` and `reaches`): each property holding one scalar value, by its
 * path (names by dots, `[]` for a list's items), labelled by its `title`, else its name; and only those
 * the rich-text field can reach: outside any list, or in the list item the field is in.
 */

import type { JsonSchema, JsonSchemaProperty } from '../types.js';

/** A field a placeholder may name: its path into the data, and what a person sees. */
export interface PlaceholderField {
  path: string;
  label: string;
  /** Its value now, when the caller knows the data. */
  value?: string;
}

const SIMPLE_TYPES = new Set(['string', 'number', 'integer', 'boolean']);

type Node = Record<string, unknown>;

function resolved(node: Node, root: Node, seen: ReadonlySet<string>): Node {
  const ref = node.$ref;
  if (typeof ref !== 'string' || !ref.startsWith('#/') || seen.has(ref)) return node;
  const target = ref
    .slice(2)
    .split('/')
    .map((t) => t.replace(/~1/g, '/').replace(/~0/g, '~'))
    .reduce<unknown>((at, token) => (at as Node | undefined)?.[token], root);
  if (!target || typeof target !== 'object') return node;
  const { $ref: _ref, ...beside } = node;
  return { ...resolved(target as Node, root, new Set([...seen, ref])), ...beside };
}

function typesOf(node: Node): string[] {
  const type = node.type;
  if (typeof type === 'string') return [type];
  return Array.isArray(type) ? type.filter((t): t is string => typeof t === 'string') : [];
}

/** The simple fields of [schema], a schema's field view, in document order. */
export function simpleFieldsOf(
  schema: JsonSchema | JsonSchemaProperty | null | undefined,
): PlaceholderField[] {
  if (!schema || typeof schema !== 'object') return [];
  const root = schema as Node;
  const out: PlaceholderField[] = [];
  const walk = (raw: Node, path: string, seen: ReadonlySet<string>): void => {
    const node = resolved(raw, root, seen);
    const types = typesOf(node).filter((t) => t !== 'null');
    if (types.length === 1 && SIMPLE_TYPES.has(types[0]!) && path) {
      const title = typeof node.title === 'string' && node.title !== '' ? node.title : null;
      const name = path.slice(path.lastIndexOf('.') + 1).replace(/\[\]/g, '');
      out.push({ path, label: title ?? name });
      return;
    }
    const properties = node.properties;
    if (properties && typeof properties === 'object') {
      for (const [name, child] of Object.entries(properties as Record<string, unknown>)) {
        if (child && typeof child === 'object')
          walk(child as Node, path ? `${path}.${name}` : name, seen);
      }
    }
    const items = node.items;
    if (items && typeof items === 'object' && !Array.isArray(items) && path) {
      walk(items as Node, `${path}[]`, seen);
    }
  };
  walk(root, '', new Set());
  return out;
}

/** Whether rich text at [fieldPath] (`decisions[].note`) can use the value at [path]. */
export function reaches(fieldPath: string, path: string): boolean {
  let index = path.indexOf('[]');
  while (index >= 0) {
    if (!fieldPath.startsWith(path.slice(0, index + 2))) return false;
    index = path.indexOf('[]', index + 2);
  }
  return true;
}

/** An example form's path (`decisions.1.note`) as the contract names the field (`decisions[].note`). */
export function contractPathOf(formPath: string): string {
  return formPath
    .split('.')
    .reduce(
      (path, segment) =>
        /^\d+$/.test(segment) ? `${path}[]` : path ? `${path}.${segment}` : segment,
      '',
    );
}

/** The fields rich text at [formPath] of [schema] may name. */
export function placeholdersFor(
  schema: JsonSchema | null | undefined,
  formPath: string,
): PlaceholderField[] {
  const fieldPath = contractPathOf(formPath);
  return simpleFieldsOf(schema).filter((f) => reaches(fieldPath, f.path));
}

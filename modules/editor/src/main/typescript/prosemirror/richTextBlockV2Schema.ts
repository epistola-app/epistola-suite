// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * ProseMirror schema for rich text with placeholders
 * (https://epistola.app/schemas/richtext-block-v2.json, ADR 0059, docs/standard-texts.md).
 *
 * The v1 block schema plus one inline atom, `field`: a placeholder naming, by its `path`, a field of
 * the data (`case.applicant.name`), written with an optional `format`; or, without a path, a blank
 * with a `label` the person writing fills in. `label` and `value` are for display only. Generation
 * fills a placeholder in; the person editing sees a chip and can move or delete it, never type in it.
 */

import { Schema, type NodeSpec } from 'prosemirror-model';
import { richTextBlockSchema } from './richTextBlockSchema.js';

/** What a placeholder's path may be, as the wire schema says: names by dots, `[]` for a list's items. */
export const PLACEHOLDER_PATH_PATTERN = /^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*|\[\])*$/;

/** What a placeholder shows: its value when known, else its label, else its path. */
function shown(attrs: Record<string, unknown>): string {
  const value = attrs.value as string | null;
  const label = (attrs.label as string | null) ?? (attrs.path as string | null) ?? '…';
  return value ?? label;
}

const field: NodeSpec = {
  inline: true,
  group: 'inline',
  atom: true,
  selectable: true,
  draggable: true,
  attrs: {
    path: { default: null },
    format: { default: null },
    label: { default: null },
    value: { default: null },
  },
  toDOM(node) {
    const path = node.attrs.path as string | null;
    const label = (node.attrs.label as string | null) ?? path ?? '…';
    const value = node.attrs.value as string | null;
    return [
      'span',
      {
        class: path ? 'ep-field-chip' : 'ep-field-chip ep-field-blank',
        'data-field-path': path ?? '',
        title: value ? `${label}: ${value}` : label,
        contenteditable: 'false',
      },
      shown(node.attrs),
    ];
  },
  parseDOM: [
    {
      tag: 'span.ep-field-chip',
      getAttrs: (dom) => {
        const path = dom.getAttribute('data-field-path');
        return path ? { path } : { label: dom.textContent || '…' };
      },
    },
  ],
  leafText: (node) =>
    `[${(node.attrs.label as string | null) ?? (node.attrs.path as string | null) ?? '…'}]`,
};

export const richTextBlockV2Schema = new Schema({
  nodes: richTextBlockSchema.spec.nodes.addToEnd('field', field),
  marks: richTextBlockSchema.spec.marks,
});

/** [json] with each field's empty attributes left out, as the wire schema wants them. */
export function withoutEmptyFieldAttrs(json: unknown): unknown {
  if (Array.isArray(json)) return json.map(withoutEmptyFieldAttrs);
  if (!json || typeof json !== 'object') return json;
  const node = json as Record<string, unknown>;
  const out: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(node)) {
    if (key === 'attrs' && node.type === 'field' && value && typeof value === 'object') {
      out.attrs = Object.fromEntries(
        Object.entries(value).filter(([, v]) => v !== null && v !== undefined),
      );
    } else {
      out[key] = withoutEmptyFieldAttrs(value);
    }
  }
  return out;
}

/** The paths [json]'s placeholders name, each once, in order; blanks name none. */
export function placeholderPathsIn(json: unknown): string[] {
  const paths = new Set<string>();
  const walk = (node: unknown): void => {
    if (Array.isArray(node)) return node.forEach(walk);
    if (!node || typeof node !== 'object') return;
    const n = node as Record<string, unknown>;
    if (n.type === 'field') {
      const path = (n.attrs as Record<string, unknown> | undefined)?.path;
      if (typeof path === 'string') paths.add(path);
    }
    walk(n.content);
  };
  walk(json);
  return [...paths];
}

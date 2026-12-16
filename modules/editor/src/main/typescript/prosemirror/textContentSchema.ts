// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * ProseMirror schema for a standard text's own content
 * (https://epistola.app/schemas/text-content-v1.json, ADR 0059, docs/standard-texts.md).
 *
 * The v1 block schema plus one inline atom, `field`: a placeholder with an `id` unique in the
 * content. An `expression` is JSONata over the matched data-type object, with an explicit label,
 * optionality and formatting. Without an expression it is a labelled blank. The author sees a
 * chip and can move or delete it, never type in it.
 */

import { Schema, type NodeSpec, type Node as ProsemirrorNode } from 'prosemirror-model';
import { richTextBlockSchema } from './richTextBlockSchema.js';

/** What a placeholder's id may be: `TextFields.ID_PATTERN`. */
export const PLACEHOLDER_ID_PATTERN = /^[a-z0-9]+(-[a-z0-9]+)*$/;
export const PLACEHOLDER_ID_MAX_LENGTH = 50;

/** What a placeholder is. */
export type PlaceholderKind = 'expression' | 'blank';
export interface PlaceholderFormat {
  type: 'date' | 'date-time' | 'number' | 'boolean' | 'uppercase' | 'lowercase' | 'capitalized';
  pattern?: string;
}

export function kindOf(attrs: Record<string, unknown>): PlaceholderKind {
  if (typeof attrs.expression === 'string' && attrs.expression) return 'expression';
  return 'blank';
}

/** What a placeholder shows: its label, else its id. */
export function placeholderText(attrs: Record<string, unknown>): string {
  return (attrs.label as string | null) ?? (attrs.id as string | null) ?? '…';
}

const field: NodeSpec = {
  inline: true,
  group: 'inline',
  atom: true,
  selectable: true,
  draggable: true,
  attrs: {
    id: { default: null },
    format: { default: null },
    expression: { default: null },
    optional: { default: null },
    label: { default: null },
  },
  toDOM(node) {
    const kind = kindOf(node.attrs);
    const classes = ['ep-field-chip'];
    if (kind === 'blank') classes.push('ep-field-blank');
    if (kind === 'expression') classes.push('ep-field-expression');
    return [
      'span',
      {
        class: classes.join(' '),
        'data-field-id': (node.attrs.id as string | null) ?? '',
        'data-field-kind': kind,
        title:
          kind === 'expression' ? String(node.attrs.expression) : String(node.attrs.label ?? ''),
        contenteditable: 'false',
      },
      placeholderText(node.attrs),
    ];
  },
  parseDOM: [
    {
      tag: 'span.ep-field-chip',
      getAttrs: (dom) => ({
        id: dom.getAttribute('data-field-id') || null,
        label: dom.textContent,
      }),
    },
  ],
  leafText: (node) => `[${placeholderText(node.attrs)}]`,
};

export const textContentSchema = new Schema({
  nodes: richTextBlockSchema.spec.nodes.addToEnd('field', field),
  marks: richTextBlockSchema.spec.marks,
});

/** The ids the placeholders of [doc] have. */
export function idsIn(doc: ProsemirrorNode): Set<string> {
  const ids = new Set<string>();
  doc.descendants((node) => {
    if (node.type.name === 'field' && typeof node.attrs.id === 'string') ids.add(node.attrs.id);
  });
  return ids;
}

/**
 * A new placeholder id from [name] (a path or a label) that [taken] does not have: lowercase letters
 * and digits in words joined by hyphens (`applicant.name` is `applicant-name`), numbered when taken.
 */
export function placeholderId(name: string, taken: ReadonlySet<string>): string {
  const words = name
    .normalize('NFKD')
    .replace(/[̀-ͯ]/g, '')
    .replace(/([a-z0-9])([A-Z])/g, '$1-$2')
    .toLowerCase()
    .split(/[^a-z0-9]+/)
    .filter(Boolean);
  const base = (words.join('-') || 'placeholder')
    .slice(0, PLACEHOLDER_ID_MAX_LENGTH - 3)
    .replace(/-+$/, '');
  if (!taken.has(base)) return base;
  for (let n = 2; ; n++) {
    const id = `${base}-${n}`;
    if (!taken.has(id)) return id;
  }
}

/** Read compatibility for local, unreleased author content. New writes contain expressions only. */
export function upgradeLegacyContent(
  content: unknown,
  fields: ReadonlyArray<{
    path: string;
    label: string;
    type?: string | null;
    format?: string | null;
    required?: boolean;
  }>,
): unknown {
  if (Array.isArray(content)) return content.map((node) => upgradeLegacyContent(node, fields));
  if (!content || typeof content !== 'object') return content;
  const node = content as Record<string, any>;
  if (node.type === 'field' && typeof node.attrs?.path === 'string') {
    const { path, format, ...attrs } = node.attrs;
    const field = fields.find((candidate) => candidate.path === path);
    const type = ['uppercase', 'lowercase', 'capitalized'].includes(format)
      ? format
      : field?.format === 'date' || field?.format === 'date-time'
        ? field.format
        : field?.type === 'number' || field?.type === 'integer'
          ? 'number'
          : field?.type === 'boolean'
            ? 'boolean'
            : null;
    return {
      ...node,
      attrs: {
        ...attrs,
        label: field?.label ?? attrs.label ?? path,
        expression: path,
        optional: field?.required !== true,
        ...(type
          ? {
              format: {
                type,
                ...(format && !['uppercase', 'lowercase', 'capitalized'].includes(format)
                  ? { pattern: format }
                  : {}),
              },
            }
          : {}),
      },
    };
  }
  return node.content === undefined
    ? node
    : { ...node, content: upgradeLegacyContent(node.content, fields) };
}

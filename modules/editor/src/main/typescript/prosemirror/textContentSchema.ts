// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * ProseMirror schema for a standard text's own content
 * (https://epistola.app/schemas/text-content-v1.json, ADR 0059, docs/standard-texts.md).
 *
 * The v1 block schema plus one inline atom, `field`: where the wording puts one of the text's
 * placeholders, by its `id`. On the wire a field holds its id only; the text defines each
 * placeholder once (ADR 0059). In the editor the node also carries that definition — its label,
 * and for a value its `role`, JSONata `expression`, optionality and format — so the chip can show
 * it; the text editor strips it again when it saves. The author sees a chip and can move or
 * delete it, never type in it.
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

/** The parts of a placeholder's definition a chip writes on the page, beside its id. */
function definitionInDom(attrs: Record<string, unknown>): Record<string, string> {
  const out: Record<string, string> = {};
  if (typeof attrs.label === 'string') out['data-field-label'] = attrs.label;
  if (typeof attrs.expression === 'string' && attrs.expression)
    out['data-field-expression'] = attrs.expression;
  if (typeof attrs.role === 'string' && attrs.role) out['data-field-role'] = attrs.role;
  if (attrs.optional === true) out['data-field-optional'] = 'true';
  if (attrs.format && typeof attrs.format === 'object')
    out['data-field-format'] = JSON.stringify(attrs.format);
  return out;
}

/** A format a chip wrote on the page, or null for none or one that is not a format. */
function formatFrom(written: string | null): PlaceholderFormat | null {
  if (!written) return null;
  try {
    const format = JSON.parse(written) as unknown;
    return format &&
      typeof format === 'object' &&
      typeof (format as PlaceholderFormat).type === 'string'
      ? (format as PlaceholderFormat)
      : null;
  } catch {
    return null;
  }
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
    role: { default: null },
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
        // A copy carries the whole definition: the clipboard takes only the page.
        ...definitionInDom(node.attrs),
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
        label: dom.getAttribute('data-field-label') ?? dom.textContent,
        expression: dom.getAttribute('data-field-expression') || null,
        role: dom.getAttribute('data-field-role') || null,
        optional: dom.getAttribute('data-field-optional') === 'true' ? true : null,
        format: formatFrom(dom.getAttribute('data-field-format')),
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

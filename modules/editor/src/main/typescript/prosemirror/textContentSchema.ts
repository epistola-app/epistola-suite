// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * ProseMirror schema for a standard text's own content
 * (https://epistola.app/schemas/text-content-v1.json, ADR 0059, docs/standard-texts.md).
 *
 * The v1 block schema plus one inline atom, `field`: a placeholder with an `id` unique in the
 * content. With a `path` it is a value of the text's data type, written with an optional `format`;
 * with an `expression` it is what that gives, named by its `label` and `optional` when it may give
 * nothing; with neither it is a blank, which the person writing the letter fills in. The author sees a
 * chip and can move or delete it, never type in it.
 */

import { Plugin } from 'prosemirror-state';
import { Decoration, DecorationSet } from 'prosemirror-view';
import { Schema, type NodeSpec, type Node as ProsemirrorNode } from 'prosemirror-model';
import { richTextBlockSchema } from './richTextBlockSchema.js';

/** What a placeholder's id may be: `TextFields.ID_PATTERN`. */
export const PLACEHOLDER_ID_PATTERN = /^[a-z0-9]+(-[a-z0-9]+)*$/;
export const PLACEHOLDER_ID_MAX_LENGTH = 50;

/** What a placeholder is. */
export type PlaceholderKind = 'value' | 'expression' | 'blank';

export function kindOf(attrs: Record<string, unknown>): PlaceholderKind {
  if (typeof attrs.path === 'string' && attrs.path) return 'value';
  if (typeof attrs.expression === 'string' && attrs.expression) return 'expression';
  return 'blank';
}

/** What a placeholder shows: its label, else its path, else its id. */
export function placeholderText(attrs: Record<string, unknown>): string {
  return (
    (attrs.label as string | null) ??
    (attrs.path as string | null) ??
    (attrs.id as string | null) ??
    '…'
  );
}

const field: NodeSpec = {
  inline: true,
  group: 'inline',
  atom: true,
  selectable: true,
  draggable: true,
  attrs: {
    id: { default: null },
    path: { default: null },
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
    const format = node.attrs.format as string | null;
    return [
      'span',
      {
        class: classes.join(' '),
        'data-field-id': (node.attrs.id as string | null) ?? '',
        'data-field-kind': kind,
        title:
          kind === 'expression'
            ? String(node.attrs.expression)
            : [node.attrs.path, format].filter(Boolean).join(' · '),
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

/**
 * Marks each value whose path is not in [known] (the simple fields of the text's data type), with
 * the class `ep-field-unknown`: a value left from another data type, which saving refuses. [known]
 * null checks nothing.
 */
export function unknownValuesPlugin(known: () => ReadonlySet<string> | null): Plugin {
  return new Plugin({
    props: {
      decorations(state) {
        const paths = known();
        if (!paths) return null;
        const marks: Decoration[] = [];
        state.doc.descendants((node, pos) => {
          if (node.type.name !== 'field' || kindOf(node.attrs) !== 'value') return;
          if (paths.has(node.attrs.path as string)) return;
          marks.push(Decoration.node(pos, pos + node.nodeSize, { class: 'ep-field-unknown' }));
        });
        return DecorationSet.create(state.doc, marks);
      },
    },
  });
}

/** The values in [content] (a text-content-v1 document) whose path is not in [known], each once by path. */
export function unknownValuesIn(
  content: unknown,
  known: ReadonlySet<string>,
): Array<{ path: string; label: string }> {
  const found = new Map<string, string>();
  const walk = (node: unknown): void => {
    if (Array.isArray(node)) {
      node.forEach(walk);
      return;
    }
    if (!node || typeof node !== 'object') return;
    const n = node as { type?: unknown; attrs?: Record<string, unknown>; content?: unknown };
    if (n.type === 'field' && n.attrs && kindOf(n.attrs) === 'value') {
      const path = n.attrs.path as string;
      if (!known.has(path) && !found.has(path)) found.set(path, placeholderText(n.attrs));
    }
    walk(n.content);
  };
  walk(content);
  return [...found].map(([path, label]) => ({ path, label }));
}

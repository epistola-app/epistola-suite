// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * ProseMirror schema for a letter's rich text that may name standard texts
 * (https://epistola.app/schemas/richtext-block-v2.json, ADR 0059, docs/standard-texts.md).
 *
 * The v1 block schema plus two nodes:
 *
 * - `standardText`, a block that names a text by `text` (with `catalog` and `about` where needed).
 *   In the data it has no content while the text is used as it is; in the editor it always shows
 *   the text filled in, and `edited` says whether the person made it their own. Only an edited one
 *   keeps its content in the data ([toData]).
 * - `field`, an inline atom inside a standard text: a mark for one of its placeholders by `id`,
 *   showing its `value`, or its `label` as a placeholder when it has none. Only the id counts on the
 *   way back; Epistola fills the value again when the letter is sent in.
 */

import { Schema, type NodeSpec } from 'prosemirror-model';
import { richTextBlockSchema } from './richTextBlockSchema.js';

type Json = Record<string, unknown>;

/** What a mark shows: its value, or its label in brackets when it has none. */
export function markText(attrs: Record<string, unknown>): string {
  const value = attrs.value as string | null;
  if (value !== null && value !== undefined) return value;
  return `[${(attrs.label as string | null) ?? (attrs.id as string | null) ?? '…'}]`;
}

const field: NodeSpec = {
  inline: true,
  group: 'inline',
  atom: true,
  selectable: true,
  draggable: true,
  attrs: {
    id: { default: null },
    label: { default: null },
    value: { default: null },
  },
  toDOM(node) {
    const missing = node.attrs.value === null || node.attrs.value === undefined;
    return [
      'span',
      {
        class: missing ? 'ep-field-chip ep-field-blank' : 'ep-field-chip',
        'data-field-id': (node.attrs.id as string | null) ?? '',
        title: (node.attrs.label as string | null) ?? '',
        contenteditable: 'false',
      },
      markText(node.attrs),
    ];
  },
  parseDOM: [
    {
      tag: 'span.ep-field-chip',
      getAttrs: (dom) => ({ id: dom.getAttribute('data-field-id') || null }),
    },
  ],
  leafText: (node) => markText(node.attrs),
};

const standardText: NodeSpec = {
  group: 'standardText',
  content: 'block+',
  defining: true,
  isolating: true,
  attrs: {
    text: { default: null },
    catalog: { default: null },
    about: { default: null },
    /** Whether the person made the text their own: only then is its content kept in the data. */
    edited: { default: false },
    /** What the text is called, for the screen. */
    name: { default: null },
  },
  toDOM(node) {
    return [
      'div',
      {
        class: node.attrs.edited ? 'ep-standard-text ep-standard-text-edited' : 'ep-standard-text',
        'data-standard-text': (node.attrs.text as string | null) ?? '',
      },
      0,
    ];
  },
  parseDOM: [
    {
      tag: 'div.ep-standard-text',
      getAttrs: (dom) => ({ text: dom.getAttribute('data-standard-text') || null }),
    },
  ],
};

const nodes = richTextBlockSchema.spec.nodes
  .update('doc', { content: '(block | standardText)+' })
  .addToEnd('field', field)
  .addToEnd('standardText', standardText);

export const richTextBlockV2Schema = new Schema({ nodes, marks: richTextBlockSchema.spec.marks });

/** One text a field offers, as the form's route and the API answer (the parts the editor uses). */
export interface OfferedText {
  key: string;
  catalog?: string | null;
  about?: string | null;
  name: string;
  description?: string | null;
  /** Its wording, filled in: the blocks of a document, each placeholder a `field` mark. */
  content: unknown[];
  /** What the data leaves unfilled. */
  missing?: Array<{ id: string; label: string; reason: string }>;
  /** The `standardText` block that names it. */
  block: Json;
}

/** Whether [block], a `standardText` node, names [text]. */
function names(block: Json, text: OfferedText): boolean {
  const attrs = (block.attrs ?? {}) as Json;
  const blockAttrs = (text.block.attrs ?? {}) as Json;
  return (
    attrs.text === blockAttrs.text &&
    (attrs.catalog ?? null) === (blockAttrs.catalog ?? null) &&
    ((attrs.about ?? null) === (text.about ?? blockAttrs.about ?? null) || attrs.about == null)
  );
}

/** The values of [text]'s marks, by id. */
function valuesOf(text: OfferedText | undefined): Map<string, Json> {
  const out = new Map<string, Json>();
  const walk = (node: unknown): void => {
    if (Array.isArray(node)) return node.forEach(walk);
    if (!node || typeof node !== 'object') return;
    const n = node as Json;
    if (n.type === 'field') {
      const attrs = (n.attrs ?? {}) as Json;
      if (typeof attrs.id === 'string') out.set(attrs.id, attrs);
    }
    walk(n.content);
  };
  walk(text?.content);
  return out;
}

/** [tree] with each mark showing what [values] has for its id now. */
function refreshed(tree: unknown, values: Map<string, Json>): unknown {
  if (Array.isArray(tree)) return tree.map((n) => refreshed(n, values));
  if (!tree || typeof tree !== 'object') return tree;
  const n = tree as Json;
  if (n.type === 'field') {
    const attrs = (n.attrs ?? {}) as Json;
    const now = typeof attrs.id === 'string' ? values.get(attrs.id) : undefined;
    if (!now) return n;
    const next: Json = { id: attrs.id, label: now.label ?? attrs.label ?? null };
    next.value = now.value ?? null;
    return { ...n, attrs: next };
  }
  return n.content === undefined ? n : { ...n, content: refreshed(n.content, values) };
}

/**
 * [value], a field's value from the data, as the editor holds it: each `standardText` block filled
 * in from [texts] — the text as it is when it has no content, a person's version with its marks
 * showing their values now. A block whose text is not (yet) known shows its key.
 */
export function fromData(value: unknown, texts: ReadonlyArray<OfferedText>): unknown {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return value;
  const doc = value as Json;
  if (!Array.isArray(doc.content)) return value;
  return {
    ...doc,
    content: doc.content.map((block) => {
      const b = block as Json;
      if (b?.type !== 'standardText') return block;
      const attrs = (b.attrs ?? {}) as Json;
      const text = texts.find((t) => names(b, t));
      const edited = Array.isArray(b.content);
      const content = edited
        ? refreshed(b.content, valuesOf(text))
        : (text?.content ?? [
            { type: 'paragraph', content: [{ type: 'text', text: String(attrs.text ?? '…') }] },
          ]);
      return {
        type: 'standardText',
        attrs: { ...attrs, edited, name: text?.name ?? attrs.text ?? null },
        content,
      };
    }),
  };
}

/**
 * [json], the editor's document, as a field's value: a `standardText` block names its text, with
 * its content only when the person made it their own; a mark keeps its id and label, not the value
 * it shows. Attributes that are empty are left out, as the wire schema wants them.
 */
export function toData(json: unknown): unknown {
  if (Array.isArray(json)) return json.map(toData);
  if (!json || typeof json !== 'object') return json;
  const node = json as Json;
  if (node.type === 'standardText') {
    const attrs = (node.attrs ?? {}) as Json;
    const out: Json = {
      type: 'standardText',
      attrs: Object.fromEntries(
        ['text', 'catalog', 'about']
          .filter((k) => attrs[k] !== null && attrs[k] !== undefined)
          .map((k) => [k, attrs[k]]),
      ),
    };
    if (attrs.edited) out.content = toData(node.content);
    return out;
  }
  if (node.type === 'field') {
    // Its value is for the screen: Epistola fills it again from the data.
    const attrs = (node.attrs ?? {}) as Json;
    return {
      ...node,
      attrs: Object.fromEntries(
        ['id', 'label']
          .filter((k) => attrs[k] !== null && attrs[k] !== undefined)
          .map((k) => [k, attrs[k]]),
      ),
    };
  }
  const out: Json = {};
  for (const [key, child] of Object.entries(node)) out[key] = toData(child);
  return out;
}

/** The `standardText` node for [text], filled in, as it is: what choosing a text inserts. */
export function standardTextNode(text: OfferedText): Json {
  return {
    type: 'standardText',
    attrs: { ...((text.block.attrs ?? {}) as Json), edited: false, name: text.name },
    content: text.content,
  };
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * ProseMirror schema for a letter's rich text that may hold standard texts
 * (https://epistola.app/schemas/richtext-block-v2.json, ADR 0059, docs/standard-texts.md).
 *
 * The v1 block schema plus two inline atoms, and a document attribute:
 *
 * - `value`: one placeholder of a standard text, by the text's key (`text`, with `catalog` when it
 *   is another catalog's) and the placeholder's `id`. Epistola fills it in when the letter is sent
 *   in; the editor shows what the data gives now (`shown`, for the screen only), or the `label` in
 *   brackets when the data gives nothing. A person who wants other words replaces the chip.
 * - `blank`: a place the person still has to write, shown by its `label`. A letter holding one is
 *   refused.
 * - `doc.attrs.texts`: the texts the value was made from, for counting only.
 *
 * Choosing a text puts its wording in as ordinary rich text: the person edits it like their own.
 */

import { Schema, type NodeSpec } from 'prosemirror-model';
import { richTextBlockSchema } from './richTextBlockSchema.js';

type Json = Record<string, unknown>;

/** What a value chip shows: what the data gives, or its label in brackets when it gives nothing. */
export function valueText(attrs: Record<string, unknown>): string {
  const shown = attrs.shown as string | null | undefined;
  if (typeof shown === 'string' && shown !== '') return shown;
  return `[${(attrs.label as string | null) ?? (attrs.id as string | null) ?? '…'}]`;
}

const value: NodeSpec = {
  inline: true,
  group: 'inline',
  atom: true,
  selectable: true,
  draggable: true,
  attrs: {
    text: { default: null },
    catalog: { default: null },
    id: { default: null },
    label: { default: null },
    /** What the data gives now, for the screen: null when it gives nothing, '' when it is empty. */
    shown: { default: null },
  },
  toDOM(node) {
    const shown = node.attrs.shown as string | null;
    const state = shown === null ? 'missing' : shown === '' ? 'empty' : 'found';
    return [
      'span',
      {
        class:
          state === 'found'
            ? 'ep-field-chip ep-value'
            : `ep-field-chip ep-value ep-value-${state} ep-field-blank`,
        'data-value-id': (node.attrs.id as string | null) ?? '',
        'data-value-text': (node.attrs.text as string | null) ?? '',
        // A copy keeps the text's catalog and what it shows: the clipboard carries only the page.
        ...(node.attrs.catalog ? { 'data-value-catalog': node.attrs.catalog as string } : {}),
        ...(shown ? { 'data-value-shown': shown } : {}),
        'data-value-state': state,
        title: (node.attrs.label as string | null) ?? '',
        contenteditable: 'false',
      },
      valueText(node.attrs),
    ];
  },
  parseDOM: [
    {
      tag: 'span.ep-value',
      getAttrs: (dom) => ({
        id: dom.getAttribute('data-value-id') || null,
        text: dom.getAttribute('data-value-text') || null,
        catalog: dom.getAttribute('data-value-catalog') || null,
        label: dom.getAttribute('title') || null,
        shown:
          dom.getAttribute('data-value-state') === 'missing'
            ? null
            : (dom.getAttribute('data-value-shown') ?? ''),
      }),
    },
  ],
  leafText: (node) => valueText(node.attrs),
};

const blank: NodeSpec = {
  inline: true,
  group: 'inline',
  atom: true,
  selectable: true,
  draggable: true,
  attrs: { label: { default: null } },
  toDOM(node) {
    return [
      'span',
      {
        class: 'ep-field-chip ep-blank ep-field-blank',
        'data-blank': '',
        title: (node.attrs.label as string | null) ?? '',
        contenteditable: 'false',
      },
      `[${(node.attrs.label as string | null) ?? '…'}]`,
    ];
  },
  parseDOM: [
    { tag: 'span.ep-blank', getAttrs: (dom) => ({ label: dom.getAttribute('title') || null }) },
  ],
  leafText: (node) => `[${(node.attrs.label as string | null) ?? '…'}]`,
};

const nodes = richTextBlockSchema.spec.nodes
  .update('doc', {
    ...richTextBlockSchema.spec.nodes.get('doc'),
    attrs: { texts: { default: null } },
  })
  .addToEnd('value', value)
  .addToEnd('blank', blank);

export const richTextBlockV2Schema = new Schema({ nodes, marks: richTextBlockSchema.spec.marks });

/** One placeholder of an offered text, and what the data gives it. */
export interface OfferedPlaceholder {
  id: string;
  label: string;
  /** found, missing, unmapped (no role binding, or the data type has no such field) or blank. */
  status: 'found' | 'missing' | 'unmapped' | 'blank';
  value?: string | null;
}

/** One text a field offers, as the form's route and the API answer (the parts the editor uses). */
export interface OfferedText {
  key: string;
  /** The alias of its catalog; absent for the template's own. */
  catalog?: string | null;
  name: string;
  description?: string | null;
  tags?: string[];
  /** Its wording, as blocks of a document holding `value` and `blank` nodes. */
  content: unknown[];
  placeholders: OfferedPlaceholder[];
  summary?: { found: number; missing: number; blanks: number };
}

/** A text a value was made from, as `doc.attrs.texts` names it. */
export interface UsedText {
  text: string;
  catalog?: string;
}

/** How many places of [text] the person still has to see to: values the data lacks, and blanks. */
export function toFillIn(text: OfferedText): number {
  return (text.summary?.missing ?? 0) + (text.summary?.blanks ?? 0);
}

/** What the data gives each value of [texts] now, by text, catalog and id. */
function shownValues(texts: ReadonlyArray<OfferedText>): Map<string, string | null> {
  const out = new Map<string, string | null>();
  for (const text of texts) {
    for (const p of text.placeholders ?? []) {
      out.set(
        `${text.catalog ?? ''}/${text.key}/${p.id}`,
        p.status === 'found' ? (p.value ?? '') : null,
      );
    }
  }
  return out;
}

/** [tree] with each value node showing what [shown] has for it. */
function withShown(tree: unknown, shown: Map<string, string | null>): unknown {
  if (Array.isArray(tree)) return tree.map((n) => withShown(n, shown));
  if (!tree || typeof tree !== 'object') return tree;
  const n = tree as Json;
  if (n.type === 'value') {
    const attrs = (n.attrs ?? {}) as Json;
    const key = `${attrs.catalog ?? ''}/${attrs.text ?? ''}/${attrs.id ?? ''}`;
    return { ...n, attrs: { ...attrs, shown: shown.get(key) ?? null } };
  }
  return n.content === undefined ? n : { ...n, content: withShown(n.content, shown) };
}

/**
 * [value], a field's value from the data, as the editor holds it: each value node showing what the
 * data gives it now, from [texts]. A value of a text not (yet) offered shows its label.
 */
export function fromData(value: unknown, texts: ReadonlyArray<OfferedText>): unknown {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return value;
  return withShown(value, shownValues(texts));
}

/**
 * [json], the editor's document, as a field's value: a value node keeps the text, catalog, id and
 * label, not what it shows; `attrs.texts` only when it names a text. Empty attributes are left
 * out, as the wire schema wants them.
 */
export function toData(json: unknown): unknown {
  if (Array.isArray(json)) return json.map(toData);
  if (!json || typeof json !== 'object') return json;
  const node = json as Json;
  if (node.type === 'value' || node.type === 'blank') {
    const attrs = (node.attrs ?? {}) as Json;
    const keep = node.type === 'value' ? ['text', 'catalog', 'id', 'label'] : ['label'];
    return {
      ...node,
      attrs: Object.fromEntries(
        keep.filter((k) => attrs[k] !== null && attrs[k] !== undefined).map((k) => [k, attrs[k]]),
      ),
    };
  }
  const out: Json = {};
  for (const [key, child] of Object.entries(node)) {
    if (key === 'attrs' && node.type === 'doc') {
      const texts = (child as Json | null)?.texts;
      if (Array.isArray(texts) && texts.length > 0) out.attrs = { texts };
      continue;
    }
    out[key] = toData(child);
  }
  return out;
}

/** The blocks choosing [text] puts in, each value showing what the data gives it. */
export function textBlocks(text: OfferedText): unknown[] {
  return withShown(structuredClone(text.content), shownValues([text])) as unknown[];
}

/** [used] with [text] added, once. */
export function withUsed(used: unknown, text: OfferedText): UsedText[] {
  const list = Array.isArray(used) ? (used as UsedText[]) : [];
  const entry: UsedText = text.catalog
    ? { text: text.key, catalog: text.catalog }
    : { text: text.key };
  const same = (u: UsedText) =>
    u.text === entry.text && (u.catalog ?? null) === (entry.catalog ?? null);
  return list.some(same) ? list : [...list, entry];
}

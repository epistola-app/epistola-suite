// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * A rich-text field on the interactive form (ADR 0059, docs/standard-texts.md): the text the person
 * writes, with placeholders naming fields of the data, and, when the field offers standard texts, a
 * choice of them to start from. The texts and the fields to insert come from the page (the form's own
 * route); what is chosen is edited here and sent as the field's data like anything typed.
 */

import { html, nothing, type TemplateResult } from 'lit';
import '../schema-editor/sections/EpistolaRichTextInput.js';
import type { PlaceholderField } from '../schema-editor/schema/placeholder-fields.js';
import {
  RICH_TEXT_FIELDS_SCHEMA_REF,
  type JsonObject,
  type JsonSchemaProperty,
  type JsonValue,
} from '../schema-editor/types.js';

/** A standard text a field offers, its placeholders annotated with their labels and values. */
export interface OfferedText {
  key: string;
  name: string;
  description?: string;
  /** The field of its data type its placeholders were put under; null for a text without one. */
  field?: string | null;
  content: JsonObject;
}

/** What a field offers, as the form's route answers. */
export interface TextOptionsAnswer {
  placeholders: PlaceholderField[];
  texts: OfferedText[];
}

/** The words this control says, in the reader's language. */
export interface StandardTextLabels {
  /** The toolbar's choice of a standard text to insert. */
  chooseText: string;
  loadingTexts: string;
  /** The toolbar's choice of a value to insert. */
  insertPlaceholder: string;
}

export const DEFAULT_STANDARD_TEXT_LABELS: StandardTextLabels = {
  chooseText: 'Insert a standard text',
  loadingTexts: 'Loading the standard texts…',
  insertPlaceholder: 'Insert a value',
};

/** What a field has offered so far: not asked yet (absent), being asked, or the answer (null: none). */
export type TextOptionsState = 'loading' | TextOptionsAnswer | null;

/** True when [node] is rich text with placeholders. */
export function isRichTextWithFields(node: JsonSchemaProperty): boolean {
  return node.$ref === RICH_TEXT_FIELDS_SCHEMA_REF;
}

/** `/decisions/1/note` → `decisions[1].note`: a field's place in the data, as the route names it. */
export function dataPathOf(pointer: string): string {
  return pointer
    .split('/')
    .slice(1)
    .map((t) => t.replace(/~1/g, '/').replace(/~0/g, '~'))
    .reduce(
      (path, token) =>
        /^\d+$/.test(token) ? `${path}[${token}]` : path ? `${path}.${token}` : token,
      '',
    );
}

export interface StandardTextControl {
  node: JsonSchemaProperty;
  id: string;
  value: JsonValue | undefined;
  /** What the field has offered so far; absent when not asked yet. */
  options: TextOptionsState | undefined;
  labels: StandardTextLabels;
  aria: string | typeof nothing;
  set(value: JsonValue | undefined): void;
  touch(): void;
  /** Asks what the field offers; absent when the page offers no standard texts. */
  load?: () => void;
}

/** [texts] as the toolbar names them: one offered once for each of several fields says which field. */
function offered(texts: OfferedText[]): OfferedText[] {
  const count = new Map<string, number>();
  for (const t of texts) count.set(t.key, (count.get(t.key) ?? 0) + 1);
  return texts.map((t) =>
    (count.get(t.key) ?? 0) > 1 && t.field ? { ...t, name: `${t.name} (${t.field})` } : t,
  );
}

/** The control: the text with its placeholders, its toolbar offering the field's standard texts and values. */
export function renderStandardTextControl(c: StandardTextControl): TemplateResult {
  const answer = c.options && c.options !== 'loading' ? c.options : null;
  if (c.load && c.options === undefined) {
    // Asked once, after this render; the answer draws the form again.
    queueMicrotask(() => c.load?.());
  }
  return html`<div class="ep-rich-text-fields">
    <epistola-rich-text-input
      id=${c.id}
      mode="block-v2"
      aria-describedby=${c.aria}
      .value=${c.value ?? null}
      .texts=${c.load ? offered(answer?.texts ?? []) : []}
      .placeholders=${answer?.placeholders ?? []}
      .placeholderLabels=${{ insert: c.labels.insertPlaceholder, insertText: c.labels.chooseText }}
      @rich-text-change=${(e: CustomEvent<{ value: JsonValue }>) => c.set(e.detail.value)}
      @focusout=${() => c.touch()}
    ></epistola-rich-text-input>
    ${
      c.load && c.options === 'loading'
        ? html`<p class="iform-help" data-testid="form-texts-loading">${c.labels.loadingTexts}</p>`
        : nothing
    }
  </div>`;
}

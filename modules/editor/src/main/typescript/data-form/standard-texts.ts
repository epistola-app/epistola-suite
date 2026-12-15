// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * A rich-text field on the interactive form (ADR 0059, docs/standard-texts.md): the text the person
 * writes and, when the field offers standard texts, a choice of them to add. A text is added as a
 * `standardText` block that names it; it shows filled in from the data, its marks showing each value
 * or, where the data has none, its label. The person may make it their own (its content is then sent
 * with it) or remove it; Epistola fills it in again when the letter is sent in.
 */

import { html, nothing, type TemplateResult } from 'lit';
import '../schema-editor/sections/EpistolaRichTextInput.js';
import type { OfferedText } from '../prosemirror/richTextBlockV2Schema.js';
import {
  RICH_TEXT_FIELDS_SCHEMA_REF,
  type JsonSchemaProperty,
  type JsonValue,
} from '../schema-editor/types.js';

export type { OfferedText };

/** What a field offers, as the form's route answers: the texts filled in from the data sent. */
export interface TextOptionsAnswer {
  total: number;
  texts: OfferedText[];
}

/** The words this control says, in the reader's language. */
export interface StandardTextLabels {
  /** The toolbar's choice of a standard text to add. */
  chooseText: string;
  loadingTexts: string;
  /** After a text's name in that choice: how many values it still lacks; `{0}` is the count. */
  missing: string;
  /** The button that makes a standard text the person's own. */
  edit: string;
  /** The button that removes a standard text. */
  remove: string;
  /** Beside a standard text the person made their own. */
  edited: string;
}

export const DEFAULT_STANDARD_TEXT_LABELS: StandardTextLabels = {
  chooseText: 'Add a standard text',
  loadingTexts: 'Loading the standard texts…',
  missing: '{0} to fill in',
  edit: 'Edit',
  remove: 'Remove',
  edited: 'edited',
};

/** What a field has offered so far: not asked yet (absent), being asked, or the answer (null: none). */
export type TextOptionsState = 'loading' | TextOptionsAnswer | null;

/** True when [node] is rich text that may name standard texts. */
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

/** The control: the text with its standard texts, its toolbar offering the ones the field offers. */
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
      .texts=${answer?.texts ?? []}
      .offersTexts=${!!c.load}
      .placeholderLabels=${{
        insertText: c.labels.chooseText,
        missing: c.labels.missing,
        edit: c.labels.edit,
        remove: c.labels.remove,
        edited: c.labels.edited,
      }}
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

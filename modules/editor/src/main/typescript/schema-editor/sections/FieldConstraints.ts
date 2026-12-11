// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The detail panel's rules for the selected field's type (text, numbers, lists, objects), and the
 * keywords kept on it that the panel cannot edit.
 */

import { html, nothing } from 'lit';
import type {
  ArrayField,
  JsonObject,
  JsonValue,
  ObjectField,
  OfferableText,
  PrimitiveField,
  SchemaField,
  SchemaFieldUpdate,
  StringFormat,
  TextOffer,
} from '../types.js';
import { TEXT_OFFERS_KEYWORD } from '../types.js';
import { TEXT_FIELD_KEYWORDS } from '../schema/schema-keywords.js';
import { pathToErrorId } from '../validation-display.js';
import type { SchemaUiState } from './SchemaSection.js';

/**
 * String format options. Date and date-time are first-class field types (see
 * FIELD_TYPES), not string formats, so only the non-date formats appear here.
 */
const STRING_FORMATS: Array<{ value: StringFormat | ''; label: string }> = [
  { value: '', label: 'None' },
  { value: 'email', label: 'Email' },
  { value: 'uri', label: 'URI' },
  { value: 'uuid', label: 'UUID' },
];

export function renderTypeConstraints(
  field: SchemaField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  if (field.type === 'string') {
    return renderStringConstraints(field, uiState, emitUpdate);
  }
  if (field.type === 'number' || field.type === 'integer') {
    return renderNumericConstraints(field, uiState, emitUpdate);
  }
  if (field.type === 'array') {
    return renderArrayConstraints(field, uiState, emitUpdate);
  }
  if (field.type === 'object') {
    return renderObjectConstraints(field, uiState, emitUpdate);
  }
  if (field.type === 'richTextFields') {
    return renderTextFieldConstraints(field, uiState, emitUpdate);
  }
  if ((field.type === 'richTextBlock' || field.type === 'richTextInline') && uiState.textFields) {
    // The plain rich-text types offer no standard texts; someone looking for them is told where they are.
    return html`<p class="dc-detail-hint" data-testid="dc-texts-elsewhere">
      To let people pick standard texts for this field, change its type to Rich text with
      placeholders.
    </p>`;
  }
  return nothing;
}

// =============================================================================
// Rich text with placeholders (standard texts)
// =============================================================================

/** The strings of [raw] (a list), each once. */
function stringsOf(raw: unknown): string[] {
  return Array.isArray(raw)
    ? [...new Set(raw.filter((s): s is string => typeof s === 'string'))]
    : [];
}

function textOfferOf(field: SchemaField): TextOffer {
  const raw = field.extraKeywords?.[TEXT_OFFERS_KEYWORD];
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return { tags: [], texts: [] };
  const offer = raw as JsonObject;
  return { tags: stringsOf(offer.tags), texts: stringsOf(offer.texts) };
}

/** [text] split on commas and lines, trimmed, each once. */
function listOf(text: string): string[] {
  return [
    ...new Set(
      text
        .split(/[\n,]/)
        .map((s) => s.trim())
        .filter((s) => s !== ''),
    ),
  ];
}

/**
 * What a rich-text field offers (ADR 0059): the standard texts of this catalog carrying one of its
 * tags, and those it names by key. A text is offered where the contract has a field of the text's
 * data type, with wording in the letter's language.
 *
 * With the catalog's texts at hand the tags and texts are chosen from them, and what the field then
 * offers is listed; without, they are typed.
 */
function renderTextFieldConstraints(
  field: PrimitiveField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const offer = textOfferOf(field);
  return uiState.texts
    ? renderTextOfferChoice(offer, uiState.texts, uiState, emitUpdate)
    : renderTextOfferTyped(offer, uiState, emitUpdate);
}

/** One chosen tag or text, with a button that takes it out of the offer. */
function renderOfferChip(
  label: string,
  title: string,
  readOnly: boolean,
  remove: () => void,
): unknown {
  return html`<span class="dc-offer-chip" title=${title}>
    ${label}
    ${
      readOnly
        ? nothing
        : html`<button
            type="button"
            class="dc-offer-chip-remove"
            aria-label=${`Remove ${label}`}
            @click=${remove}
          >
            ×
          </button>`
    }
  </span>`;
}

/** A choice that adds what is chosen and goes back to saying what it adds. */
function renderOfferAdd(
  testId: string,
  prompt: string,
  options: Array<{ value: string; label: string }>,
  add: (value: string) => void,
): unknown {
  if (options.length === 0) return nothing;
  return html`<select
    class="ep-select dc-detail-select dc-offer-add"
    data-testid=${testId}
    aria-label=${prompt}
    @change=${(e: Event) => {
      const select = e.target as HTMLSelectElement;
      const value = select.value;
      select.value = '';
      if (value) add(value);
    }}
  >
    <option value="">+ ${prompt}</option>
    ${options.map((o) => html`<option value=${o.value}>${o.label}</option>`)}
  </select>`;
}

function renderTextOfferChoice(
  offer: TextOffer,
  texts: OfferableText[],
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const readOnly = uiState.readOnly;
  const update = (next: TextOffer) => emitUpdate({ textOffer: next });
  const byKey = new Map(texts.map((t) => [t.key, t]));

  const tagCount = new Map<string, number>();
  for (const text of texts) {
    for (const tag of text.tags) tagCount.set(tag, (tagCount.get(tag) ?? 0) + 1);
  }
  const tagsToAdd = [...tagCount.keys()]
    .filter((tag) => !offer.tags.includes(tag))
    .sort((a, b) => a.localeCompare(b))
    .map((tag) => {
      const count = tagCount.get(tag) ?? 0;
      return { value: tag, label: `${tag} (${count} ${count === 1 ? 'text' : 'texts'})` };
    });

  const offered = texts
    .filter((t) => offer.texts.includes(t.key) || t.tags.some((tag) => offer.tags.includes(tag)))
    .sort((a, b) => a.name.localeCompare(b.name));
  const textsToAdd = texts
    .filter((t) => !offered.includes(t))
    .sort((a, b) => a.name.localeCompare(b.name))
    .map((t) => ({ value: t.key, label: t.name }));
  const missing = offer.texts.filter((key) => !byKey.has(key));

  // A data type is the same one whatever alias names it: its page tells them apart.
  const typeOf = (ref: string) => uiState.dataTypes?.describe(ref)?.href ?? ref;
  const has = new Set((uiState.dataTypeRefs ?? []).map(typeOf));
  const why = (text: OfferableText) => {
    const tags = text.tags.filter((tag) => offer.tags.includes(tag));
    return tags.length > 0 ? `tag ${tags.join(', ')}` : 'chosen by name';
  };

  return html`
    <div class="dc-detail-section-label">Standard texts</div>
    ${
      texts.length === 0
        ? html`<p class="dc-detail-hint" data-testid="dc-offer-none">
            This catalog has no standard texts yet. Add them under Standard texts, then choose here
            which of them this field offers.
          </p>`
        : nothing
    }
    <div class="dc-detail-row">
      <span class="dc-detail-label">Every text tagged</span>
      <div class="dc-offer-chips" data-testid="dc-offered-tags">
        ${offer.tags.map((tag) =>
          renderOfferChip(
            tag,
            tagCount.has(tag) ? tag : `${tag}: no text has this tag yet`,
            readOnly,
            () => update({ ...offer, tags: offer.tags.filter((t) => t !== tag) }),
          ),
        )}
        ${
          readOnly
            ? nothing
            : renderOfferAdd('dc-offer-add-tag', 'Add a tag', tagsToAdd, (tag) =>
                update({ ...offer, tags: [...offer.tags, tag] }),
              )
        }
      </div>
    </div>
    <div class="dc-detail-row">
      <span class="dc-detail-label">And these texts</span>
      <div class="dc-offer-chips" data-testid="dc-offered-texts">
        ${offer.texts.map((key) =>
          renderOfferChip(byKey.get(key)?.name ?? key, key, readOnly, () =>
            update({ ...offer, texts: offer.texts.filter((k) => k !== key) }),
          ),
        )}
        ${
          readOnly
            ? nothing
            : renderOfferAdd('dc-offer-add-text', 'Add a text', textsToAdd, (key) =>
                update({ ...offer, texts: [...offer.texts, key] }),
              )
        }
      </div>
    </div>
    <div class="dc-detail-row">
      <span class="dc-detail-label">
        ${
          offered.length === 0
            ? 'This field offers no text yet'
            : `This field offers ${offered.length} ${offered.length === 1 ? 'text' : 'texts'}`
        }
      </span>
      <ul class="dc-offer-list" data-testid="dc-offer-result">
        ${offered.map((text) => {
          const fits = text.dataType === null || has.has(typeOf(text.dataType));
          return html`<li class=${fits ? '' : 'dc-offer-unfit'} data-text=${text.key}>
            <span class="dc-offer-name">${text.name}</span>
            <span class="dc-offer-why">${why(text)} · ${text.languages.join(', ')}</span>
            ${
              fits
                ? nothing
                : html`<span class="dc-offer-warning" data-testid="dc-offer-unfit">
                    Not offered yet: this data contract has no field of data type
                    ${text.dataTypeName ?? text.dataType}.
                  </span>`
            }
          </li>`;
        })}
        ${missing.map(
          (key) =>
            html`<li class="dc-offer-unfit" data-text=${key}>
              <span class="dc-offer-name">${key}</span>
              <span class="dc-offer-warning" data-testid="dc-offer-missing">
                This catalog has no text with this key.
              </span>
            </li>`,
        )}
      </ul>
    </div>
    <p class="dc-detail-hint">
      A person writing a letter picks from these, in the letter's language. A new text with one of
      the tags is offered from the catalog's next release, without changing this template.
    </p>
  `;
}

function renderTextOfferTyped(
  offer: TextOffer,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const readOnly = uiState.readOnly;
  return html`
    <div class="dc-detail-section-label">Standard texts</div>
    <div class="dc-detail-row">
      <label class="dc-detail-label" for="dc-detail-offered-tags">Tags</label>
      <input
        id="dc-detail-offered-tags"
        class="ep-input dc-detail-input"
        data-testid="dc-offered-tags"
        maxlength="2000"
        placeholder="decision"
        .value=${offer.tags.join(', ')}
        ?disabled=${readOnly}
        @change=${(e: Event) =>
          emitUpdate({
            textOffer: { ...offer, tags: listOf((e.target as HTMLInputElement).value) },
          })}
      />
    </div>
    <div class="dc-detail-row">
      <label class="dc-detail-label" for="dc-detail-offered-texts">Texts</label>
      <textarea
        id="dc-detail-offered-texts"
        class="ep-textarea dc-detail-input"
        data-testid="dc-offered-texts"
        rows="3"
        maxlength="5000"
        placeholder="objection-granted"
        .value=${offer.texts.join('\n')}
        ?disabled=${readOnly}
        @change=${(e: Event) =>
          emitUpdate({
            textOffer: { ...offer, texts: listOf((e.target as HTMLTextAreaElement).value) },
          })}
      ></textarea>
    </div>
    <p class="dc-detail-hint">
      The texts of this catalog carrying one of these tags, separated by commas, and the texts named
      by key, one per line. A text is offered where this contract has a field of its data type, in
      letters of a language it has wording in.
    </p>
  `;
}

function renderStringConstraints(
  field: PrimitiveField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const fieldError = uiState.fieldErrors.get(field.id);
  const errorId = fieldError ? pathToErrorId(field.id) : undefined;
  const patternError = regularExpressionError(field.pattern);
  const patternErrorId = `${pathToErrorId(field.id)}-pattern`;
  const currentFormat = field.format ?? '';
  // A format the list does not name, read from a schema, is offered as it is so
  // the select shows it instead of falling back to "None".
  const formats = STRING_FORMATS.some((f) => f.value === currentFormat)
    ? STRING_FORMATS
    : [...STRING_FORMATS, { value: currentFormat, label: currentFormat }];
  return html`
    <div class="dc-detail-section-label">Constraints</div>
    <div class="dc-detail-row">
      <label class="dc-detail-label">Format</label>
      <select
        class="ep-select dc-detail-select"
        data-testid="dc-format-select"
        .value=${currentFormat}
        ?disabled=${uiState.readOnly}
        @change=${(e: Event) => {
          const val = (e.target as HTMLSelectElement).value;
          emitUpdate({ format: val || undefined });
        }}
      >
        ${formats.map(
          (f) =>
            html`<option value=${f.value} ?selected=${currentFormat === f.value}>
              ${f.label}
            </option>`,
        )}
      </select>
    </div>
    <div class="dc-detail-row">
      <label class="dc-detail-label" for="dc-detail-enum">Allowed values</label>
      <textarea
        class="ep-input dc-detail-textarea"
        id="dc-detail-enum"
        data-testid="dc-enum-input"
        rows=${Math.min(10, Math.max(3, (field.enum?.length ?? 0) + 1))}
        .value=${(field.enum ?? []).join('\n')}
        placeholder="Any text — or one allowed value per line"
        ?disabled=${uiState.readOnly}
        @change=${(e: Event) => {
          emitUpdate({ enum: parseAllowedValues((e.target as HTMLTextAreaElement).value) });
        }}
      ></textarea>
    </div>
    <div class="dc-detail-row">
      <label class="dc-detail-label" for="dc-detail-pattern">Pattern</label>
      <input
        type="text"
        class="ep-input dc-detail-input dc-detail-input-code ${patternError ? 'dc-input-error' : ''}"
        id="dc-detail-pattern"
        data-testid="dc-pattern-input"
        .value=${field.pattern ?? ''}
        placeholder="Regular expression"
        title="Checked by the server when an example is saved"
        ?disabled=${uiState.readOnly}
        aria-describedby=${patternError ? patternErrorId : nothing}
        @change=${(e: Event) => {
          const value = (e.target as HTMLInputElement).value;
          emitUpdate({ pattern: value === '' ? undefined : value });
        }}
      />
      ${
        patternError
          ? html`<span class="dc-field-error" id=${patternErrorId} data-testid="dc-pattern-error"
              >Not a valid regular expression: ${patternError}</span
            >`
          : nothing
      }
    </div>
    <div class="dc-detail-constraints">
      ${renderCountRow(
        'Min length',
        'dc-min-length-input',
        field.minLength,
        !!fieldError,
        errorId,
        uiState.readOnly,
        (val) => emitUpdate({ minLength: val }),
      )}
      ${renderCountRow(
        'Max length',
        'dc-max-length-input',
        field.maxLength,
        !!fieldError,
        errorId,
        uiState.readOnly,
        (val) => emitUpdate({ maxLength: val }),
      )}
    </div>
  `;
}

/** Allowed values from the panel's list: one per line, trimmed, without blanks or repeats. */
function parseAllowedValues(text: string): string[] | undefined {
  const values = [...new Set(text.split(/\r?\n/).map((line) => line.trim()))].filter(Boolean);
  return values.length > 0 ? values : undefined;
}

function renderObjectConstraints(
  field: ObjectField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  return html`
    <div class="dc-detail-section-label">Constraints</div>
    <div class="dc-detail-row dc-detail-row-inline">
      <input
        type="checkbox"
        class="ep-checkbox"
        id="dc-detail-reject-unknown"
        data-testid="dc-reject-unknown-checkbox"
        .checked=${field.rejectUnknownFields === true}
        ?disabled=${uiState.readOnly}
        @change=${(e: Event) => {
          emitUpdate({ rejectUnknownFields: (e.target as HTMLInputElement).checked || undefined });
        }}
      />
      <label class="dc-detail-label" for="dc-detail-reject-unknown">
        Reject fields the contract does not name
      </label>
    </div>
  `;
}

function renderNumericConstraints(
  field: PrimitiveField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const min = field.minimum;
  const max = field.maximum;
  const step = field.type === 'integer' ? '1' : 'any';

  return html`
    <div class="dc-detail-section-label">Constraints</div>
    <div class="dc-detail-constraints">
      <div class="dc-detail-row">
        <label class="dc-detail-label">Minimum</label>
        <input
          type="number"
          class="ep-input dc-detail-input"
          data-testid="dc-minimum-input"
          step=${step}
          .value=${min !== undefined ? String(min) : ''}
          placeholder="—"
          ?disabled=${uiState.readOnly}
          @change=${(e: Event) => {
            const val = (e.target as HTMLInputElement).value;
            emitUpdate({ minimum: val ? Number(val) : undefined });
          }}
        />
      </div>
      <div class="dc-detail-row">
        <label class="dc-detail-label">Maximum</label>
        <input
          type="number"
          class="ep-input dc-detail-input"
          data-testid="dc-maximum-input"
          step=${step}
          .value=${max !== undefined ? String(max) : ''}
          placeholder="—"
          ?disabled=${uiState.readOnly}
          @change=${(e: Event) => {
            const val = (e.target as HTMLInputElement).value;
            emitUpdate({ maximum: val ? Number(val) : undefined });
          }}
        />
      </div>
    </div>
  `;
}

/**
 * Why [pattern] is not a JSON Schema regular expression (ECMA-262, read by the browser), or
 * `undefined` when it is.
 *
 * A hint that does not block saving: the server checks the pattern on save, with Java's regular
 * expressions. Most of what is marked here, such as an unclosed bracket, the server refuses too.
 * Java also reads inline flags (`(?i)`), atomic groups and possessive quantifiers, which ECMA-262
 * lacks: the server saves those, but a caller validating with another JSON Schema validator cannot
 * read them, so they are marked as well. The pattern is read without the `u` flag, which leaves
 * escapes such as `\-` and `\Z` alone.
 */
function regularExpressionError(pattern: string | undefined): string | undefined {
  if (!pattern) return undefined;
  try {
    // Throws a SyntaxError for what the browser cannot read.
    RegExp(pattern);
    return undefined;
  } catch (error) {
    // "Invalid regular expression: /([/: Unterminated character class" → the reason alone.
    const message = error instanceof Error ? error.message : String(error);
    return message.split(': ').pop() || message;
  }
}

function renderCountRow(
  label: string,
  testId: string,
  value: number | undefined,
  hasError: boolean,
  errorId: string | undefined,
  readOnly: boolean,
  onChange: (val: number | undefined) => void,
): unknown {
  return html`
    <div class="dc-detail-row">
      <label class="dc-detail-label">${label}</label>
      <input
        type="number"
        class="ep-input dc-detail-input ${hasError ? 'dc-input-error' : ''}"
        data-testid=${testId}
        min="0"
        step="1"
        .value=${value !== undefined ? String(value) : ''}
        placeholder="—"
        ?disabled=${readOnly}
        aria-describedby=${hasError ? errorId : nothing}
        @change=${(e: Event) => {
          const val = (e.target as HTMLInputElement).value;
          onChange(val ? Number(val) : undefined);
        }}
      />
    </div>
  `;
}

function renderArrayConstraints(
  field: ArrayField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const fieldError = uiState.fieldErrors.get(field.id);
  const errorId = fieldError ? pathToErrorId(field.id) : undefined;

  return html`
    <div class="dc-detail-section-label">Constraints</div>
    <div class="dc-detail-constraints">
      ${renderCountRow(
        'Min items',
        'dc-min-items-input',
        field.minItems,
        !!fieldError,
        errorId,
        uiState.readOnly,
        (val) => emitUpdate({ minItems: val }),
      )}
      ${renderCountRow(
        'Max items',
        'dc-max-items-input',
        field.maxItems,
        !!fieldError,
        errorId,
        uiState.readOnly,
        (val) => emitUpdate({ maxItems: val }),
      )}
    </div>
    <div class="dc-detail-row dc-detail-row-inline">
      <input
        type="checkbox"
        class="ep-checkbox"
        id="dc-detail-unique-items"
        data-testid="dc-unique-items-checkbox"
        .checked=${field.uniqueItems === true}
        ?disabled=${uiState.readOnly}
        @change=${(e: Event) => {
          emitUpdate({ uniqueItems: (e.target as HTMLInputElement).checked || undefined });
        }}
      />
      <label class="dc-detail-label" for="dc-detail-unique-items">Items must be unique</label>
    </div>
    ${fieldError ? html`<span class="dc-field-error" id=${errorId}>${fieldError}</span>` : nothing}
  `;
}

// =============================================================================
// Keywords kept without editing
// =============================================================================

function withoutTextFieldKeywords(extras: JsonObject | undefined): JsonObject | undefined {
  if (!extras) return undefined;
  const kept = Object.fromEntries(
    Object.entries(extras).filter(([k]) => !TEXT_FIELD_KEYWORDS.has(k)),
  );
  return Object.keys(kept).length > 0 ? kept : undefined;
}

/** A kept value as compact JSON, shortened for the panel; the full value is in its title. */
function keptValue(value: JsonValue): string {
  const text = JSON.stringify(value);
  return text.length > 60 ? `${text.slice(0, 59)}…` : text;
}

function renderKeywordList(keywords: JsonObject): unknown {
  return html`
    <dl class="dc-kept-keyword-list">
      ${Object.entries(keywords).map(
        ([keyword, value]) => html`
          <div class="dc-kept-keyword">
            <dt><code>${keyword}</code></dt>
            <dd><code title=${JSON.stringify(value)}>${keptValue(value)}</code></dd>
          </div>
        `,
      )}
    </dl>
  `;
}

/**
 * The keywords of the field's schema the visual editor keeps but does not
 * edit, read-only, so the author can see what else the contract asks of the
 * field and that a type change drops what depends on the type.
 */
export function renderKeptKeywords(field: SchemaField): unknown {
  // What a rich-text field offers is edited above, not kept unseen.
  const own =
    field.type === 'richTextFields'
      ? withoutTextFieldKeywords(field.extraKeywords)
      : field.extraKeywords;
  const items = field.type === 'array' ? field.itemExtraKeywords : undefined;
  if (!own && !items) return nothing;

  return html`
    <div class="dc-kept-keywords" data-testid="dc-kept-keywords">
      <div class="dc-detail-section-label">Other schema keywords</div>
      <p class="dc-detail-hint">
        Kept as they are when you save. Changing the type removes the ones that depend on it. Change
        them by importing a schema.
      </p>
      ${own ? renderKeywordList(own) : nothing}
      ${
        items
          ? html`
              <div class="dc-kept-keyword-scope">On each item</div>
              ${renderKeywordList(items)}
            `
          : nothing
      }
    </div>
  `;
}

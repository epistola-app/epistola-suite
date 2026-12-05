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
  PrimitiveField,
  SchemaField,
  SchemaFieldUpdate,
  StringFormat,
} from '../types.js';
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
  return nothing;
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
  const own = field.extraKeywords;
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

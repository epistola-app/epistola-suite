// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * SchemaSection — Two-panel visual schema builder.
 *
 * Left panel: compact field list with expand/collapse for nested fields.
 * Right panel: detail form for the selected field (name, type, constraints).
 *
 * Accepts VisualSchema directly — no conversion in the render path.
 */

import { html, nothing } from 'lit';
import type {
  ArrayField,
  JsonObject,
  JsonValue,
  ObjectField,
  PrimitiveField,
  SchemaField,
  SchemaFieldType,
  SchemaFieldUpdate,
  StringFormat,
  VisualSchema,
} from '../types.js';
import type { SchemaCommand } from '../schema/commands.js';
import { isValidFieldName } from '../schema/conversion.js';
import {
  type FieldLocation,
  fieldTargetLabel,
  findFieldLocation,
  supportsNestedFields,
} from '../schema/field-location.js';
import {
  ARRAY_ITEM_FIELD_TYPES as ARRAY_ITEM_TYPES,
  CONTRACT_FIELD_TYPES as FIELD_TYPES,
  FIELD_TYPE_LABELS,
} from '../field-types.js';
import { renderSchemaFieldListItem } from './SchemaFieldRow.js';
import { pathToErrorId } from '../validation-display.js';
import { NULLABLE_FIELD_TYPES } from '../schema/schema-keywords.js';
import { selectValue } from './select-value.js';

export interface SchemaUiState {
  /** Client-computed schema-field constraint errors, keyed by field id. */
  fieldErrors: Map<string, string>;
  canUndo: boolean;
  canRedo: boolean;
  selectedFieldId: string | null;
  readOnly: boolean;
  jsonPanelOpen: boolean;
}

export interface SchemaSectionCallbacks {
  onCommand: (command: SchemaCommand) => void;
  onToggleFieldExpand: (fieldId: string) => void;
  onSelectField: (fieldId: string) => void;
  onUndo: () => void;
  onRedo: () => void;
  onAddField: (parentFieldId: string | null) => void;
  onRequestFieldNameFocus: (fieldId: string, selectAll: boolean) => void;
  onImport: () => void;
  onToggleJson: () => void;
}

// =============================================================================
// Main render
// =============================================================================

export function renderSchemaSection(
  visualSchema: VisualSchema,
  uiState: SchemaUiState,
  callbacks: SchemaSectionCallbacks,
  expandedFields: Set<string>,
): unknown {
  const fields = visualSchema.fields;
  const hasFields = fields.length > 0;
  const selectedField = uiState.selectedFieldId
    ? findFieldLocation(fields, uiState.selectedFieldId)
    : null;

  return html`
    <section class="dc-section">
      <h3 class="dc-section-label">Schema Definition</h3>
      <p class="dc-section-hint">
        Define the data fields that templates can use. Each field becomes a variable available in
        template expressions.
      </p>

      <!-- Toolbar -->
      <div class="dc-toolbar">
        <button
          class="ep-btn ep-btn-outline ep-btn-sm dc-add-field-btn"
          @click=${() => callbacks.onAddField(null)}
          ?disabled=${uiState.readOnly}
          aria-label="Add field to data contract"
        >
          + Add field to data contract
        </button>

        <button
          class="ep-btn ep-btn-outline ep-btn-sm dc-btn-icon"
          ?disabled=${uiState.readOnly}
          @click=${() => callbacks.onImport()}
          title="Import a JSON Schema"
        >
          Import
        </button>

        <button
          class="ep-btn ep-btn-outline ep-btn-sm dc-btn-icon"
          @click=${() => callbacks.onToggleJson()}
        >
          <span
            class="dc-json-toggle-arrow ${uiState.jsonPanelOpen ? 'dc-json-toggle-arrow-open' : ''}"
            >&#9654;</span
          >
          JSON
        </button>

        <div class="dc-toolbar-spacer"></div>

        <button
          class="ep-btn ep-btn-outline ep-btn-sm dc-undo-btn"
          @click=${() => callbacks.onUndo()}
          ?disabled=${uiState.readOnly || !uiState.canUndo}
          title="Undo (Ctrl+Z)"
          aria-label="Undo"
        >
          <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
            <path
              d="M3 6h7a4 4 0 014 4v0M3 6l3-3M3 6l3 3"
              stroke="currentColor"
              stroke-width="1.5"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
          </svg>
          Undo
        </button>

        <button
          class="ep-btn ep-btn-outline ep-btn-sm dc-redo-btn"
          @click=${() => callbacks.onRedo()}
          ?disabled=${uiState.readOnly || !uiState.canRedo}
          title="Redo (Ctrl+Shift+Z)"
          aria-label="Redo"
        >
          <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
            <path
              d="M13 6H6a4 4 0 00-4 4v0M13 6l-3-3M13 6l-3 3"
              stroke="currentColor"
              stroke-width="1.5"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
          </svg>
          Redo
        </button>
      </div>

      <!-- Two-panel layout -->
      ${
        hasFields
          ? html`
              <div class="dc-schema-layout">
                ${renderFieldList(fields, uiState, callbacks, expandedFields)}
                ${renderDetailPanel(selectedField, fields, uiState, callbacks)}
              </div>
            `
          : html`<div class="dc-empty-state">
              No fields defined yet. Use Add field to data contract above.
            </div>`
      }
    </section>
  `;
}

// =============================================================================
// Left panel: field list
// =============================================================================

function renderFieldList(
  fields: SchemaField[],
  uiState: SchemaUiState,
  callbacks: SchemaSectionCallbacks,
  expandedFields: Set<string>,
): unknown {
  return html`
    <div class="dc-field-list">
      <div class="dc-field-list-header">
        <span>Fields</span>
      </div>
      <div class="dc-field-list-items">
        ${fields.map((field) =>
          renderSchemaFieldListItem(
            field,
            0,
            expandedFields,
            uiState.selectedFieldId,
            callbacks.onToggleFieldExpand,
            callbacks.onSelectField,
          ),
        )}
      </div>
    </div>
  `;
}

// =============================================================================
// Right panel: detail form
// =============================================================================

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

/** Item-type select value for a list whose schema declares no `items`. */
const ANY_ITEM = '__any__';

function renderDetailPanel(
  location: FieldLocation | null,
  fields: readonly SchemaField[],
  uiState: SchemaUiState,
  callbacks: SchemaSectionCallbacks,
): unknown {
  if (!location) {
    return html`
      <div class="dc-detail-panel">
        <div class="dc-detail-empty">Select a field to edit its properties</div>
      </div>
    `;
  }

  const field = location.field;

  const emitUpdate = (updates: SchemaFieldUpdate) => {
    callbacks.onCommand({ type: 'updateField', fieldId: field.id, updates });
  };

  const canHaveNested = supportsNestedFields(field);
  const childTarget = canHaveNested ? fieldTargetLabel(fields, field.id) : null;
  const siblingTarget = fieldTargetLabel(fields, location.parentFieldId);

  const commitName = (input: HTMLInputElement): void => {
    const value = input.value.trim();
    if (!value || !isValidFieldName(value)) {
      input.value = field.name;
      return;
    }
    if (value !== field.name) emitUpdate({ name: value });
  };

  return html`
    <div class="dc-detail-panel">
      <h4 class="dc-detail-title">${field.name}</h4>

      <div class="dc-detail-form">
        <!-- Name -->
        <div class="dc-detail-row">
          <label class="dc-detail-label">Name</label>
          <input
            type="text"
            class="ep-input dc-detail-input"
            id="dc-schema-field-name-${field.id}"
            data-schema-field-name
            .value=${field.name}
            placeholder="Field name"
            title="Letters, digits, and underscores only. Must start with a letter or underscore."
            ?disabled=${uiState.readOnly}
            @input=${(e: Event) => {
              const input = e.target as HTMLInputElement;
              const pos = input.selectionStart ?? 0;
              const filtered = input.value.replace(/[^a-zA-Z0-9_]/g, '');
              if (filtered !== input.value) {
                input.value = filtered;
                input.selectionStart = input.selectionEnd = pos - 1;
              }
            }}
            @change=${(e: Event) => {
              commitName(e.target as HTMLInputElement);
            }}
            @keydown=${(e: KeyboardEvent) => {
              const input = e.currentTarget as HTMLInputElement;
              if (e.key === 'Enter') {
                e.preventDefault();
                commitName(input);
                callbacks.onRequestFieldNameFocus(field.id, false);
              } else if (e.key === 'Escape') {
                e.preventDefault();
                input.value = field.name;
                input.focus();
              }
            }}
          />
        </div>

        <!-- Type -->
        <div class="dc-detail-row">
          <label class="dc-detail-label">Type</label>
          <select
            class="ep-select dc-detail-select"
            data-testid="dc-field-type-select"
            .value=${field.type}
            ?disabled=${uiState.readOnly}
            @change=${(e: Event) => {
              const newType = (e.target as HTMLSelectElement).value as SchemaFieldType;
              const updates: SchemaFieldUpdate = { type: newType };
              if (newType === 'array') {
                updates.arrayItemType = 'string';
              }
              emitUpdate(updates);
            }}
          >
            ${FIELD_TYPES.map(
              (t) =>
                html`<option value=${t} ?selected=${field.type === t}>
                  ${FIELD_TYPE_LABELS[t]}
                </option>`,
            )}
          </select>
        </div>

        <!-- Array item type -->
        ${
          field.type === 'array'
            ? html`
                <div class="dc-detail-row">
                  <label class="dc-detail-label">Item type</label>
                  <select
                    class="ep-select dc-detail-select"
                    data-testid="dc-item-type-select"
                    .value=${field.itemsUnspecified ? ANY_ITEM : field.arrayItemType}
                    ?disabled=${uiState.readOnly}
                    @change=${(e: Event) => {
                      const value = (e.target as HTMLSelectElement).value;
                      if (value === ANY_ITEM) return;
                      emitUpdate({ arrayItemType: value as SchemaFieldType });
                    }}
                  >
                    ${
                      field.itemsUnspecified
                        ? html`<option value=${ANY_ITEM} selected>Anything (not specified)</option>`
                        : nothing
                    }
                    ${ARRAY_ITEM_TYPES.map(
                      (t) => html`
                        <option
                          value=${t}
                          ?selected=${!field.itemsUnspecified && field.arrayItemType === t}
                        >
                          ${FIELD_TYPE_LABELS[t]}
                        </option>
                      `,
                    )}
                  </select>
                </div>
              `
            : nothing
        }

        <!-- Required -->
        <div class="dc-detail-row dc-detail-row-inline">
          <input
            type="checkbox"
            class="ep-checkbox"
            id="dc-detail-required"
            .checked=${field.required}
            ?disabled=${uiState.readOnly}
            @change=${(e: Event) => {
              emitUpdate({ required: (e.target as HTMLInputElement).checked });
            }}
          />
          <label class="dc-detail-label" for="dc-detail-required">Required</label>
        </div>

        <!-- Null -->
        ${
          NULLABLE_FIELD_TYPES.has(field.type)
            ? html`
                <div class="dc-detail-row dc-detail-row-inline">
                  <input
                    type="checkbox"
                    class="ep-checkbox"
                    id="dc-detail-nullable"
                    data-testid="dc-nullable-checkbox"
                    .checked=${'nullable' in field && field.nullable === true}
                    ?disabled=${uiState.readOnly}
                    @change=${(e: Event) => {
                      emitUpdate({ nullable: (e.target as HTMLInputElement).checked || undefined });
                    }}
                  />
                  <label class="dc-detail-label" for="dc-detail-nullable">Can be null</label>
                </div>
              `
            : nothing
        }

        <!-- Title -->
        <div class="dc-detail-row">
          <label class="dc-detail-label" for="dc-detail-title">Title</label>
          <input
            type="text"
            class="ep-input dc-detail-input"
            id="dc-detail-title"
            data-testid="dc-title-input"
            .value=${field.title ?? ''}
            placeholder="Optional short label"
            ?disabled=${uiState.readOnly}
            @change=${(e: Event) => {
              const value = (e.target as HTMLInputElement).value.trim();
              emitUpdate({ title: value || undefined });
            }}
          />
        </div>

        <!-- Description -->
        <div class="dc-detail-row">
          <label class="dc-detail-label">Description</label>
          <textarea
            class="ep-input dc-detail-textarea"
            .value=${field.description ?? ''}
            placeholder="Optional description"
            ?disabled=${uiState.readOnly}
            @change=${(e: Event) => {
              const value = (e.target as HTMLTextAreaElement).value;
              emitUpdate({ description: value || undefined });
            }}
          ></textarea>
        </div>

        <!-- Default value -->
        ${renderDefaultValueRow(field, uiState, emitUpdate)}

        <!-- Type-specific constraints -->
        ${renderTypeConstraints(field, uiState, emitUpdate)}

        <!-- Keywords kept without editing -->
        ${renderKeptKeywords(field)}

        <!-- Actions -->
        <div class="dc-detail-actions">
          <div class="dc-detail-add-actions">
            ${
              childTarget
                ? renderAddFieldAction(field.id, childTarget, true, uiState.readOnly, callbacks)
                : nothing
            }
            ${renderAddFieldAction(
              location.parentFieldId,
              siblingTarget,
              !childTarget,
              uiState.readOnly,
              callbacks,
            )}
          </div>

          <div class="dc-toolbar-spacer"></div>

          <button
            class="dc-detail-delete-btn"
            @click=${() => callbacks.onCommand({ type: 'deleteField', fieldId: field.id })}
            ?disabled=${uiState.readOnly}
          >
            Delete Field
          </button>
        </div>
      </div>
    </div>
  `;
}

function renderAddFieldAction(
  parentFieldId: string | null,
  target: { visible: string; accessible: string },
  primary: boolean,
  readOnly: boolean,
  callbacks: SchemaSectionCallbacks,
): unknown {
  const accessibleLabel = `Add field to ${target.accessible}`;
  return html`
    <button
      class="ep-btn ${
        primary ? 'ep-btn-primary' : 'ep-btn-outline'
      } ep-btn-sm dc-context-add-field-btn"
      @click=${() => callbacks.onAddField(parentFieldId)}
      ?disabled=${readOnly}
      aria-label=${accessibleLabel}
      title=${accessibleLabel}
    >
      <span aria-hidden="true">+ Add field to</span>
      <span class="dc-context-target" aria-hidden="true">${target.visible}</span>
    </button>
  `;
}

// =============================================================================
// Default value
// =============================================================================

/** Field types the "Default value" control supports (scalars only). */
const DEFAULT_VALUE_TYPES = new Set<SchemaFieldType>([
  'string',
  'number',
  'integer',
  'boolean',
  'date',
  'datetime',
]);

function renderDefaultValueRow(
  field: SchemaField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  if (field.type === 'array' || field.type === 'object' || !DEFAULT_VALUE_TYPES.has(field.type)) {
    return nothing;
  }

  const fieldError = uiState.fieldErrors.get(field.id);
  const errorId = fieldError ? pathToErrorId(field.id) : undefined;

  return html`
    <div class="dc-detail-row">
      <label class="dc-detail-label">Default value</label>
      ${renderDefaultValueInput(field, uiState.readOnly, !!fieldError, errorId, emitUpdate)}
    </div>
    ${fieldError ? html`<span class="dc-field-error" id=${errorId}>${fieldError}</span>` : nothing}
  `;
}

function renderDefaultValueInput(
  field: PrimitiveField,
  readOnly: boolean,
  hasError: boolean,
  errorId: string | undefined,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const errorClass = hasError ? 'dc-input-error' : '';
  const describedBy = hasError ? errorId : nothing;

  if (field.type === 'string' && field.enum && field.enum.length > 0) {
    return renderAllowedDefaultSelect(
      field.enum,
      field.default,
      readOnly,
      errorClass,
      describedBy,
      emitUpdate,
    );
  }

  switch (field.type) {
    case 'boolean': {
      const current = field.default === undefined ? '' : String(field.default);
      return html`
        <select
          class="ep-select dc-detail-select ${errorClass}"
          data-testid="dc-default-value-input"
          .value=${current}
          ?disabled=${readOnly}
          aria-describedby=${describedBy}
          @change=${(e: Event) => {
            const val = (e.target as HTMLSelectElement).value;
            emitUpdate({ default: val === '' ? undefined : val === 'true' });
          }}
        >
          <option value="" ?selected=${current === ''}>None</option>
          <option value="true" ?selected=${current === 'true'}>True</option>
          <option value="false" ?selected=${current === 'false'}>False</option>
        </select>
      `;
    }
    case 'number':
    case 'integer': {
      const value = typeof field.default === 'number' ? field.default : undefined;
      return html`
        <input
          type="number"
          class="ep-input dc-detail-input ${errorClass}"
          data-testid="dc-default-value-input"
          step=${field.type === 'integer' ? '1' : 'any'}
          .value=${value !== undefined ? String(value) : ''}
          placeholder="—"
          ?disabled=${readOnly}
          aria-describedby=${describedBy}
          @change=${(e: Event) => {
            const val = (e.target as HTMLInputElement).value;
            emitUpdate({ default: val === '' ? undefined : Number(val) });
          }}
        />
      `;
    }
    case 'date': {
      const value = typeof field.default === 'string' ? field.default : '';
      return html`
        <input
          type="date"
          class="ep-input dc-detail-input ${errorClass}"
          data-testid="dc-default-value-input"
          .value=${value}
          ?disabled=${readOnly}
          aria-describedby=${describedBy}
          @change=${(e: Event) => {
            const val = (e.target as HTMLInputElement).value;
            emitUpdate({ default: val === '' ? undefined : val });
          }}
        />
      `;
    }
    case 'datetime': {
      const value = typeof field.default === 'string' ? field.default : '';
      return html`
        <input
          type="datetime-local"
          class="ep-input dc-detail-input ${errorClass}"
          data-testid="dc-default-value-input"
          .value=${value}
          ?disabled=${readOnly}
          aria-describedby=${describedBy}
          @change=${(e: Event) => {
            const val = (e.target as HTMLInputElement).value;
            emitUpdate({ default: val === '' ? undefined : val });
          }}
        />
      `;
    }
    default: {
      const value = typeof field.default === 'string' ? field.default : '';
      return html`
        <input
          type="text"
          class="ep-input dc-detail-input ${errorClass}"
          data-testid="dc-default-value-input"
          .value=${value}
          placeholder="—"
          ?disabled=${readOnly}
          aria-describedby=${describedBy}
          @change=${(e: Event) => {
            const val = (e.target as HTMLInputElement).value;
            emitUpdate({ default: val === '' ? undefined : (val as JsonValue) });
          }}
        />
      `;
    }
  }
}

/**
 * The default of a field with allowed values, chosen from them. A default that
 * is not allowed stays visible, marked, next to the error that reports it.
 */
function renderAllowedDefaultSelect(
  allowed: readonly string[],
  current: JsonValue | undefined,
  readOnly: boolean,
  errorClass: string,
  describedBy: string | typeof nothing | undefined,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const stray = typeof current === 'string' && current !== '' && !allowed.includes(current);
  return html`
    <select
      class="ep-select dc-detail-select ${errorClass}"
      data-testid="dc-default-value-input"
      ?disabled=${readOnly}
      aria-describedby=${describedBy ?? nothing}
      @change=${(e: Event) => {
        const val = (e.target as HTMLSelectElement).value;
        emitUpdate({ default: val === '' ? undefined : val });
      }}
    >
      <option value="">None</option>
      ${allowed.map((value) => html`<option value=${value}>${value}</option>`)}
      ${stray ? html`<option value=${current}>${current} (not allowed)</option>` : nothing}
      ${selectValue(typeof current === 'string' ? current : '')}
    </select>
  `;
}

// =============================================================================
// Type-specific constraints
// =============================================================================

function renderTypeConstraints(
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
        class="ep-input dc-detail-input dc-detail-input-code"
        id="dc-detail-pattern"
        data-testid="dc-pattern-input"
        .value=${field.pattern ?? ''}
        placeholder="Regular expression"
        title="Checked by the server when an example is saved"
        ?disabled=${uiState.readOnly}
        @change=${(e: Event) => {
          const value = (e.target as HTMLInputElement).value;
          emitUpdate({ pattern: value === '' ? undefined : value });
        }}
      />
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
function renderKeptKeywords(field: SchemaField): unknown {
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

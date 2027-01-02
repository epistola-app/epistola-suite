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
  JsonObject,
  JsonValue,
  BindingCandidate,
  OfferableText,
  TextCatalog,
  PrimitiveField,
  SchemaField,
  SchemaFieldType,
  SchemaFieldUpdate,
  VisualSchema,
} from '../types.js';
import type { SchemaCommand } from '../schema/commands.js';
import { isValidFieldName } from '../schema/conversion.js';
import {
  type FieldLocation,
  fieldTargetLabel,
  findFieldLocation,
  isSiblingFieldName,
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
import { renderKeptKeywords, renderTypeConstraints } from './FieldConstraints.js';
import { allowsValueRoot, type RootTypes, VALUE_FIELD_ID } from '../schema/value-root.js';
import type { DataTypeChoice, DataTypeResolver } from '../data-types.js';

export interface SchemaUiState {
  /** Client-computed schema-field constraint errors, keyed by field id. */
  fieldErrors: Map<string, string>;
  canUndo: boolean;
  canRedo: boolean;
  selectedFieldId: string | null;
  readOnly: boolean;
  jsonPanelOpen: boolean;
  /** What the schema's root may be; a choice of root type shows when that is more than an object. */
  rootTypes?: RootTypes;
  /** The root is a value, held by the one field {@link VALUE_FIELD_ID}, which cannot go or be renamed. */
  valueRoot?: boolean;
  /** How the text names what holds the schema, such as "data contract" or "data type". */
  subject?: string;
  /** The data types the schema can name and that its references are read in (ADR 0061 section 5). */
  dataTypes?: DataTypeResolver;
  /** Whether rich text with fields (standard texts, alpha) is offered as a field type. */
  textFields?: boolean;
  /** The catalog's standard texts, for choosing what a rich-text field offers; absent, that is typed. */
  texts?: OfferableText[];
  /** The catalogs a source can name, the template's own first; given with {@link texts}. */
  textCatalogs?: TextCatalog[];
  /** Where a field's roles may be bound: the objects of a data type it can reach, by field id. */
  bindingCandidates?: (fieldId: string) => BindingCandidate[];
}

/** A type select's value for a data type: the prefix, then its reference. */
const DATA_TYPE_OPTION = 'dataType:';

/** What a field's row and panel call the data type [ref] names: its name, or the reference. */
export function dataTypeLabel(dataTypes: DataTypeResolver | undefined, ref: string): string {
  return dataTypes?.describe(ref)?.name ?? ref;
}

/**
 * The data types a type select offers, under one heading: those the schema can name, and [current]
 * when it names one not reached, so the select shows what the field is.
 */
function renderDataTypeOptions(
  dataTypes: DataTypeResolver | undefined,
  current: string | undefined,
): unknown {
  const choices: DataTypeChoice[] = dataTypes?.choices() ?? [];
  const missing = current !== undefined && !choices.some((c) => c.reference === current);
  if (choices.length === 0 && !missing) return nothing;
  return html`
    <optgroup label="Data types">
      ${choices.map(
        (choice) => html`
          <option
            value=${DATA_TYPE_OPTION + choice.reference}
            ?selected=${current === choice.reference}
          >
            ${choice.catalogName ? `${choice.name} (${choice.catalogName})` : choice.name}
          </option>
        `,
      )}
      ${
        missing
          ? html`<option value=${DATA_TYPE_OPTION + current} selected>${current}</option>`
          : nothing
      }
    </optgroup>
  `;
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
  /** Make the root an object's fields, or a value of the type. */
  onChangeRootType?: (type: SchemaFieldType) => void;
  /** Base the schema on the data type [ref], or on none. */
  onChangeBasedOn?: (ref: string | null) => void;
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
  const subject = uiState.subject ?? 'data contract';
  // A data type that rejects the fields it does not name leaves no room for fields of the schema's own.
  const closedBase =
    visualSchema.basedOn !== undefined &&
    (uiState.dataTypes?.isClosed(visualSchema.basedOn) ?? false);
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
        ${renderRootTypeSelect(visualSchema, uiState, callbacks)}
        ${
          uiState.valueRoot
            ? nothing
            : html`<button
                class="ep-btn ep-btn-outline ep-btn-sm dc-add-field-btn"
                @click=${() => callbacks.onAddField(null)}
                ?disabled=${uiState.readOnly || closedBase}
                aria-label="Add field to ${subject}"
              >
                + Add field to ${subject}
              </button>`
        }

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

      ${renderBasedOn(visualSchema, uiState, callbacks, closedBase)}

      <!-- Two-panel layout -->
      ${
        hasFields
          ? html`
              <div class="dc-schema-layout">
                ${renderFieldList(fields, uiState, callbacks, expandedFields)}
                ${renderDetailPanel(selectedField, fields, visualSchema.basedOn, uiState, callbacks)}
              </div>
            `
          : visualSchema.basedOn !== undefined
            ? closedBase
              ? nothing
              : html`<div class="dc-empty-state">
                  No fields of its own: the data type's fields are the ${subject}'s. Use Add field
                  to ${subject} above to add more beside them.
                </div>`
            : html`<div class="dc-empty-state">
                No fields defined yet. Use Add field to ${subject} above.
              </div>`
      }
    </section>
  `;
}

/**
 * The data type the schema is based on (ADR 0061 section 5): a choice of the object data types it can
 * name, and the chosen one's fields, read-only with a link to it. Shown where the root holds fields
 * and there is a data type to choose, or one is chosen.
 */
function renderBasedOn(
  visualSchema: VisualSchema,
  uiState: SchemaUiState,
  callbacks: SchemaSectionCallbacks,
  closedBase: boolean,
): unknown {
  const dataTypes = uiState.dataTypes;
  const current = visualSchema.basedOn;
  if (uiState.valueRoot) return nothing;
  const choices = (dataTypes?.choices() ?? []).filter((c) => dataTypes?.isObject(c.reference));
  if (choices.length === 0 && current === undefined) return nothing;
  const subject = uiState.subject ?? 'data contract';
  const hasOwnFields = visualSchema.fields.length > 0;
  const missing = current !== undefined && !choices.some((c) => c.reference === current);
  const currentName = current !== undefined ? (dataTypes?.describe(current)?.name ?? current) : '';
  return html`
    <div class="dc-based-on" data-testid="dc-based-on">
      <div class="dc-detail-row">
        <label class="dc-detail-label" for="dc-based-on-select">Based on</label>
        <select
          class="ep-select ep-select-sm"
          id="dc-based-on-select"
          data-testid="dc-based-on-select"
          ?disabled=${uiState.readOnly}
          @change=${(e: Event) => {
            const value = (e.target as HTMLSelectElement).value;
            callbacks.onChangeBasedOn?.(value === '' ? null : value);
          }}
        >
          <option value="" ?selected=${current === undefined}>No data type</option>
          ${choices.map((choice) => {
            // Its fields leave no room for the ones the schema already has of its own.
            const closed = hasOwnFields && (dataTypes?.isClosed(choice.reference) ?? false);
            return html`<option
              value=${choice.reference}
              ?selected=${current === choice.reference}
              ?disabled=${closed && current !== choice.reference}
              title=${closed ? `${choice.name} rejects fields it does not name` : ''}
            >
              ${choice.catalogName ? `${choice.name} (${choice.catalogName})` : choice.name}
            </option>`;
          })}
          ${missing ? html`<option value=${current} selected>${current}</option>` : nothing}
          ${selectValue(current ?? '')}
        </select>
      </div>
      ${current !== undefined ? renderDataTypeFieldsOf(current, dataTypes) : nothing}
      ${
        closedBase
          ? html`<p class="dc-tree-hint" data-testid="dc-based-on-closed">
              ${currentName} rejects fields it does not name, so the ${subject} cannot add fields of
              its own.
            </p>`
          : nothing
      }
    </div>
  `;
}

/**
 * The choice of what the root is — an object's fields, or a value of one of the other types the
 * rules allow — shown only when they allow more than an object.
 */
function renderRootTypeSelect(
  visualSchema: VisualSchema,
  uiState: SchemaUiState,
  callbacks: SchemaSectionCallbacks,
): unknown {
  const rootTypes = uiState.rootTypes;
  if (!rootTypes || !allowsValueRoot(rootTypes)) return nothing;
  const current: SchemaFieldType = uiState.valueRoot
    ? (visualSchema.fields[0]?.type ?? 'string')
    : 'object';
  return html`
    <label class="dc-detail-label" for="dc-root-type-select">Holds</label>
    <select
      class="ep-select ep-select-sm dc-root-type-select"
      id="dc-root-type-select"
      data-testid="dc-root-type-select"
      ?disabled=${uiState.readOnly}
      @change=${(e: Event) => {
        callbacks.onChangeRootType?.((e.target as HTMLSelectElement).value as SchemaFieldType);
      }}
    >
      ${rootTypes.map(
        (t) =>
          html`<option value=${t} ?selected=${current === t}>
            ${t === 'object' ? 'Fields' : FIELD_TYPE_LABELS[t]}
          </option>`,
      )}
      ${selectValue(current)}
    </select>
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
            (field) =>
              field.type === 'dataType'
                ? dataTypeLabel(uiState.dataTypes, field.ref)
                : FIELD_TYPE_LABELS[field.type],
          ),
        )}
      </div>
    </div>
  `;
}

// =============================================================================
// Right panel: detail form
// =============================================================================

/** Item-type select value for a list whose schema declares no `items`. */
const ANY_ITEM = '__any__';

function renderDetailPanel(
  location: FieldLocation | null,
  fields: readonly SchemaField[],
  basedOn: string | undefined,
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
  // The value root's field: its name, its being required and its being there are the root's.
  const isValueField = uiState.valueRoot === true && field.id === VALUE_FIELD_ID;
  const subject = uiState.subject ?? 'data contract';

  const emitUpdate = (updates: SchemaFieldUpdate) => {
    callbacks.onCommand({ type: 'updateField', fieldId: field.id, updates });
  };

  const canHaveNested = supportsNestedFields(field);
  const childTarget = canHaveNested ? fieldTargetLabel(fields, field.id, subject) : null;
  const siblingTarget = isValueField
    ? null
    : fieldTargetLabel(fields, location.parentFieldId, subject);

  // An object holds a field once: the data type's and the schema's own would share one value.
  const inheritedNames =
    location.parentFieldId === null && basedOn !== undefined
      ? (uiState.dataTypes?.fieldNames(basedOn) ?? [])
      : [];

  const commitName = (input: HTMLInputElement): void => {
    const value = input.value.trim();
    if (
      !value ||
      !isValidFieldName(value) ||
      isSiblingFieldName(location, value) ||
      (value !== field.name && inheritedNames.includes(value))
    ) {
      input.value = field.name;
      return;
    }
    if (value !== field.name) emitUpdate({ name: value });
  };

  return html`
    <div class="dc-detail-panel">
      <h4 class="dc-detail-title">${isValueField ? 'The value' : field.name}</h4>

      <div class="dc-detail-form">
        <!-- Name -->
        <div class="dc-detail-row" ?hidden=${isValueField}>
          <label class="dc-detail-label">Name</label>
          <input
            type="text"
            class="ep-input dc-detail-input"
            id="dc-schema-field-name-${field.id}"
            data-schema-field-name
            .value=${field.name}
            placeholder="Field name"
            title="Letters, digits, and underscores only. Must start with a letter or underscore, and differ from the other fields here."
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

        <!-- Type: a value root's is the root type's choice -->
        <div class="dc-detail-row" ?hidden=${isValueField}>
          <label class="dc-detail-label">Type</label>
          <select
            class="ep-select dc-detail-select"
            data-testid="dc-field-type-select"
            ?disabled=${uiState.readOnly}
            @change=${(e: Event) => {
              const value = (e.target as HTMLSelectElement).value;
              if (value.startsWith(DATA_TYPE_OPTION)) {
                emitUpdate({ type: 'dataType', ref: value.slice(DATA_TYPE_OPTION.length) });
                return;
              }
              const newType = value as SchemaFieldType;
              const updates: SchemaFieldUpdate = { type: newType };
              if (newType === 'array') {
                updates.arrayItemType = 'string';
              }
              emitUpdate(updates);
            }}
          >
            ${FIELD_TYPES.filter(
              (t) => t !== 'richTextFields' || uiState.textFields || field.type === t,
            ).map(
              (t) =>
                html`<option value=${t} ?selected=${field.type === t}>
                  ${FIELD_TYPE_LABELS[t]}
                </option>`,
            )}
            ${renderDataTypeOptions(
              uiState.dataTypes,
              field.type === 'dataType' ? field.ref : undefined,
            )}
            ${selectValue(field.type === 'dataType' ? DATA_TYPE_OPTION + field.ref : field.type)}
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
                      if (value.startsWith(DATA_TYPE_OPTION)) {
                        emitUpdate({
                          arrayItemType: 'dataType',
                          itemRef: value.slice(DATA_TYPE_OPTION.length),
                        });
                        return;
                      }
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
                    ${renderDataTypeOptions(
                      uiState.dataTypes,
                      field.arrayItemType === 'dataType' ? field.itemRef : undefined,
                    )}
                    ${selectValue(
                      field.itemsUnspecified
                        ? ANY_ITEM
                        : field.arrayItemType === 'dataType' && field.itemRef
                          ? DATA_TYPE_OPTION + field.itemRef
                          : field.arrayItemType,
                    )}
                  </select>
                </div>
              `
            : nothing
        }
        ${renderDataTypeFields(field, uiState.dataTypes)}

        <!-- Required -->
        <div class="dc-detail-row dc-detail-row-inline" ?hidden=${isValueField}>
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
            ${
              siblingTarget
                ? renderAddFieldAction(
                    location.parentFieldId,
                    siblingTarget,
                    !childTarget,
                    uiState.readOnly,
                    callbacks,
                  )
                : nothing
            }
          </div>

          <div class="dc-toolbar-spacer"></div>

          ${
            isValueField
              ? nothing
              : html`<button
                  class="dc-detail-delete-btn"
                  @click=${() => callbacks.onCommand({ type: 'deleteField', fieldId: field.id })}
                  ?disabled=${uiState.readOnly}
                >
                  Delete Field
                </button>`
          }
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
  if (
    field.type === 'array' ||
    field.type === 'object' ||
    field.type === 'dataType' ||
    !DEFAULT_VALUE_TYPES.has(field.type)
  ) {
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

/**
 * A data type field's fields, read-only, with a link to the data type, where they are edited
 * (ADR 0061 section 5); a list of data types shows its items'. Says so when the reference names no
 * data type the editor reached.
 */
function renderDataTypeFields(
  field: SchemaField,
  dataTypes: DataTypeResolver | undefined,
): unknown {
  const ref =
    field.type === 'dataType'
      ? field.ref
      : field.type === 'array' && field.arrayItemType === 'dataType'
        ? field.itemRef
        : undefined;
  if (ref === undefined) return nothing;
  return renderDataTypeFieldsOf(ref, dataTypes);
}

/** The fields of the data type [ref] names, read-only, with a link to it. */
function renderDataTypeFieldsOf(ref: string, dataTypes: DataTypeResolver | undefined): unknown {
  const choice = dataTypes?.describe(ref) ?? null;
  if (!dataTypes || !choice) {
    return html`<div class="dc-detail-row dc-data-type-missing" data-testid="dc-data-type-missing">
      <span class="dc-field-error"
        >${ref} names no data type of this catalog or of the catalogs it declares.</span
      >
    </div>`;
  }
  const resolved = dataTypes.resolveSchema({ $ref: ref } as unknown as JsonObject) as {
    properties?: Record<string, { type?: unknown; $ref?: unknown; title?: string }>;
    type?: unknown;
  };
  const properties = Object.entries(resolved.properties ?? {});
  return html`
    <div class="dc-detail-row dc-data-type-fields" data-testid="dc-data-type-fields">
      <span class="dc-detail-label">Fields of ${choice.name}</span>
      ${
        properties.length > 0
          ? html`<ul class="dc-data-type-field-list">
              ${properties.map(
                ([name, schema]) =>
                  html`<li>
                    <code>${name}</code>
                    <span class="dc-field-type-badge"
                      >${describeSchemaType(schema, dataTypes)}</span
                    >
                  </li>`,
              )}
            </ul>`
          : html`<span class="dc-tree-hint"
              >A ${describeSchemaType(resolved, dataTypes)} value.</span
            >`
      }
      <a class="dc-data-type-link" href=${choice.href} target="_blank" rel="noopener"
        >Open ${choice.name}</a
      >
    </div>
  `;
}

/** A short name for what a resolved schema holds, for the read-only list. */
function describeSchemaType(
  schema: { type?: unknown; $ref?: unknown },
  dataTypes: DataTypeResolver | undefined,
): string {
  if (typeof schema.$ref === 'string') return dataTypeLabel(dataTypes, schema.$ref);
  const type = Array.isArray(schema.type) ? schema.type.find((t) => t !== 'null') : schema.type;
  return typeof type === 'string' && type in FIELD_TYPE_LABELS
    ? FIELD_TYPE_LABELS[type as SchemaFieldType]
    : String(type ?? 'any');
}

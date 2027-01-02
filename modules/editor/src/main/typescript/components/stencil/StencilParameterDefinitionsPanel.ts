// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * StencilParameterDefinitionsPanel — author UI for declaring a stencil's
 * input parameters.
 *
 * Two-panel layout matching the schema editor:
 *   - Left: compact, clickable list of parameters (name + type badge).
 *   - Right: detail form for the selected parameter (name, type, list flag,
 *     required, description, default).
 *
 * Lives inside the parameter-definitions dialog opened from the stencil
 * inspector. Emits `parameter-schema-change` with a full JsonSchema; the
 * host (the inspector) drops it onto the stencil node's `parameterSchemaSnapshot`
 * prop, and `saveDraft` persists it via `PUT /draft`.
 *
 * V1 surfaces the scalar subset of the shared field-type registry
 * (`STENCIL_PARAM_TYPES` — string / number / integer / boolean / date /
 * date-time, and "list of <scalar>"). Type values, UI labels and the JSON
 * Schema mapping all come from `schema-editor/field-types.ts`, so the stencil
 * and schema editors stay in lockstep. The canonical storage stays JSON
 * Schema, so v2 can lift restrictions without a migration.
 *
 * A parameter this subset cannot express (an object, a list of objects, a data
 * type, a choice, a length limit; set over the API or by an import) is kept as
 * it is: only its name, description and required flag are edited here (#1639).
 */

import { LitElement, html, nothing } from 'lit';
import { customElement, property, state } from 'lit/decorators.js';
import type { JsonSchema, JsonSchemaProperty, JsonValue } from '../../schema-editor/types.js';
import {
  fieldTypeLabel,
  scalarFromJsonSchema,
  scalarToJsonSchema,
  STENCIL_PARAM_TYPES,
  type ScalarFieldType,
} from '../../schema-editor/field-types.js';
import { isObject } from '../../json-schema/schema-node.js';

interface ParamRow {
  /** Stable identifier so list selection survives renames. */
  id: string;
  name: string;
  type: ScalarFieldType;
  isList: boolean;
  required: boolean;
  description: string;
  defaultText: string;
  /** The parameter as it was, when the dialog cannot express it: everything but its description is kept. */
  kept?: JsonSchemaProperty;
}

const NAME_RE = /^[a-z][a-zA-Z0-9_]{0,63}$/;
const RESERVED = new Set(['params', 'item', 'sys', 'index']);

// Type values, labels and JSON Schema mapping all come from the shared
// field-type registry (the schema editor's full set; stencils use the
// scalar subset flagged `stencilParam`). A new shared data type is one entry
// there — both editors pick it up, with identical naming.
const TYPE_OPTIONS: Array<{ value: ScalarFieldType; label: string }> = STENCIL_PARAM_TYPES.map(
  (t) => ({ value: t.id as ScalarFieldType, label: t.label }),
);

@customElement('stencil-parameter-definitions-panel')
export class StencilParameterDefinitionsPanel extends LitElement {
  override createRenderRoot() {
    return this;
  }

  @property({ attribute: false }) schema?: JsonSchema;

  @state() private _rows: ParamRow[] = [];
  @state() private _errors: Record<string, string> = {};
  @state() private _selectedId: string | null = null;

  override connectedCallback(): void {
    super.connectedCallback();
    this._rows = parseSchemaToRows(this.schema);
    if (this._rows.length > 0 && this._selectedId == null) {
      this._selectedId = this._rows[0].id;
    }
  }

  override updated(changed: Map<string, unknown>): void {
    if (changed.has('schema')) {
      this._rows = parseSchemaToRows(this.schema);
      if (
        this._rows.length > 0 &&
        (this._selectedId == null || !this._rows.some((r) => r.id === this._selectedId))
      ) {
        this._selectedId = this._rows[0].id;
      }
    }
  }

  override render() {
    const selected = this._rows.find((r) => r.id === this._selectedId);
    return html`
      <div style="display:flex; flex-direction:column; gap: var(--ep-space-3);">
        <p style="font-size: var(--ep-text-xs); color: var(--ep-muted-foreground); margin: 0;">
          Define the parameters that consumers must bind when inserting this stencil. Each parameter
          becomes a variable available inside the stencil under the configured alias (default
          <code>params</code>).
        </p>
        <div
          style="font-size: var(--ep-text-xs); color: var(--ep-muted-foreground); background: var(--ep-muted, #f5f5f5); border-left: 3px solid var(--ep-warning, #d97706); padding: var(--ep-space-2) var(--ep-space-3); border-radius: var(--ep-radius);"
          role="note"
        >
          Schema changes only reach existing consumers when this draft is
          <strong>published</strong> and each consuming template <strong>upgrades</strong> the
          stencil. Until then, consumers continue to validate and render against the previously
          published schema.
        </div>

        <div style="display:flex; align-items:center; gap: var(--ep-space-2);">
          <button type="button" class="ep-btn ep-btn-outline ep-btn-sm" @click=${this._addRow}>
            + Add parameter
          </button>
          <span style="font-size: var(--ep-text-xs); color: var(--ep-muted-foreground);">
            ${this._rows.length} ${this._rows.length === 1 ? 'parameter' : 'parameters'}
          </span>
        </div>

        ${this._rows.length === 0 ? this._renderEmpty() : this._renderTwoPanel(selected)}
      </div>
    `;
  }

  private _renderEmpty() {
    return html`
      <div
        style="font-size: var(--ep-text-xs); color: var(--ep-muted-foreground); padding: var(--ep-space-6); border: 1px dashed var(--ep-border); border-radius: var(--ep-radius); text-align: center;"
      >
        No parameters defined. Add one to make a value (e.g. recipient name, page number)
        configurable per insertion.
      </div>
    `;
  }

  private _renderTwoPanel(selected: ParamRow | undefined) {
    return html`
      <div
        style="display:grid; grid-template-columns: 220px 1fr; gap: var(--ep-space-3); min-height: 280px;"
      >
        ${this._renderList()} ${this._renderDetail(selected)}
      </div>
    `;
  }

  private _renderList() {
    return html`
      <div
        style="border: 1px solid var(--ep-border); border-radius: var(--ep-radius); overflow: auto; max-height: 50vh;"
      >
        ${this._rows.map((row) => this._renderListItem(row))}
      </div>
    `;
  }

  private _renderListItem(row: ParamRow) {
    const isSelected = row.id === this._selectedId;
    const hasError = row.id in this._errors;
    const typeLabel = typeLabelOf(row);
    return html`
      <div
        @click=${() => this._select(row.id)}
        style=${`
          display:flex; align-items:center; gap: 8px; padding: 6px 10px; cursor: pointer;
          font-size: var(--ep-text-sm);
          background: ${isSelected ? 'var(--ep-accent, #eef2ff)' : 'transparent'};
          border-bottom: 1px solid var(--ep-border);
        `}
      >
        <span
          style=${`
            flex:1; min-width:0; overflow:hidden; text-overflow:ellipsis; white-space:nowrap;
            font-weight: ${isSelected ? '600' : '500'};
            color: ${hasError ? 'var(--ep-destructive, #dc2626)' : 'inherit'};
          `}
          >${row.name || '(unnamed)'}</span
        >
        <span
          style="font-size: var(--ep-text-xs); color: var(--ep-muted-foreground); padding: 1px 6px; background: var(--ep-muted, #f3f4f6); border-radius: 4px;"
          >${typeLabel}</span
        >
        ${
          row.required
            ? html`<span
                title="Required"
                style="width:6px; height:6px; border-radius:50%; background: var(--ep-destructive, #dc2626);"
              ></span>`
            : nothing
        }
      </div>
    `;
  }

  private _renderDetail(row: ParamRow | undefined) {
    if (!row) {
      return html`
        <div
          style="border: 1px solid var(--ep-border); border-radius: var(--ep-radius); padding: var(--ep-space-6); display:flex; align-items:center; justify-content:center; color: var(--ep-muted-foreground); font-size: var(--ep-text-sm);"
        >
          Select a parameter to edit
        </div>
      `;
    }
    const error = this._errors[row.id];
    return html`
      <div
        style="border: 1px solid var(--ep-border); border-radius: var(--ep-radius); padding: var(--ep-space-3); display: flex; flex-direction: column; gap: var(--ep-space-2); max-height: 50vh; overflow: auto;"
      >
        <div style="display: flex; align-items: center; justify-content: space-between;">
          <h4 style="margin: 0; font-size: var(--ep-text-sm); font-weight: 600;">
            ${row.name || '(unnamed)'}
          </h4>
          <button
            type="button"
            class="ep-btn ep-btn-outline ep-btn-destructive ep-btn-sm"
            style="color: var(--ep-destructive, #dc2626);"
            @click=${() => this._removeRow(row.id)}
          >
            Delete
          </button>
        </div>

        ${this._renderDetailRow(
          'Name',
          html`<input
            type="text"
            class="ep-input"
            style=${`width: 100%; ${error ? 'border-color: var(--ep-destructive, #dc2626);' : ''}`}
            .value=${row.name}
            @input=${(e: Event) =>
              this._updateRow(row.id, { name: (e.target as HTMLInputElement).value })}
            placeholder="recipientName"
          />`,
        )}
        ${
          row.kept
            ? html`<div class="stencil-hint" data-testid="parameter-type-kept">
                This parameter is a ${typeLabelOf(row)} with settings that cannot be changed in this
                dialog. They are kept as they are.
              </div>`
            : this._renderType(row)
        }
        ${this._renderInlineToggle(
          row.id,
          'Required',
          row.required,
          (checked) => this._updateRow(row.id, { required: checked }),
          'Consumers must bind this parameter (or set a default)',
        )}
        ${this._renderDetailRow(
          'Description',
          html`<textarea
            class="ep-input"
            style="width: 100%; min-height: 60px;"
            .value=${row.description}
            @input=${(e: Event) =>
              this._updateRow(row.id, { description: (e.target as HTMLTextAreaElement).value })}
            placeholder="What this parameter is for"
          ></textarea>`,
        )}
        ${row.kept ? nothing : this._renderDefault(row)}
        ${
          error
            ? html`<div
                style="font-size: var(--ep-text-xs); color: var(--ep-destructive, #dc2626);"
              >
                ${error}
              </div>`
            : nothing
        }
      </div>
    `;
  }

  private _renderType(row: ParamRow) {
    return html`${this._renderDetailRow(
      'Type',
      html`<select
        class="ep-input"
        style="width: 100%;"
        .value=${row.type}
        @change=${(e: Event) =>
          this._updateRow(row.id, {
            type: (e.target as HTMLSelectElement).value as ParamRow['type'],
          })}
      >
        ${TYPE_OPTIONS.map(
          (opt) =>
            html`<option value=${opt.value} ?selected=${row.type === opt.value}>
              ${opt.label}
            </option>`,
        )}
      </select>`,
    )}
    ${this._renderInlineToggle(
      row.id,
      'List of values',
      row.isList,
      (checked) => this._updateRow(row.id, { isList: checked }),
      'Wrap as `array<type>` so the parameter accepts a list',
    )}`;
  }

  private _renderDefault(row: ParamRow) {
    return this._renderDetailRow(
      row.isList ? 'Default (comma-separated)' : 'Default',
      html`<input
        type="text"
        class="ep-input"
        style="width: 100%;"
        .value=${row.defaultText}
        @input=${(e: Event) =>
          this._updateRow(row.id, { defaultText: (e.target as HTMLInputElement).value })}
        placeholder=${defaultPlaceholder(row)}
      />`,
    );
  }

  private _renderDetailRow(label: string, control: unknown) {
    return html`
      <div style="display: flex; flex-direction: column; gap: 4px;">
        <label style="font-size: var(--ep-text-xs); font-weight: 500;">${label}</label>
        ${control}
      </div>
    `;
  }

  private _renderInlineToggle(
    rowId: string,
    label: string,
    checked: boolean,
    onChange: (checked: boolean) => void,
    hint: string,
  ) {
    const id = `param-${rowId}-${label.replace(/\s+/g, '-').toLowerCase()}`;
    return html`
      <div style="display: flex; align-items: center; gap: var(--ep-space-2);">
        <input
          type="checkbox"
          id=${id}
          .checked=${checked}
          @change=${(e: Event) => onChange((e.target as HTMLInputElement).checked)}
        />
        <label for=${id} style="font-size: var(--ep-text-xs); cursor: pointer;">
          <span style="font-weight: 500;">${label}</span>
          <span style="color: var(--ep-muted-foreground); margin-left: 4px;">— ${hint}</span>
        </label>
      </div>
    `;
  }

  private _select(id: string) {
    this._selectedId = id;
  }

  private _addRow = () => {
    const id = makeRowId();
    const baseName = `param${this._rows.length + 1}`;
    this._rows = [
      ...this._rows,
      {
        id,
        name: baseName,
        type: 'string' as const,
        isList: false,
        required: false,
        description: '',
        defaultText: '',
      },
    ];
    this._selectedId = id;
    this._validateAndEmit();
  };

  private _removeRow(id: string) {
    const idx = this._rows.findIndex((r) => r.id === id);
    this._rows = this._rows.filter((r) => r.id !== id);
    if (this._selectedId === id) {
      // Pick a sensible neighbour to keep the user oriented.
      this._selectedId = this._rows[idx]?.id ?? this._rows[idx - 1]?.id ?? null;
    }
    this._validateAndEmit();
  }

  private _updateRow(id: string, patch: Partial<ParamRow>) {
    this._rows = this._rows.map((row) => (row.id === id ? { ...row, ...patch } : row));
    this._validateAndEmit();
  }

  private _validateAndEmit() {
    const errors: Record<string, string> = {};
    const seenNames = new Set<string>();
    for (const row of this._rows) {
      if (!NAME_RE.test(row.name)) {
        errors[row.id] = 'Name must match ^[a-z][a-zA-Z0-9_]{0,63}$';
        continue;
      }
      if (RESERVED.has(row.name)) {
        errors[row.id] = `Name '${row.name}' collides with a reserved scope`;
        continue;
      }
      if (seenNames.has(row.name)) {
        errors[row.id] = `Duplicate name '${row.name}'`;
        continue;
      }
      seenNames.add(row.name);
      const defaultError = row.kept ? null : invalidDefault(row);
      if (defaultError) errors[row.id] = defaultError;
    }
    this._errors = errors;

    if (Object.keys(errors).length > 0) {
      this.dispatchEvent(
        new CustomEvent('parameter-schema-validation', { detail: { valid: false } }),
      );
      return;
    }

    const schema = rowsToSchema(this._rows, this.schema);
    this.dispatchEvent(
      new CustomEvent('parameter-schema-change', {
        detail: { schema, valid: true },
        bubbles: true,
        composed: true,
      }),
    );
  }
}

function makeRowId(): string {
  return `p_${Math.random().toString(36).slice(2, 10)}`;
}

function parseSchemaToRows(schema: JsonSchema | undefined): ParamRow[] {
  if (!schema?.properties) return [];
  const required = new Set(schema.required ?? []);
  return Object.entries(schema.properties).map(([name, prop]) =>
    paramRowFromProp(name, prop, required.has(name)),
  );
}

function paramRowFromProp(name: string, prop: JsonSchemaProperty, isRequired: boolean): ParamRow {
  const isList = (Array.isArray(prop.type) ? prop.type[0] : prop.type) === 'array';
  const inner: JsonSchemaProperty | undefined = isList ? prop.items : prop;
  const innerType = (Array.isArray(inner?.type) ? inner?.type[0] : inner?.type) ?? 'string';
  // Resolve to a scalar type via the shared registry; what the dialog cannot
  // express falls to text and is kept as it is (below).
  const type: ScalarFieldType = scalarFromJsonSchema(innerType, inner?.format) ?? 'string';

  const defaultRaw = (prop as JsonSchemaProperty & { default?: unknown }).default;
  const defaultText = stringifyDefault(defaultRaw, isList);

  const row: ParamRow = {
    id: makeRowId(),
    name,
    type,
    isList,
    required: isRequired,
    description: prop.description ?? '',
    defaultText,
  };
  return sameSchema(rowToProperty(row), prop) ? row : { ...row, kept: prop };
}

/** Whether two schemas say the same, whatever the order of their keywords. */
function sameSchema(left: unknown, right: unknown): boolean {
  const ordered = (value: unknown): string =>
    JSON.stringify(value, (_key, v: unknown) =>
      isObject(v)
        ? Object.fromEntries(Object.entries(v).toSorted(([a], [b]) => (a < b ? -1 : 1)))
        : v,
    );
  return ordered(left) === ordered(right);
}

/** What the list calls a row's type; for one kept as it is, what its schema says. */
function typeLabelOf(row: ParamRow): string {
  if (!row.kept) return row.isList ? `${fieldTypeLabel(row.type)}[]` : fieldTypeLabel(row.type);
  const label = (prop: JsonSchemaProperty | undefined): string => {
    if (prop?.$ref) return prop.$ref.split('/').at(-1)!;
    const types = [prop?.type ?? 'value'].flat().filter((t) => t !== 'null');
    if (types.includes('array')) return `${label(prop?.items)}[]`;
    return types.join(' or ');
  };
  return label(row.kept);
}

/** The schema [rows] describe, beside whatever else [base] holds (`$defs`, a data type at its root). */
function rowsToSchema(rows: ParamRow[], base: JsonSchema | undefined): JsonSchema {
  const properties: Record<string, JsonSchemaProperty> = {};
  // A data type at the root brings parameters too; which of those are required is not edited here.
  const required = (base?.required ?? []).filter((name) => !(name in (base?.properties ?? {})));
  for (const row of rows) {
    properties[row.name] = rowToProperty(row);
    // The data type at the root may require a parameter of this name too.
    if (row.required && !required.includes(row.name)) required.push(row.name);
  }
  const schema: JsonSchema = { ...base, type: 'object', properties };
  delete schema.required;
  if (required.length > 0) schema.required = required;
  return schema;
}

function rowToProperty(row: ParamRow): JsonSchemaProperty {
  if (row.kept) {
    if (row.description === (row.kept.description ?? '')) return row.kept;
    const property = { ...row.kept };
    if (row.description) property.description = row.description;
    else delete property.description;
    return property;
  }
  const inner = innerProp(row);
  const base: JsonSchemaProperty = row.isList ? { type: 'array', items: inner } : inner;
  if (row.description) base.description = row.description;
  const def = parseDefault(row);
  if (def !== undefined) base.default = def;
  return base;
}

function innerProp(row: ParamRow): JsonSchemaProperty {
  return scalarToJsonSchema(row.type);
}

function parseDefault(row: ParamRow): JsonValue | undefined {
  const raw = row.defaultText.trim();
  if (!raw) return undefined;
  if (row.isList) {
    return raw.split(',').map((part) => parseScalar(part.trim(), row.type));
  }
  return parseScalar(raw, row.type);
}

/**
 * Why [row]'s default does not fit its type, or null when it does or is empty. Said before saving:
 * otherwise a number default was stored as text and refused by the server, and a yes/no or integer
 * default was quietly changed (#1545).
 */
function invalidDefault(row: ParamRow): string | null {
  const raw = row.defaultText.trim();
  if (!raw) return null;
  const parts = row.isList ? raw.split(',').map((part) => part.trim()) : [raw];
  const wrong = parts.find((part) => !fitsType(part, row.type));
  if (wrong === undefined) return null;
  return `Default '${wrong}' is not ${EXPECTED_DEFAULT[row.type]}`;
}

const EXPECTED_DEFAULT: Record<ParamRow['type'], string> = {
  string: 'text',
  number: 'a number',
  integer: 'a whole number',
  boolean: 'true or false',
  date: 'a date such as 2024-01-31',
  datetime: 'a date-time such as 2024-01-31T12:00:00Z',
};

function fitsType(raw: string, type: ParamRow['type']): boolean {
  switch (type) {
    case 'number':
      return raw !== '' && Number.isFinite(Number(raw));
    case 'integer':
      return /^-?\d+$/.test(raw);
    case 'boolean':
      return raw === 'true' || raw === 'false';
    case 'date': {
      if (!/^\d{4}-\d{2}-\d{2}$/.test(raw)) return false;
      const date = new Date(`${raw}T00:00:00Z`);
      return !Number.isNaN(date.getTime()) && date.toISOString().startsWith(raw);
    }
    case 'datetime':
      return /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(raw) && !Number.isNaN(Date.parse(raw));
    default:
      return true;
  }
}

function parseScalar(raw: string, type: ParamRow['type']): string | number | boolean {
  switch (type) {
    case 'number': {
      const n = Number(raw);
      return Number.isFinite(n) ? n : raw;
    }
    case 'integer': {
      const n = parseInt(raw, 10);
      return Number.isFinite(n) ? n : raw;
    }
    case 'boolean':
      return raw === 'true';
    default:
      return raw;
  }
}

function stringifyDefault(value: unknown, isList: boolean): string {
  if (value === undefined || value === null) return '';
  if (isList && Array.isArray(value)) return value.map(String).join(', ');
  if (typeof value === 'object') return JSON.stringify(value);
  return String(value);
}

function defaultPlaceholder(row: ParamRow): string {
  switch (row.type) {
    case 'number':
    case 'integer':
      return row.isList ? '1, 2, 3' : '0';
    case 'boolean':
      return row.isList ? 'true, false' : 'true';
    case 'date':
      return row.isList ? '2024-01-01, 2024-12-31' : '2024-01-01';
    case 'datetime':
      return '2024-01-01T12:00:00Z';
    default:
      return row.isList ? 'one, two, three' : '';
  }
}

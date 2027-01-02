// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * PresetItem — one preset of the catalog as this theme styles it: a row with a sample in its real
 * style, which opens to the properties it sets. Others are added one at a time, so a preset that sets
 * two properties shows two.
 */

import { html, nothing } from 'lit';
import { styleMap } from 'lit/directives/style-map.js';
import type { BlockStylePreset, StyleProperty } from '@epistola.app/epistola-catalog';
import { defaultStyleRegistry } from '../../engine/style-registry.js';
import { fontFamilyValueToSelectValue } from '../../engine/font-ref.js';
import { chooseFont } from '../../engine/font-catalog.js';
import {
  renderUnitInput,
  renderColorInput,
  renderSpacingInput,
  renderSelectInput,
  COMPOUND_STYLE_TYPES,
  type BorderValue,
} from '../../ui/inputs/style-inputs.js';
import '../../ui/inputs/BorderInput.js';
import { toStyleMap } from '../../ui/style-css.js';
import type { ThemeEditorState } from '../ThemeEditorState.js';
import {
  escapePointer,
  inheritedFrom,
  inheritedStyle,
  type InheritedValue,
} from '../inheritance.js';
import { renderInheritedHint } from './InheritedHint.js';
import { isPresetKey, type PresetRow } from '../presets.js';

/** Styles that place or size a block, which would only push the sample out of its row. */
const NOT_IN_SAMPLE = /^(margin|width|minHeight|keep|listItemSpacing)/;

/** Node types available for applicableTo multi-select. */
const NODE_TYPES = [
  { label: 'Text', value: 'text' },
  { label: 'Container', value: 'container' },
  { label: 'Columns', value: 'columns' },
  { label: 'Table', value: 'table' },
  { label: 'Conditional', value: 'conditional' },
  { label: 'Loop', value: 'loop' },
];

export interface PresetActions {
  readOnly: boolean;
  /** Its removal waits for a yes. */
  removing: boolean;
  /** Gives it a style of this theme's own. */
  style: () => void;
  /** Adds it to the catalog's list. */
  declare?: () => void;
  askRemove: () => void;
  cancelRemove: () => void;
  remove: () => void;
  openProperty: (key: string) => void;
}

export function renderPresetItem(
  state: ThemeEditorState,
  row: PresetRow,
  actions: PresetActions,
): unknown {
  if (row.status !== 'styled') return renderNotStyledHere(state, row, actions);
  return html`
    <details class="theme-preset-card" data-preset-key=${row.key}>
      <summary class="theme-preset-header">
        <span class="theme-preset-toggle" aria-hidden="true">
          <svg
            xmlns="http://www.w3.org/2000/svg"
            width="16"
            height="16"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2"
            stroke-linecap="round"
            stroke-linejoin="round"
          >
            <path d="m6 9 6 6 6-6" />
          </svg>
        </span>
        ${renderName(row)} ${renderSample(state, row.key)}
        <span class="theme-preset-status">${usedIn(row)}</span>
      </summary>
      ${renderPresetBody(state, row, actions)}
    </details>
  `;
}

/** A preset without a style of this theme's own: inherited, or shown with the document's styles only. */
function renderNotStyledHere(
  state: ThemeEditorState,
  row: PresetRow,
  actions: PresetActions,
): unknown {
  const inherited = row.status === 'inherited';
  const from = inheritedFrom(state.resolved, `/blockStylePresets/${escapePointer(row.key)}/label`);
  return html`
    <div
      class="theme-preset-row"
      data-preset-key=${row.key}
      data-inherited-preset=${inherited ? row.key : nothing}
    >
      ${renderName(row)}
      ${inherited ? renderSample(state, row.key) : html`<span class="theme-preset-sample-cell"></span>`}
      <span class="theme-preset-status">
        ${inherited ? html`Inherited from ${from}` : 'Not styled yet'}
      </span>
      ${
        actions.readOnly
          ? nothing
          : html`<button
              type="button"
              class="ep-btn ep-btn-outline ep-btn-sm"
              aria-label="${inherited ? `Change preset ${row.name} in this theme` : `Style preset ${row.name}`}"
              @click=${actions.style}
            >
              ${inherited ? 'Change here' : 'Style it'}
            </button>`
      }
    </div>
  `;
}

function renderName(row: PresetRow): unknown {
  return html`
    <span class="theme-preset-name" title=${row.description ?? nothing}>
      ${row.name}
      ${row.catalog ? html`<span class="theme-preset-key">from ${row.catalog}</span>` : nothing}
      ${row.declared ? nothing : html`<span class="theme-preset-key">not in the catalog</span>`}
    </span>
  `;
}

function renderSample(state: ThemeEditorState, name: string): unknown {
  const styles = Object.fromEntries(
    Object.entries(state.presetSample(name)).filter(([key]) => !NOT_IN_SAMPLE.test(key)),
  );
  return html`
    <span class="theme-preset-sample-cell" aria-hidden="true">
      <span class="theme-preset-sample" style=${styleMap(toStyleMap(styles, state.spacingUnit))}
        >Sample text</span
      >
    </span>
  `;
}

function usedIn(row: PresetRow): string {
  if (row.users.length === 0) return 'Not used';
  return row.users.length === 1 ? 'Used in 1 place' : `Used in ${row.users.length} places`;
}

/** The templates and stencils that use it, each with its catalog when another one than this uses it. */
function userNames(row: PresetRow): string {
  const catalogs = new Set(row.users.map((user) => user.catalogKey));
  return row.users
    .map((user) => (catalogs.size > 1 ? `${user.name} (${user.catalogKey})` : user.name))
    .join(', ');
}

function renderPresetBody(
  state: ThemeEditorState,
  row: PresetRow,
  actions: PresetActions,
): unknown {
  const name = row.key;
  const preset = state.theme.blockStylePresets[name]!;
  const { readOnly } = actions;
  const styles = (preset.styles ?? {}) as Record<string, unknown>;
  const pointer = `/blockStylePresets/${escapePointer(name)}`;
  const resolved = state.resolved?.theme.blockStylePresets?.[name];
  const inherits = state.bases.length > 0;
  const shown = defaultStyleRegistry.groups
    .map((group) => ({
      ...group,
      properties: group.properties.filter((prop) => state.presetShows(name, prop.key)),
    }))
    .filter((group) => group.properties.length > 0);

  return html`
    <div class="theme-preset-body">
      ${row.declared ? nothing : renderNotDeclared(state, row, preset, actions)}
      ${
        shown.length === 0
          ? html`<p class="theme-preset-hint">Nothing set yet. Add a property to start.</p>`
          : html`
              <div class="theme-preset-style-grid">
                ${shown.map(
                  (group) => html`
                    <div class="inspector-style-group theme-preset-style-group">
                      <div class="inspector-style-group-label">${group.label}</div>
                      ${group.properties.map((prop) => {
                        const compound = COMPOUND_STYLE_TYPES[prop.type];
                        const isBorder = prop.type === 'border';
                        const value = isBorder
                          ? state.presetBorder(name)
                          : compound
                            ? compound.read(prop.key, styles)
                            : styles[prop.key];
                        return renderPresetStyleProperty(
                          prop,
                          value,
                          (v) =>
                            isBorder
                              ? state.updatePresetBorder(name, v as BorderValue)
                              : state.updatePresetStyle(name, prop.key, v, prop.type),
                          `preset-${name}-style-${prop.key}`,
                          state.spacingUnit,
                          inheritedStyle(
                            state.resolved,
                            `${pointer}/styles`,
                            resolved?.styles,
                            styles,
                            prop.key,
                          ),
                          readOnly,
                          inherits,
                          state.presetSets(name, prop.key)
                            ? () => state.clearPresetProperty(name, prop.key)
                            : undefined,
                        );
                      })}
                    </div>
                  `,
                )}
              </div>
            `
      }
      ${readOnly ? nothing : renderAddProperty(state, name, actions)}
      ${renderApplicableTo(state, name, preset, readOnly)}
      ${row.users.length > 0 ? html`<p class="theme-preset-hint">Used in ${userNames(row)}.</p>` : nothing}
      ${readOnly ? nothing : renderRemove(row, actions)}
    </div>
  `;
}

/** A preset only this theme has: what that means, and how to give it to the whole catalog. */
function renderNotDeclared(
  state: ThemeEditorState,
  row: PresetRow,
  preset: BlockStylePreset,
  actions: PresetActions,
): unknown {
  const canDeclare = isPresetKey(row.key);
  return html`
    <div class="theme-preset-notice">
      <p>
        This preset is only in this
        theme${state.catalogHasPresets ? ', so templates cannot pick it' : ''}.
        ${
          canDeclare
            ? 'Add it to the catalog to use it everywhere.'
            : row.users.length > 0
              ? `Its key "${row.key}" cannot be used in a catalog: first choose another preset, or none, for the blocks that use it, then make a new preset.`
              : `Its key "${row.key}" cannot be used in a catalog: make a new preset instead.`
        }
      </p>
      ${
        canDeclare && actions.declare && !actions.readOnly
          ? html`<button
              type="button"
              class="ep-btn ep-btn-outline ep-btn-sm"
              @click=${actions.declare}
            >
              Add to catalog
            </button>`
          : nothing
      }
    </div>
    <div class="inspector-field">
      <label class="inspector-field-label" for="preset-label-${row.key}">Name</label>
      <input
        type="text"
        id="preset-label-${row.key}"
        class="ep-input theme-preset-label-input"
        .value=${preset.label}
        ?disabled=${actions.readOnly}
        @change=${(e: Event) =>
          state.updatePresetLabel(row.key, (e.target as HTMLInputElement).value)}
      />
    </div>
  `;
}

function renderAddProperty(state: ThemeEditorState, name: string, actions: PresetActions): unknown {
  const groups = defaultStyleRegistry.groups
    .map((group) => ({
      label: group.label,
      properties: group.properties.filter((prop) => !state.presetShows(name, prop.key)),
    }))
    .filter((group) => group.properties.length > 0);
  if (groups.length === 0) return nothing;
  return html`
    <select
      class="ep-select theme-preset-add-property"
      aria-label="Add property"
      @change=${(e: Event) => {
        const select = e.target as HTMLSelectElement;
        const key = select.value;
        select.value = '';
        if (key) actions.openProperty(key);
      }}
    >
      <option value="">Add property…</option>
      ${groups.map(
        (group) => html`
          <optgroup label=${group.label}>
            ${group.properties.map((prop) => html`<option value=${prop.key}>${prop.label}</option>`)}
          </optgroup>
        `,
      )}
    </select>
  `;
}

function renderApplicableTo(
  state: ThemeEditorState,
  name: string,
  preset: BlockStylePreset,
  readOnly: boolean,
): unknown {
  const applicableTo = preset.applicableTo ?? [];
  const inherited = state.resolved?.theme.blockStylePresets?.[name]?.applicableTo;
  const from = inheritedFrom(
    state.resolved,
    `/blockStylePresets/${escapePointer(name)}/applicableTo`,
  );
  return html`
    <div class="inspector-field theme-preset-types">
      <span class="inspector-field-label">Offer it only for</span>
      <div class="theme-preset-applicable-to">
        ${NODE_TYPES.map(
          (type) => html`
            <label class="theme-preset-checkbox-label">
              <input
                type="checkbox"
                id="preset-${name}-${type.value}"
                .checked=${applicableTo.includes(type.value)}
                ?disabled=${readOnly}
                @change=${(e: Event) => {
                  const checked = (e.target as HTMLInputElement).checked;
                  const others = applicableTo.filter((t) => t !== type.value);
                  state.updatePresetApplicableTo(name, checked ? [...others, type.value] : others);
                }}
              />
              ${type.label}
            </label>
          `,
        )}
      </div>
      <span class="theme-preset-hint">
        ${
          from && inherited?.length
            ? `None checked: as ${from} has it (${inherited.join(', ')}).`
            : 'None checked: every block.'
        }
      </span>
    </div>
  `;
}

function renderRemove(row: PresetRow, actions: PresetActions): unknown {
  if (!actions.removing) {
    return html`
      <button type="button" class="theme-preset-remove" @click=${actions.askRemove}>
        Remove from this theme
      </button>
    `;
  }
  return html`
    <div class="theme-preset-notice" role="alert">
      <p>
        Remove the style of "${row.name}" from this theme?
        ${row.users.length > 0 ? `Used in ${userNames(row)}: with this theme, those blocks lose this style.` : 'No block uses it.'}
      </p>
      <button
        type="button"
        class="ep-btn ep-btn-destructive ep-btn-sm theme-preset-remove-confirm"
        @click=${actions.remove}
      >
        Remove
      </button>
      <button type="button" class="ep-btn ep-btn-outline ep-btn-sm" @click=${actions.cancelRemove}>
        Cancel
      </button>
    </div>
  `;
}

function renderPresetStyleProperty(
  prop: StyleProperty,
  value: unknown,
  onChange: (value: unknown) => void,
  inputId: string,
  spacingUnit: number,
  inherited: InheritedValue | undefined,
  readOnly: boolean,
  /** Whether the theme has bases, so that not setting a value differs from turning it off. */
  inherits: boolean,
  /** Drops its own value; absent when it has none. */
  clear?: () => void,
): unknown {
  return html`
    <div class="inspector-field" data-property=${prop.key}>
      <div class="theme-preset-field-heading">
        <label class="inspector-field-label" for=${inputId}>${prop.label}</label>
        ${
          clear && !readOnly
            ? html`<button
                type="button"
                class="theme-preset-clear"
                title="Remove ${prop.label}"
                aria-label="Remove ${prop.label}"
                @click=${clear}
              >
                ×
              </button>`
            : nothing
        }
      </div>
      ${renderPresetStyleInput(prop, value, onChange, inputId, spacingUnit, readOnly, inherits)}
      ${renderInheritedHint(inherited)}
    </div>
  `;
}

function renderPresetStyleInput(
  prop: StyleProperty,
  value: unknown,
  onChange: (value: unknown) => void,
  inputId: string,
  spacingUnit: number,
  readOnly = false,
  inherits = false,
): unknown {
  switch (prop.type) {
    case 'select':
      return renderSelectInput(
        prop.key === 'fontFamily' ? fontFamilyValueToSelectValue(value) : value,
        prop.options ?? [],
        (v, select) =>
          prop.key === 'fontFamily'
            ? chooseFont(v, onChange, select, String(fontFamilyValueToSelectValue(value) ?? ''))
            : onChange(v || undefined),
        inputId,
        readOnly,
      );
    case 'unit':
      return renderUnitInput(
        value,
        prop.units ?? ['px'],
        (v) => onChange(v),
        spacingUnit,
        inputId,
        readOnly,
      );
    case 'color':
      return renderColorInput(value, (v) => onChange(v || undefined), inputId, readOnly);
    case 'spacing':
      return renderSpacingInput(
        value,
        prop.units ?? ['px'],
        (v) => onChange(v),
        spacingUnit,
        inputId,
        readOnly,
      );
    case 'border':
      return html`
        <epistola-border-input
          .value=${value as BorderValue | undefined}
          .units=${prop.units ?? ['pt', 'sp']}
          .baseUnit=${spacingUnit}
          ?readOnly=${readOnly}
          @change=${(e: CustomEvent) => onChange(e.detail)}
        ></epistola-border-input>
      `;
    case 'boolean':
      // A checkbox has no third state for "not set here".
      if (inherits) {
        return renderSelectInput(
          value,
          [
            { label: 'Not set here', value: '' },
            { label: 'Yes', value: 'true' },
            { label: 'No', value: 'false' },
          ],
          (v) => onChange(v === '' ? undefined : v === 'true'),
          inputId,
          readOnly,
        );
      }
      return html`
        <label class="style-boolean-input">
          <input
            type="checkbox"
            id=${inputId}
            .checked=${value === true || value === 'true'}
            ?disabled=${readOnly}
            @change=${(e: Event) => onChange((e.target as HTMLInputElement).checked || undefined)}
          />
          ${prop.label}
        </label>
      `;
    default:
      return html`
        <input
          type="text"
          class="ep-input"
          id=${inputId}
          .value=${String(value ?? '')}
          ?disabled=${readOnly}
          @change=${(e: Event) => onChange((e.target as HTMLInputElement).value || undefined)}
        />
      `;
  }
}

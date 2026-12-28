// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * PresetItem — Single preset editing: name, label, applicableTo, style properties.
 *
 * Renders all style groups from the registry using the same input dispatch
 * pattern as the inspector. The preset uses native <details>/<summary>
 * for expand/collapse, providing built-in accessibility.
 */

import { html, nothing } from 'lit';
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
import type { ThemeEditorState } from '../ThemeEditorState.js';
import {
  escapePointer,
  inheritedFrom,
  inheritedStyle,
  type InheritedValue,
} from '../inheritance.js';
import { renderInheritedHint } from './InheritedHint.js';

const OWN_BORDER = ['border', 'borderTop', 'borderRight', 'borderBottom', 'borderLeft'];

/** Node types available for applicableTo multi-select. */
const NODE_TYPES = [
  { label: 'Text', value: 'text' },
  { label: 'Container', value: 'container' },
  { label: 'Columns', value: 'columns' },
  { label: 'Table', value: 'table' },
  { label: 'Conditional', value: 'conditional' },
  { label: 'Loop', value: 'loop' },
];

export function renderPresetItem(
  state: ThemeEditorState,
  name: string,
  preset: BlockStylePreset,
  onRemove: () => void,
  readOnly = false,
): unknown {
  return html`
    <details class="theme-preset-card" data-preset-key=${name}>
      <summary class="theme-preset-header" aria-label="${preset.label || name}">
        <span class="theme-preset-toggle" aria-hidden="true">
          <svg
            xmlns="http://www.w3.org/2000/svg"
            width="24"
            height="24"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2"
            stroke-linecap="round"
            stroke-linejoin="round"
            class="lucide lucide-chevron-down-icon lucide-chevron-down"
          >
            <path d="m6 9 6 6 6-6" />
          </svg>
        </span>
        <span class="theme-preset-name">${preset.label || name}</span>
        <span class="theme-preset-key">${name}</span>
        <button
          class="theme-preset-remove"
          title="Remove preset"
          aria-label="Remove preset ${preset.label || name}"
          ?disabled=${readOnly}
          @click=${(e: Event) => {
            e.stopPropagation();
            onRemove();
          }}
        >
          Remove
        </button>
      </summary>
      ${renderPresetBody(state, name, preset, readOnly)}
    </details>
  `;
}

function renderPresetBody(
  state: ThemeEditorState,
  name: string,
  preset: BlockStylePreset,
  readOnly = false,
): unknown {
  const styles = (preset.styles ?? {}) as Record<string, unknown>;
  const applicableTo = preset.applicableTo ?? [];
  const pointer = `/blockStylePresets/${escapePointer(name)}`;
  const resolved = state.resolved?.theme.blockStylePresets?.[name];
  const inherits = state.bases.length > 0;
  const typesFrom = inheritedFrom(state.resolved, `${pointer}/applicableTo`);

  return html`
    <div class="theme-preset-body">
      <div class="theme-preset-meta-grid">
        <!-- Name (key) -->
        <div class="inspector-field">
          <label class="inspector-field-label" for="preset-key-${name}">Key (ID)</label>
          <input
            type="text"
            id="preset-key-${name}"
            class="ep-input mono"
            .value=${name}
            ?disabled=${readOnly}
            @change=${(e: Event) => {
              const newName = (e.target as HTMLInputElement).value.trim();
              if (newName && newName !== name) {
                state.renamePreset(name, newName);
              }
            }}
          />
        </div>

        <!-- Label -->
        <div class="inspector-field">
          <label class="inspector-field-label" for="preset-label-${name}">Label</label>
          <input
            type="text"
            id="preset-label-${name}"
            class="ep-input theme-preset-label-input"
            .value=${preset.label}
            ?disabled=${readOnly}
            @change=${(e: Event) =>
              state.updatePresetLabel(name, (e.target as HTMLInputElement).value)}
          />
        </div>
      </div>

      <!-- Applicable To -->
      <div class="inspector-field">
        <span class="inspector-field-label">Applicable To</span>
        <div class="theme-preset-applicable-to">
          ${NODE_TYPES.map(
            (nt) => html`
              <label class="theme-preset-checkbox-label">
                <input
                  type="checkbox"
                  id="preset-${name}-${nt.value}"
                  .checked=${applicableTo.includes(nt.value)}
                  ?disabled=${readOnly}
                  @change=${(e: Event) => {
                    const checked = (e.target as HTMLInputElement).checked;
                    const current = preset.applicableTo ?? [];
                    const updated = checked
                      ? [...current, nt.value]
                      : current.filter((t) => t !== nt.value);
                    state.updatePresetApplicableTo(name, updated);
                  }}
                />
                ${nt.label}
              </label>
            `,
          )}
        </div>
        <span class="theme-preset-hint">
          ${
            typesFrom && resolved?.applicableTo?.length
              ? `Leave all unchecked to inherit from ${typesFrom}: ${resolved.applicableTo.join(', ')}.`
              : 'Leave all unchecked to apply to all node types.'
          }
        </span>
      </div>

      <!-- Style properties -->
      <div class="theme-preset-style-grid">
        ${defaultStyleRegistry.groups.map(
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
                  isBorder && OWN_BORDER.some((key) => styles[key] != null)
                    ? () => state.clearPresetBorder(name)
                    : undefined,
                );
              })}
            </div>
          `,
        )}
      </div>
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
  readOnly = false,
  /** Whether the theme has bases, so that not setting a value differs from turning it off. */
  inherits = false,
  /** Drops its own value, for one whose input cannot be emptied. */
  clear?: () => void,
): unknown {
  return html`
    <div class="inspector-field">
      <label class="inspector-field-label" for=${inputId}>${prop.label}</label>
      ${renderPresetStyleInput(prop, value, onChange, inputId, spacingUnit, readOnly, inherits)}
      ${renderInheritedHint(inherited)}
      ${
        inherits && clear && !readOnly
          ? html`<button type="button" class="ep-btn ep-btn-outline ep-btn-sm" @click=${clear}>
              Use the inherited ${prop.label.toLowerCase()}
            </button>`
          : nothing
      }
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

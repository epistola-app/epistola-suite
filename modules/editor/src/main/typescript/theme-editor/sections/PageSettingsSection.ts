// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * PageSettingsSection — Page format, orientation, margins, background color.
 *
 * Reuses the same pattern as EpistolaInspector._renderPageSettings().
 */

import { html, nothing } from 'lit';
import { renderColorInput, DEFAULT_SPACING_UNIT } from '../../ui/inputs/style-inputs.js';
import type { ThemeEditorState } from '../ThemeEditorState.js';
import { inheritedFrom } from '../inheritance.js';
import { renderInheritedHint } from './InheritedHint.js';
import { pageFormatOptions } from '../../ui/page-format-options.js';

export function renderPageSettingsSection(state: ThemeEditorState, readOnly = false): unknown {
  const settings = state.theme.pageSettings;
  const pending = state.pageSettingsPending;
  const locked = readOnly || pending;
  const inherits = state.bases.length > 0;
  const inheritedSettings = settings ? undefined : state.inheritedPageSettings;
  const format = settings?.format ?? inheritedSettings?.format ?? 'A4';
  const orientation = settings?.orientation ?? inheritedSettings?.orientation ?? 'portrait';
  const resolved = state.resolved;
  const hint = (pointer: string, own: unknown, value: unknown) => {
    const from = own == null && value != null ? inheritedFrom(resolved, pointer) : undefined;
    return renderInheritedHint(from ? { from, text: String(value) } : undefined);
  };
  const resolvedSettings = resolved?.theme.pageSettings;
  // Inputs render only the values the theme actually overrides. Empty input
  // = nil = the consuming template/document falls back to the engine
  // default. The UI indicates an unset value, but does not display the
  // resolved engine default as the input placeholder.
  const themeMargins = settings?.margins;
  const backgroundColor =
    ((settings as Record<string, unknown> | undefined)?.backgroundColor as string | undefined) ??
    '';

  return html`
    <div class="theme-section theme-section-page">
      <h3 class="theme-section-label">Page Settings</h3>
      ${
        settings && inherits && !readOnly
          ? html`<button
              type="button"
              class="ep-btn ep-btn-outline ep-btn-sm"
              data-testid="theme-inherit-page-settings"
              @click=${() => state.clearPageSettings()}
            >
              Use the inherited page settings
            </button>`
          : nothing
      }
      ${
        pending
          ? html`<p class="theme-section-hint" role="status">
              You can change these once the inherited page settings are loaded, right after saving.
            </p>`
          : nothing
      }

      <div class="inspector-field">
        <label class="inspector-field-label" for="theme-page-format">Format</label>
        <select
          id="theme-page-format"
          class="ep-select"
          ?disabled=${locked}
          @change=${(e: Event) =>
            state.updatePageSetting('format', (e.target as HTMLSelectElement).value)}
        >
          ${pageFormatOptions(format).map(
            (o) => html`
              <option .value=${o.value} ?selected=${format === o.value}>${o.label}</option>
            `,
          )}
        </select>
        ${hint('/pageSettings/format', settings, format)}
      </div>

      <div class="inspector-field">
        <label class="inspector-field-label" for="theme-page-orientation">Orientation</label>
        <select
          id="theme-page-orientation"
          class="ep-select"
          ?disabled=${locked}
          @change=${(e: Event) =>
            state.updatePageSetting('orientation', (e.target as HTMLSelectElement).value)}
        >
          ${['portrait', 'landscape'].map(
            (o) => html`
              <option .value=${o} ?selected=${orientation === o}>
                ${o[0].toUpperCase() + o.slice(1)}
              </option>
            `,
          )}
        </select>
        ${hint('/pageSettings/orientation', settings, orientation)}
      </div>

      <div class="inspector-field">
        <label class="inspector-field-label" for="theme-page-margin-top">Margins (mm)</label>
        <div class="inspector-margins-grid">
          ${(['top', 'right', 'bottom', 'left'] as const).map((side) => {
            const themeValue = themeMargins?.[side];
            return html`
              <div class="inspector-margin-field">
                <span class="style-spacing-label">${side[0].toUpperCase()}</span>
                <input
                  type="number"
                  id=${`theme-page-margin-${side}`}
                  class="ep-input style-spacing-number"
                  min="0"
                  placeholder="—"
                  .value=${themeValue != null ? String(themeValue) : ''}
                  ?disabled=${locked}
                  @change=${(e: Event) => {
                    const input = e.target as HTMLInputElement;
                    const raw = input.value;
                    if (raw === '') {
                      state.updateMargin(side, undefined);
                      return;
                    }
                    const parsed = Number(raw);
                    const normalized = Number.isFinite(parsed) ? Math.max(0, parsed) : undefined;
                    input.value = normalized == null ? '' : String(normalized);
                    state.updateMargin(side, normalized);
                  }}
                />
              </div>
            `;
          })}
        </div>
        ${(['top', 'right', 'bottom', 'left'] as const).map((side) =>
          hint(
            `/pageSettings/margins/${side}`,
            themeMargins?.[side],
            resolvedSettings?.margins?.[side] == null
              ? undefined
              : `${side} ${resolvedSettings.margins[side]}`,
          ),
        )}
      </div>

      <div class="inspector-field">
        <label class="inspector-field-label" for="theme-page-background-color">
          Background Color
        </label>
        ${renderColorInput(
          backgroundColor,
          (value) => state.updatePageSetting('backgroundColor', value || undefined),
          'theme-page-background-color',
          locked,
        )}
        ${hint(
          '/pageSettings/backgroundColor',
          backgroundColor || undefined,
          (resolvedSettings as Record<string, unknown> | null | undefined)?.backgroundColor,
        )}
      </div>

      <div class="inspector-field">
        <label class="inspector-field-label" for="theme-spacing-unit">Spacing Unit (pt)</label>
        <p class="theme-section-hint">
          Base unit for the spacing scale. All sp values are multiples of this.
        </p>
        <input
          type="number"
          class="ep-input"
          id="theme-spacing-unit"
          min="1"
          max="16"
          step="0.5"
          placeholder=${String(state.spacingUnit)}
          .value=${String(state.theme.spacingUnit ?? (inherits ? '' : DEFAULT_SPACING_UNIT))}
          ?disabled=${readOnly}
          @change=${(e: Event) => {
            const raw = (e.target as HTMLInputElement).value;
            const val = parseFloat(raw);
            if (val >= 1 && val <= 16) {
              // With a base, the default is a value like any other: it can differ from the inherited one.
              const unset = val === DEFAULT_SPACING_UNIT && !inherits;
              state.updateSpacingUnit(unset ? null : val);
            } else if (raw === '' && inherits) {
              state.updateSpacingUnit(null);
            }
          }}
        />
        ${hint('/spacingUnit', state.theme.spacingUnit, state.inheritedSpacingUnit)}
      </div>
    </div>
  `;
}

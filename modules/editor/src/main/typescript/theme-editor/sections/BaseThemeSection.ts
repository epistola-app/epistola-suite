// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * BaseThemeSection — the theme this one is based on. What this theme does not set, it inherits.
 */

import { html, nothing } from 'lit';
import type { ThemeEditorState } from '../ThemeEditorState.js';

/** `catalogKey/key`; a theme of the same catalog has no catalog key. Neither part can hold a slash. */
const valueOf = (ref: { key: string; catalogKey?: string | null }) =>
  `${ref.catalogKey ?? ''}/${ref.key}`;

export function renderBaseThemeField(state: ThemeEditorState, readOnly = false): unknown {
  const base = state.theme.basedOn;
  const options = state.baseOptions;
  const current = base ? valueOf(base) : '';
  const known = !base || options.some((option) => valueOf(option) === current);

  return html`
    <div class="inspector-field">
      <label class="inspector-field-label" for="theme-based-on">Based on</label>
      ${
        options.length === 0 && !base
          ? html`<p class="theme-section-hint" id="theme-based-on">
              There is no other theme in this catalog or in the catalogs it depends on.
            </p>`
          : html`
              <select
                id="theme-based-on"
                class="ep-select"
                data-testid="theme-based-on"
                ?disabled=${readOnly}
                @change=${(e: Event) => {
                  const value = (e.target as HTMLSelectElement).value;
                  const [catalogKey, key] = value.split('/');
                  state.updateBasedOn(
                    value ? (catalogKey ? { key, catalogKey } : { key }) : undefined,
                  );
                }}
              >
                <option value="" ?selected=${!base}>No other theme</option>
                ${
                  known
                    ? nothing
                    : html`<option value=${current} selected>${base?.key} (not available)</option>`
                }
                ${options.map(
                  (option) => html`
                    <option value=${valueOf(option)} ?selected=${valueOf(option) === current}>
                      ${option.catalogKey ? `${option.name} (${option.catalogKey})` : option.name}
                    </option>
                  `,
                )}
              </select>
              <p class="theme-section-hint">
                What this theme does not set, it takes from the theme it is based on.
              </p>
            `
      }
      ${
        state.baseUnresolved
          ? html`<p class="theme-base-problem" role="alert">
              The theme this one is based on cannot be read, so nothing is inherited. Choose another
              one, or none.
            </p>`
          : nothing
      }
    </div>
  `;
}

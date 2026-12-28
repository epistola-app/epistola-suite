// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * BaseThemeSection — the themes this one inherits from, in order. What this theme does not set, it
 * takes from them.
 */

import { html, nothing } from 'lit';
import type { ThemeEditorState } from '../ThemeEditorState.js';
import { sameTheme, type BaseThemeRef } from '../inheritance.js';

/** `catalogKey/key`; a theme of the same catalog has no catalog key. Neither part can hold a slash. */
const valueOf = (ref: BaseThemeRef) => `${ref.catalogKey ?? ''}/${ref.key}`;

export function renderBaseThemeField(state: ThemeEditorState, readOnly = false): unknown {
  const bases = state.bases;
  const options = state.baseOptions.filter(
    (option) => !bases.some((base) => sameTheme(base, option)),
  );

  return html`
    <div class="inspector-field" data-testid="theme-inherits-from">
      <span class="inspector-field-label" id="theme-inherits-from-label">Inherits from</span>
      ${bases.length === 0 ? nothing : renderBases(state, readOnly)}
      ${readOnly || options.length === 0 ? nothing : renderAdd(state, options)}
      <p class="theme-section-hint">${hint(state, readOnly)}</p>
      ${
        state.baseUnresolved
          ? html`<p class="theme-base-problem" role="alert">
              A theme this one inherits from cannot be read, so nothing is inherited. Remove it, or
              choose another one.
            </p>`
          : nothing
      }
    </div>
  `;
}

function hint(state: ThemeEditorState, readOnly: boolean): string {
  if (state.bases.length > 1) {
    return 'What this theme does not set, it takes from these themes. A lower one wins over the ones above it.';
  }
  if (state.bases.length === 1) return 'What this theme does not set, it takes from this theme.';
  if (readOnly) return 'This theme inherits from no other theme.';
  return state.baseOptions.length === 0
    ? 'There is no other theme in this catalog or in the catalogs it depends on.'
    : 'What this theme does not set, it takes from the themes you add here.';
}

function renderBases(state: ThemeEditorState, readOnly: boolean): unknown {
  const bases = state.bases;
  return html`
    <ol class="theme-base-list" aria-labelledby="theme-inherits-from-label">
      ${bases.map((base, index) => {
        const name = nameOf(state, base);
        const button = (label: string, text: string, disabled: boolean, act: () => void) => html`
          <button
            type="button"
            class="ep-btn ep-btn-outline ep-btn-sm"
            aria-label=${label}
            title=${label}
            ?disabled=${disabled}
            @click=${act}
          >
            ${text}
          </button>
        `;
        return html`
          <li class="theme-base" data-base=${valueOf(base)}>
            <span class="theme-base-name">${name}</span>
            ${
              readOnly
                ? nothing
                : html`
                    ${
                      bases.length > 1
                        ? html`
                            ${button(`Move ${name} up`, '↑', index === 0, () => state.moveBase(index, -1))}
                            ${button(`Move ${name} down`, '↓', index === bases.length - 1, () => state.moveBase(index, 1))}
                          `
                        : nothing
                    }
                    ${button(`Remove ${name}`, 'Remove', false, () => state.removeBase(index))}
                  `
            }
          </li>
        `;
      })}
    </ol>
  `;
}

function renderAdd(state: ThemeEditorState, options: ThemeEditorState['baseOptions']): unknown {
  return html`
    <select
      class="ep-select"
      data-testid="theme-add-base"
      aria-label="Add a theme to inherit from"
      @change=${(e: Event) => {
        const select = e.target as HTMLSelectElement;
        const [catalogKey, key] = select.value.split('/');
        select.value = '';
        if (key) state.addBase(catalogKey ? { key, catalogKey } : { key });
      }}
    >
      <option value="" selected>Add a theme…</option>
      ${options.map(
        (option) => html`
          <option value=${valueOf(option)}>
            ${option.catalogKey ? `${option.name} (${option.catalogKey})` : option.name}
          </option>
        `,
      )}
    </select>
  `;
}

function nameOf(state: ThemeEditorState, base: BaseThemeRef): string {
  const option = state.baseOptions.find((candidate) => sameTheme(candidate, base));
  // A reader gets no options, and a theme that is gone is not among them.
  const name = option?.name ?? base.key;
  return base.catalogKey ? `${name} (${base.catalogKey})` : name;
}

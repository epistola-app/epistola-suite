// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The presets of the theme's catalog, each with how this theme makes it look. The catalog's list is
 * the one place where presets exist: a new one is added there, so every theme and template has it.
 */

import { LitElement, html, nothing } from 'lit';
import { customElement, property, state } from 'lit/decorators.js';
import type { ThemeEditorState } from '../ThemeEditorState.js';
import { presetKey, type DeclarePreset, type PresetRow } from '../presets.js';
import { renderPresetItem } from './PresetItem.js';

@customElement('epistola-theme-presets')
export class EpistolaThemePresets extends LitElement {
  override createRenderRoot() {
    return this;
  }

  // Changes inside, so every render of the theme editor renders this too.
  @property({ attribute: false, hasChanged: () => true }) themeState?: ThemeEditorState;
  @property({ attribute: false }) declarePreset?: DeclarePreset;
  @property({ attribute: false }) readOnly = false;

  @state() private _creating = false;
  @state() private _busy = false;
  @state() private _error = '';
  /** The preset whose removal waits for a yes. */
  @state() private _removing?: string;

  override render() {
    if (!this.themeState) return nothing;
    const rows = this.themeState.presetRows;
    return html`
      <div class="theme-section-heading">
        <div>
          <h3 class="theme-section-label">Block Style Presets</h3>
          <p class="theme-section-hint">
            Named styles for blocks. All themes of this catalog share the names; each theme decides
            how they look.
            ${
              !this.readOnly && !this.declarePreset
                ? 'Adding a preset changes the catalog, which takes the right to edit its templates.'
                : nothing
            }
          </p>
        </div>
        ${
          this.readOnly || !this.declarePreset || this._creating
            ? nothing
            : html`<button
                type="button"
                class="ep-btn ep-btn-outline ep-btn-sm theme-preset-add-btn"
                @click=${() => this._startCreating()}
              >
                New preset
              </button>`
        }
      </div>
      ${this._creating ? this._renderCreate() : nothing}
      ${this._error ? html`<p class="theme-preset-error" role="alert">${this._error}</p>` : nothing}
      <div class="theme-preset-list">
        ${
          rows.length === 0
            ? html`
                <div class="empty-state">
                  <div class="empty-state-title">No presets yet</div>
                  <div class="empty-state-description">
                    A preset such as "Heading" or "Callout" gives blocks the same style everywhere.
                  </div>
                </div>
              `
            : rows.map((row) => this._renderRow(row))
        }
      </div>
    `;
  }

  private _renderRow(row: PresetRow): unknown {
    return renderPresetItem(this.themeState!, row, {
      readOnly: this.readOnly,
      removing: this._removing === row.key,
      style: () => {
        this.themeState!.stylePreset(row.key, row.name);
        void this._open(row.key);
      },
      declare: this.declarePreset ? () => void this._declare(row.key, row.name) : undefined,
      askRemove: () => (this._removing = row.key),
      cancelRemove: () => (this._removing = undefined),
      remove: () => {
        this._removing = undefined;
        this.themeState!.removePreset(row.key);
      },
      openProperty: (key) => {
        this.themeState!.openPresetProperty(row.key, key);
        this.requestUpdate();
      },
    });
  }

  private _renderCreate(): unknown {
    return html`
      <form class="theme-preset-create" @submit=${(e: Event) => this._create(e)}>
        <label class="inspector-field-label" for="theme-preset-new-name">Name</label>
        <input
          type="text"
          id="theme-preset-new-name"
          class="ep-input"
          name="name"
          maxlength="100"
          required
          placeholder="For example: Callout"
        />
        <button type="submit" class="ep-btn ep-btn-primary ep-btn-sm" ?disabled=${this._busy}>
          Add
        </button>
        <button
          type="button"
          class="ep-btn ep-btn-outline ep-btn-sm"
          @click=${() => this._stopCreating()}
        >
          Cancel
        </button>
      </form>
    `;
  }

  private async _startCreating(): Promise<void> {
    this._creating = true;
    this._error = '';
    await this.updateComplete;
    this.querySelector<HTMLInputElement>('#theme-preset-new-name')?.focus();
  }

  private _stopCreating(): void {
    this._creating = false;
    this._error = '';
  }

  private async _create(event: Event): Promise<void> {
    event.preventDefault();
    const input = (event.currentTarget as HTMLFormElement).elements.namedItem('name');
    const name = (input as HTMLInputElement).value.trim();
    const key = presetKey(name, new Set(this.themeState!.presetRows.map((row) => row.key)));
    if (!key) {
      this._error = 'Give the preset a name with a letter or a digit.';
      return;
    }
    if (!(await this._declare(key, name))) return;
    this._creating = false;
    this.themeState!.stylePreset(key, name);
    await this._open(key);
  }

  /** Adds a preset to the catalog's list; false when that is refused, which is then shown. */
  private async _declare(key: string, name: string): Promise<boolean> {
    if (!this.declarePreset || this._busy) return false;
    this._busy = true;
    this._error = '';
    try {
      this.themeState!.setCatalogPresets(await this.declarePreset({ key, name }));
      return true;
    } catch (e) {
      this._error = e instanceof Error ? e.message : 'The preset could not be added.';
      return false;
    } finally {
      this._busy = false;
    }
  }

  private async _open(key: string): Promise<void> {
    this.requestUpdate();
    await this.updateComplete;
    const card = Array.from(
      this.querySelectorAll<HTMLDetailsElement>('details.theme-preset-card'),
    ).find((item) => item.dataset.presetKey === key);
    if (!card) return;
    card.open = true;
    card.querySelector<HTMLSelectElement>('.theme-preset-add-property')?.focus();
  }
}

declare global {
  interface HTMLElementTagNameMap {
    'epistola-theme-presets': EpistolaThemePresets;
  }
}

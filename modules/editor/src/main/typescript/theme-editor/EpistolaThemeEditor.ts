// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * EpistolaThemeEditor — Root Lit element for the theme editor.
 *
 * Single-column editing surface. The host page owns surrounding context such
 * as resource usage.
 * Autosave with 2-second debounce, Ctrl+S for manual save,
 * beforeunload warning when dirty.
 */

import { LitElement, html } from 'lit';
import { customElement, state } from 'lit/decorators.js';
import { ThemeEditorState, type ThemeData } from './ThemeEditorState.js';
import type { BaseThemeOption, ResolvedTheme } from './inheritance.js';
import { renderBasicInfoSection } from './sections/BasicInfoSection.js';
import { renderDocumentStylesSection } from './sections/DocumentStylesSection.js';
import { renderPageSettingsSection } from './sections/PageSettingsSection.js';
import type { DeclarePreset, PresetData } from './presets.js';
import './sections/PresetsSection.js';

/** Saves the changes; gives the theme with what it now inherits, null when a base cannot be read. */
export type SaveTheme = (payload: object) => Promise<ResolvedTheme | null | undefined | void>;

type SaveState = 'idle' | 'dirty' | 'saving' | 'saved' | 'error';

@customElement('epistola-theme-editor')
export class EpistolaThemeEditor extends LitElement {
  override createRenderRoot() {
    return this;
  }

  // Injected from outside
  themeState?: ThemeEditorState;
  onSave?: SaveTheme;
  private _readOnly = false;
  private _declarePreset?: DeclarePreset;

  @state() private _saveState: SaveState = 'idle';
  @state() private _errorMessage = '';

  private _autosaveTimer?: ReturnType<typeof setTimeout>;
  private _savedTimer?: ReturnType<typeof setTimeout>;
  /** A save is not answered yet. Not `_saveState`, which a change made meanwhile sets to dirty. */
  private _saving = false;
  /** Whether a save was asked for while another was running. */
  private _saveAsked = false;
  private _boundKeydown = this._handleKeydown.bind(this);
  private _boundBeforeUnload = this._handleBeforeUnload.bind(this);

  init(
    themeData: ThemeData,
    onSave: SaveTheme,
    readOnly = false,
    baseOptions: BaseThemeOption[] = [],
    resolved?: ResolvedTheme | null,
    presets?: PresetData,
    declarePreset?: DeclarePreset,
  ): void {
    this.themeState = new ThemeEditorState(themeData, baseOptions, resolved, presets);
    this._declarePreset = declarePreset;
    this.onSave = onSave;
    this._readOnly = readOnly;

    this.themeState.addEventListener('change', () => {
      this._saveState = 'dirty';
      if (!this._readOnly) {
        this._scheduleAutosave();
      }
      this.requestUpdate();
    });
  }

  override connectedCallback() {
    super.connectedCallback();
    document.addEventListener('keydown', this._boundKeydown);
    window.addEventListener('beforeunload', this._boundBeforeUnload);
  }

  override disconnectedCallback() {
    super.disconnectedCallback();
    document.removeEventListener('keydown', this._boundKeydown);
    window.removeEventListener('beforeunload', this._boundBeforeUnload);
    if (this._autosaveTimer) clearTimeout(this._autosaveTimer);
    if (this._savedTimer) clearTimeout(this._savedTimer);
  }

  override render() {
    if (!this.themeState) {
      return html`<div class="theme-editor-empty">No theme loaded</div>`;
    }

    return html`
      ${this._readOnly ? '' : this._renderStatusBar()}
      <div class="theme-editor-panel">
        ${renderBasicInfoSection(this.themeState, this._readOnly)}
        ${renderDocumentStylesSection(this.themeState, this._readOnly)}
        ${renderPageSettingsSection(this.themeState, this._readOnly)}
        <epistola-theme-presets
          class="theme-section theme-section-presets"
          .themeState=${this.themeState}
          .declarePreset=${this._declarePreset}
          .readOnly=${this._readOnly}
        ></epistola-theme-presets>
      </div>
    `;
  }

  private _renderStatusBar(): unknown {
    const stateLabels: Record<SaveState, string> = {
      idle: 'No changes',
      dirty: 'Unsaved changes',
      saving: 'Saving...',
      saved: 'Saved',
      error: this._errorMessage || 'Save failed',
    };

    return html`
      <div class="theme-status-bar">
        <span class="theme-status-indicator theme-status-${this._saveState}">
          ${stateLabels[this._saveState]}
        </span>
        <button
          class="ep-btn ep-btn-primary ep-btn-sm theme-save-btn"
          ?disabled=${
            this._saveState === 'saving' ||
            this._saveState === 'idle' ||
            this._saveState === 'saved'
          }
          @click=${() => this._save()}
        >
          ${this._saveState === 'saving' ? 'Saving...' : 'Save'}
        </button>
      </div>
    `;
  }

  // -----------------------------------------------------------------------
  // Save logic
  // -----------------------------------------------------------------------

  private _scheduleAutosave(): void {
    if (this._autosaveTimer) clearTimeout(this._autosaveTimer);
    this._autosaveTimer = setTimeout(() => this._save(), 2000);
  }

  private async _save(): Promise<void> {
    if (!this.themeState || !this.onSave) return;
    // What changed meanwhile is saved once this one is answered.
    if (this._saving) {
      this._saveAsked = true;
      return;
    }
    if (!this.themeState.isDirty) return;

    if (this._autosaveTimer) clearTimeout(this._autosaveTimer);
    if (this._savedTimer) clearTimeout(this._savedTimer);

    // A copy: the host may send it again, and by then the theme can have changed.
    const payload = structuredClone(this.themeState.computePatchPayload());
    if (Object.keys(payload).length === 0) return;

    const sent = structuredClone(this.themeState.theme);
    this._saving = true;
    this._saveAsked = false;
    this._saveState = 'saving';
    this.requestUpdate();

    try {
      const resolved = await this.onSave(payload);
      this.themeState.markSaved(sent);
      this.themeState.setResolved(resolved ?? (resolved === null ? null : undefined));
      if (this.themeState.isDirty) {
        this._saveState = 'dirty';
        this._scheduleAutosave();
      } else {
        this._saveState = 'saved';
        this._savedTimer = setTimeout(() => {
          this._saveState = 'idle';
          this.requestUpdate();
        }, 2000);
      }
    } catch (err) {
      this._saveState = 'error';
      this._errorMessage = err instanceof Error ? err.message : 'Save failed';
      // A change made meanwhile was due already: the failed save was all that held it.
      if (this._saveAsked) this._scheduleAutosave();
    } finally {
      this._saving = false;
    }
    this.requestUpdate();
  }

  // -----------------------------------------------------------------------
  // Event handlers
  // -----------------------------------------------------------------------

  private _handleKeydown(e: KeyboardEvent): void {
    if (this._readOnly) return;
    if ((e.ctrlKey || e.metaKey) && e.key === 's') {
      e.preventDefault();
      this._save();
    }
  }

  private _handleBeforeUnload(e: BeforeUnloadEvent): void {
    if (this.themeState?.isDirty) {
      e.preventDefault();
    }
  }
}

declare global {
  interface HTMLElementTagNameMap {
    'epistola-theme-editor': EpistolaThemeEditor;
  }
}

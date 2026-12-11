// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * EpistolaRichTextInput — Minimal ProseMirror editor for rich-text parameter values.
 *
 * Used in the data-contract test-data form (and array-of-richText rows) to let
 * the user author values for richText fields. Mounts ProseMirror against the
 * subset schema chosen by the `mode` prop:
 *   - `mode="inline"` → richTextInlineSchema (single paragraph, no lists)
 *   - `mode="block"`  → richTextBlockSchema  (paragraphs, lists, marks)
 *
 * Lifecycle:
 *   - `value` prop is the ProseMirror JSON doc
 *   - User edits dispatch a `rich-text-change` CustomEvent with detail.value
 *   - External `value` updates re-create the editor state when the JSON differs
 *   - Switching `mode` recreates the EditorView so the new schema/plugins apply
 */

import { LitElement, html, nothing } from 'lit';
import { customElement, property } from 'lit/decorators.js';
import { EditorState, type Plugin } from 'prosemirror-state';
import { EditorView } from 'prosemirror-view';
import { Node as ProsemirrorNode, Slice, type Schema } from 'prosemirror-model';
import { history, undo, redo } from 'prosemirror-history';
import { keymap } from 'prosemirror-keymap';
import { baseKeymap, toggleMark, chainCommands } from 'prosemirror-commands';
import { splitListItem, liftListItem, sinkListItem } from 'prosemirror-schema-list';
import { dropCursor } from 'prosemirror-dropcursor';
import { gapCursor } from 'prosemirror-gapcursor';
import { bubbleMenuPlugin, createMenuElement } from '../../prosemirror/bubble-menu.js';
import { pasteCleanupPlugin } from '../../prosemirror/text-cleanup.js';
import {
  richTextBlockSchema,
  EMPTY_RICH_TEXT_BLOCK_DOC,
} from '../../prosemirror/richTextBlockSchema.js';
import {
  richTextInlineSchema,
  EMPTY_RICH_TEXT_INLINE_DOC,
} from '../../prosemirror/richTextInlineSchema.js';
import {
  richTextBlockV2Schema,
  withoutEmptyFieldAttrs,
} from '../../prosemirror/richTextBlockV2Schema.js';
import type { JsonObject, JsonValue } from '../types.js';
import type { PlaceholderField } from '../schema/placeholder-fields.js';

export type { PlaceholderField };

/** `block-v2`: rich text with placeholders (richtext-block-v2, ADR 0059, docs/standard-texts.md). */
export type RichTextInputMode = 'inline' | 'block' | 'block-v2';

/**
 * Plugin set for a rich-text value input. Exported for tests: the capability
 * surface (lists, marks, menu) must stay derivable from the mode + schema.
 */
export function buildRichTextInputPlugins(
  mode: RichTextInputMode,
  schema: Schema,
  isEditable: () => boolean = () => true,
  /** False where the input shows its own toolbar above the text, so no menu floats over it. */
  bubbleMenu = true,
): Plugin[] {
  const marks = schema.marks;
  const baseBindings: Record<string, ReturnType<typeof toggleMark>> = {};
  if (marks.strong) baseBindings['Mod-b'] = toggleMark(marks.strong);
  if (marks.em) baseBindings['Mod-i'] = toggleMark(marks.em);
  if (marks.underline) baseBindings['Mod-u'] = toggleMark(marks.underline);

  const historyKeys = {
    'Mod-z': undo,
    'Shift-Mod-z': redo,
  };

  if (mode !== 'inline') {
    const listItem = schema.nodes.list_item;
    return [
      history(),
      keymap({
        ...historyKeys,
        ...baseBindings,
        // Lists: Enter splits, Shift-Tab lifts, Tab sinks.
        Enter: chainCommands(splitListItem(listItem), baseKeymap.Enter),
        'Shift-Tab': liftListItem(listItem),
        Tab: sinkListItem(listItem),
      }),
      keymap(baseKeymap),
      dropCursor(),
      gapCursor(),
      // Schema-adaptive: with the value subset schema this renders marks +
      // list buttons only (no heading/expression nodes to offer).
      ...(bubbleMenu ? [bubbleMenuPlugin(schema, { isEditable })] : []),
      pasteCleanupPlugin(schema),
    ];
  }

  // Inline mode: no list keymaps, no Enter splitting (the schema only allows
  // a single paragraph anyway). Shift-Enter inserts a hard break; Enter is
  // a no-op (swallowed) so the user can't escape the single-paragraph shape.
  const hardBreak = schema.nodes.hard_break;
  const insertHardBreak = (
    state: EditorState,
    dispatch?: (tr: ReturnType<EditorState['tr']['replaceSelectionWith']>) => void,
  ) => {
    if (dispatch) {
      dispatch(state.tr.replaceSelectionWith(hardBreak.create()).scrollIntoView());
    }
    return true;
  };
  const swallowEnter = () => true;
  return [
    history(),
    keymap({
      ...historyKeys,
      ...baseBindings,
      'Shift-Enter': insertHardBreak,
      Enter: swallowEnter,
    }),
    keymap(baseKeymap),
    dropCursor(),
    gapCursor(),
    // Inline schema exposes marks only, so the shared menu renders formatting
    // controls without any block/list actions.
    bubbleMenuPlugin(schema, { isEditable }),
    pasteCleanupPlugin(schema),
  ];
}

@customElement('epistola-rich-text-input')
export class EpistolaRichTextInput extends LitElement {
  override createRenderRoot() {
    return this;
  }

  @property({ attribute: false }) value: JsonValue | null = null;
  @property({ type: Boolean }) readOnly = false;
  @property({ type: String }) placeholder = '';
  @property({ type: String }) mode: RichTextInputMode = 'block';
  /**
   * The fields a placeholder may name, offered in the toolbar to insert at the cursor (block-v2
   * only), each by its label and, when known, its value. None offers no field to insert.
   */
  @property({ attribute: false }) placeholders: ReadonlyArray<PlaceholderField> = [];
  /**
   * The standard texts offered in the toolbar (block-v2 only): choosing one puts its content where
   * the cursor is, beside what is already written. None offers no text.
   */
  @property({ attribute: false }) texts: ReadonlyArray<OfferedText> = [];
  /** The words of the toolbar, in the reader's language; English by default. */
  @property({ attribute: false }) placeholderLabels: PlaceholderLabels = {};

  /** Accept programmatic focus (e.g. from a label's for attribute) and forward to ProseMirror. */
  override focus(): void {
    this._view?.focus();
  }

  override connectedCallback(): void {
    super.connectedCallback();
    this.tabIndex = -1;
  }

  private _view: EditorView | null = null;
  private _container: HTMLDivElement | null = null;
  private _lastEmittedJson = '';
  /** The toolbar's formatting buttons, each with what says whether it is on and shown. */
  private _formatButtons: ReturnType<typeof createMenuElement>['buttons'] = [];

  /** Rich text with placeholders shows its formatting in a toolbar above the text, not a floating menu. */
  private get _hasToolbar(): boolean {
    return this.mode === 'block-v2';
  }

  override firstUpdated(): void {
    this._container = this.querySelector('.dc-rich-text-container');
    if (!this._container) return;
    this._createView();
  }

  override updated(changed: Map<string, unknown>): void {
    if (changed.has('mode') && this._view) {
      // Schema/plugins are baked into the view — recreate on mode change.
      this._view.destroy();
      this._view = null;
      this._createView();
      return;
    }
    if (changed.has('value') && this._view) {
      this._syncFromExternal();
    }
    if (changed.has('readOnly') && this._view) {
      this._view.setProps({ editable: () => !this.readOnly });
      this._mountFormatButtons();
    }
  }

  override disconnectedCallback(): void {
    super.disconnectedCallback();
    this._view?.destroy();
    this._view = null;
  }

  private get _schema(): Schema {
    if (this.mode === 'block-v2') return richTextBlockV2Schema;
    return this.mode === 'inline' ? richTextInlineSchema : richTextBlockSchema;
  }

  /** [doc] as the value it emits: in block-v2, fields without their empty attributes. */
  private _json(doc: ProsemirrorNode): unknown {
    return this.mode === 'block-v2' ? withoutEmptyFieldAttrs(doc.toJSON()) : doc.toJSON();
  }

  /**
   * Inserts a placeholder at the cursor (block-v2 only): one naming [attrs].path, or, without a path,
   * a blank labelled [attrs].label.
   */
  insertPlaceholder(attrs: {
    path?: string | null;
    format?: string | null;
    label?: string | null;
    value?: string | null;
  }): void {
    const view = this._view;
    const type = view?.state.schema.nodes.field;
    if (!view || !type) return;
    if (!attrs.path && !attrs.label) return;
    const node = type.create({
      path: attrs.path ?? null,
      format: attrs.format ?? null,
      label: attrs.label ?? null,
      value: attrs.value ?? null,
    });
    view.dispatch(view.state.tr.replaceSelectionWith(node).scrollIntoView());
    view.focus();
  }

  /**
   * Inserts [content], a rich-text document, where the cursor is: its paragraphs and lists beside
   * what is already written, in place of what is selected. An empty text is replaced by it.
   */
  insertContent(content: JsonValue): void {
    const view = this._view;
    if (!view || !content || typeof content !== 'object' || Array.isArray(content)) return;
    let doc: ProsemirrorNode;
    try {
      doc = ProsemirrorNode.fromJSON(this._schema, content as Record<string, unknown>);
    } catch {
      return;
    }
    view.dispatch(view.state.tr.replaceSelection(new Slice(doc.content, 0, 0)).scrollIntoView());
    view.focus();
  }

  private get _emptyDoc(): JsonObject {
    return this.mode === 'inline'
      ? (EMPTY_RICH_TEXT_INLINE_DOC as unknown as JsonObject)
      : ({
          ...(EMPTY_RICH_TEXT_BLOCK_DOC as unknown as JsonObject),
          content: [{ type: 'paragraph' }],
        } as JsonObject);
  }

  private _createView(): void {
    if (!this._container) return;
    const doc = this._docFromValue(this.value);
    const state = EditorState.create({
      doc,
      plugins: this._buildPlugins(),
    });
    this._lastEmittedJson = JSON.stringify(this._json(doc));
    this._syncPlaceholderState(doc);
    this._view = new EditorView(this._container, {
      state,
      editable: () => !this.readOnly,
      dispatchTransaction: (tr) => {
        if (!this._view) return;
        const newState = this._view.state.apply(tr);
        this._view.updateState(newState);
        this._syncPlaceholderState(newState.doc);
        this._syncFormatButtons();
        if (tr.docChanged) {
          const json = this._json(newState.doc);
          const serialized = JSON.stringify(json);
          if (serialized !== this._lastEmittedJson) {
            this._lastEmittedJson = serialized;
            this.dispatchEvent(
              new CustomEvent('rich-text-change', {
                detail: { value: json as JsonValue },
                bubbles: true,
                composed: true,
              }),
            );
          }
        }
      },
    });
    this._mountFormatButtons();
  }

  /** Fills the toolbar with the formatting the schema has: the buttons the floating menu shows elsewhere. */
  private _mountFormatButtons(): void {
    const host = this.querySelector<HTMLElement>('[data-format-buttons]');
    this._formatButtons = [];
    if (!host || !this._view) return;
    const { menuEl, buttons } = createMenuElement(this._schema);
    for (const { el, def } of buttons) {
      el.setAttribute('aria-label', def.title);
      // The floating menu's short codes, written out where there is room.
      if (def.label === 'UL') el.textContent = '• List';
      if (def.label === 'OL') el.textContent = '1. List';
      el.addEventListener('click', () => {
        if (!this._view) return;
        def.command(this._view);
        this._view.focus();
        this._syncFormatButtons();
      });
    }
    host.replaceChildren(...menuEl.childNodes);
    this._formatButtons = buttons;
    this._syncFormatButtons();
  }

  private _syncFormatButtons(): void {
    const view = this._view;
    if (!view) return;
    for (const { el, def } of this._formatButtons) {
      const active = def.isActive(view);
      el.classList.toggle('active', active);
      el.setAttribute('aria-pressed', String(active));
      el.hidden = def.isVisible ? !def.isVisible(view) : false;
    }
    // The button that changes a list's bullets or numbering is for a list only, as indenting is.
    const indent = this._formatButtons.find(({ el }) => el.classList.contains('list-indent-btn'));
    for (const { el } of this._formatButtons) {
      if (el.classList.contains('list-type-btn')) el.hidden = indent?.el.hidden ?? false;
    }
  }

  private _syncFromExternal(): void {
    if (!this._view) return;
    const doc = this._docFromValue(this.value);
    const next = JSON.stringify(this._json(doc));
    if (next === this._lastEmittedJson) return;
    this._lastEmittedJson = next;
    this._syncPlaceholderState(doc);
    const newState = EditorState.create({
      doc,
      plugins: this._view.state.plugins,
    });
    this._view.updateState(newState);
  }

  private _syncPlaceholderState(doc: ProsemirrorNode): void {
    this._container?.toggleAttribute('data-empty', doc.textContent.length === 0);
  }

  private _docFromValue(value: JsonValue | null): ProsemirrorNode {
    const raw =
      value && typeof value === 'object' && !Array.isArray(value) ? value : this._emptyDoc;
    try {
      return ProsemirrorNode.fromJSON(this._schema, raw as Record<string, unknown>);
    } catch {
      return ProsemirrorNode.fromJSON(this._schema, this._emptyDoc as Record<string, unknown>);
    }
  }

  private _buildPlugins(): Plugin[] {
    return buildRichTextInputPlugins(
      this.mode,
      this._schema,
      () => !this.readOnly,
      !this._hasToolbar,
    );
  }

  override render() {
    const placeholderClass = this.placeholder ? 'has-placeholder' : '';
    return html`
      ${this._renderToolbar()}
      <div
        class="dc-rich-text-container ${placeholderClass}"
        data-placeholder=${this.placeholder}
      ></div>
    `;
  }

  /** Formatting, and the fields to insert at the cursor: one choice that inserts what is chosen. */
  private _renderToolbar(): unknown {
    if (!this._hasToolbar || this.readOnly) return nothing;
    const labels = this.placeholderLabels;
    return html`
      <div class="ep-rich-text-toolbar" role="toolbar" data-testid="rich-text-toolbar">
        <span class="ep-rich-text-toolbar-group" data-format-buttons></span>
        ${this._renderInserts(labels)}
      </div>
    `;
  }

  /** What can be put in the text from here: a standard text, a value. Each choice inserts what is chosen. */
  private _renderInserts(labels: PlaceholderLabels): unknown {
    if (this.texts.length === 0 && this.placeholders.length === 0) return nothing;
    return html`
      <span class="ep-rich-text-toolbar-group ep-rich-text-inserts">
        ${
          this.texts.length === 0
            ? nothing
            : html`<select
                class="ep-select ep-select-sm ep-rich-text-insert"
                aria-label=${labels.insertText ?? 'Insert a standard text'}
                data-testid="rich-text-insert-text"
                @change=${(e: Event) => {
                  const select = e.target as HTMLSelectElement;
                  const text = select.value === '' ? undefined : this.texts[Number(select.value)];
                  select.value = '';
                  if (text) this.insertContent(structuredClone(text.content) as JsonValue);
                }}
              >
                <option value="">${labels.insertText ?? 'Insert a standard text'}…</option>
                ${this.texts.map(
                  (t, index) =>
                    html`<option value=${String(index)} title=${t.description ?? nothing}>
                      ${t.name}
                    </option>`,
                )}
              </select>`
        }
        ${
          this.placeholders.length === 0
            ? nothing
            : html`<select
                class="ep-select ep-select-sm ep-rich-text-insert"
                aria-label=${labels.insert ?? 'Insert a value'}
                data-testid="rich-text-insert-field"
                @change=${(e: Event) => {
                  const select = e.target as HTMLSelectElement;
                  const field = this.placeholders.find((f) => f.path === select.value);
                  select.value = '';
                  if (field) {
                    this.insertPlaceholder({
                      path: field.path,
                      label: field.label,
                      value: field.value ?? null,
                    });
                  }
                }}
              >
                <option value="">${labels.insert ?? 'Insert a value'}…</option>
                ${this.placeholders.map(
                  (f) =>
                    html`<option value=${f.path} title=${f.path}>
                      ${f.label || f.path}${f.value ? `: ${f.value}` : ''}
                    </option>`,
                )}
              </select>`
        }
      </span>
    `;
  }
}

/** The words of a rich-text input's inserts. */
export interface PlaceholderLabels {
  /** What the choice of a field to insert says before one is chosen. */
  insert?: string;
  /** What the choice of a standard text to insert says before one is chosen. */
  insertText?: string;
}

/** A standard text the toolbar offers: what a person knows it by, and the content it inserts. */
export interface OfferedText {
  name: string;
  description?: string | null;
  content: JsonValue;
}

declare global {
  interface HTMLElementTagNameMap {
    'epistola-rich-text-input': EpistolaRichTextInput;
  }
}

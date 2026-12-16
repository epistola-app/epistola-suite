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
import { EditorState, NodeSelection, type Plugin } from 'prosemirror-state';
import { EditorView, type NodeView } from 'prosemirror-view';
import { Node as ProsemirrorNode, type Schema } from 'prosemirror-model';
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
  fromData,
  richTextBlockV2Schema,
  standardTextNode,
  toData,
  type OfferedText,
} from '../../prosemirror/richTextBlockV2Schema.js';
import {
  idsIn,
  placeholderId,
  textContentSchema,
  unknownValuesPlugin,
} from '../../prosemirror/textContentSchema.js';
import type { JsonObject, JsonValue } from '../types.js';
import type { PlaceholderField } from '../schema/placeholder-fields.js';

export type { PlaceholderField, OfferedText };

/**
 * `block-v2`: a letter's rich text that may name standard texts (richtext-block-v2, ADR 0059,
 * docs/standard-texts.md). `text-content`: a standard text's own content, with its placeholders
 * (text-content-v1).
 */
export type RichTextInputMode = 'inline' | 'block' | 'block-v2' | 'text-content';

/** A placeholder of a standard text's own content, as [EpistolaRichTextInput.insertPlaceholder] takes it. */
export interface PlaceholderAttrs {
  id?: string | null;
  path?: string | null;
  format?: string | null;
  expression?: string | null;
  optional?: boolean | null;
  label?: string | null;
}

/**
 * [json] with each placeholder's empty attributes left out, as the wire schema wants them. A value's
 * label is left out too: it shows the data type's title, which the text takes from there.
 */
export function withoutEmptyFieldAttrs(json: unknown): unknown {
  if (Array.isArray(json)) return json.map(withoutEmptyFieldAttrs);
  if (!json || typeof json !== 'object') return json;
  const node = json as Record<string, unknown>;
  const out: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(node)) {
    if (key === 'attrs' && node.type === 'field' && value && typeof value === 'object') {
      const attrs = value as Record<string, unknown>;
      out[key] = Object.fromEntries(
        Object.entries(attrs).filter(
          ([k, v]) =>
            v !== null && v !== undefined && v !== false && !(k === 'label' && attrs.path),
        ),
      );
    } else {
      out[key] = withoutEmptyFieldAttrs(value);
    }
  }
  return out;
}

/**
 * A standard text in a letter's rich text: its name, a button that makes it the person's own, one
 * that removes it, and its content, which only an edited text lets the person change.
 */
class StandardTextView implements NodeView {
  dom: HTMLElement;
  contentDOM: HTMLElement;
  private node: ProsemirrorNode;

  constructor(
    node: ProsemirrorNode,
    view: EditorView,
    getPos: () => number | undefined,
    labels: PlaceholderLabels,
    readOnly: () => boolean,
  ) {
    this.node = node;
    this.dom = document.createElement('div');
    this.dom.className = node.attrs.edited
      ? 'ep-standard-text ep-standard-text-edited'
      : 'ep-standard-text';
    this.dom.dataset.standardText = String(node.attrs.text ?? '');
    this.dom.dataset.testid = 'standard-text';
    const header = document.createElement('div');
    header.className = 'ep-standard-text-header';
    header.contentEditable = 'false';
    const name = document.createElement('span');
    name.className = 'ep-standard-text-name';
    name.textContent = String(node.attrs.name ?? node.attrs.text ?? '');
    header.append(name);
    if (node.attrs.edited) {
      const badge = document.createElement('span');
      badge.className = 'ep-standard-text-badge';
      badge.textContent = labels.edited ?? 'edited';
      header.append(badge);
    }
    if (!readOnly()) {
      const button = (text: string, testid: string, act: () => void) => {
        const el = document.createElement('button');
        el.type = 'button';
        el.className = 'ep-btn ep-btn-sm ep-btn-outline';
        el.textContent = text;
        el.dataset.testid = testid;
        el.addEventListener('mousedown', (e) => e.preventDefault());
        el.addEventListener('click', act);
        return el;
      };
      const actions = document.createElement('span');
      actions.className = 'ep-standard-text-actions';
      if (!node.attrs.edited) {
        actions.append(
          button(labels.edit ?? 'Edit', 'standard-text-edit', () => {
            const pos = getPos();
            if (pos === undefined) return;
            view.dispatch(
              view.state.tr.setNodeMarkup(pos, undefined, { ...this.node.attrs, edited: true }),
            );
            view.focus();
          }),
        );
      }
      actions.append(
        button(labels.remove ?? 'Remove', 'standard-text-remove', () => {
          const pos = getPos();
          if (pos === undefined) return;
          view.dispatch(view.state.tr.delete(pos, pos + this.node.nodeSize));
          view.focus();
        }),
      );
      header.append(actions);
    }
    this.contentDOM = document.createElement('div');
    this.contentDOM.className = 'ep-standard-text-content';
    // The text as it is follows the data: the person makes it their own before changing it.
    if (!node.attrs.edited) this.contentDOM.contentEditable = 'false';
    this.dom.append(header, this.contentDOM);
  }

  update(node: ProsemirrorNode): boolean {
    if (node.type !== this.node.type) return false;
    if (node.attrs.edited !== this.node.attrs.edited || node.attrs.name !== this.node.attrs.name)
      return false;
    this.node = node;
    return true;
  }

  stopEvent(event: Event): boolean {
    return (
      event.target instanceof HTMLElement && !!event.target.closest('.ep-standard-text-header')
    );
  }

  ignoreMutation(mutation: { target: Node }): boolean {
    return !this.contentDOM.contains(mutation.target);
  }
}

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
   * The standard texts the field offers, filled in from the letter's data (block-v2 only): offered in
   * the toolbar to insert after the paragraph the cursor is in, and what each standard text in the
   * value shows. A new answer refreshes what the texts show. None offers no text.
   */
  @property({ attribute: false }) texts: ReadonlyArray<OfferedText> = [];
  /** Whether the toolbar offers [texts] to insert; false shows the texts in the value only. */
  @property({ type: Boolean }) offersTexts = true;
  /** The words of the toolbar, in the reader's language; English by default. */
  @property({ attribute: false }) placeholderLabels: PlaceholderLabels = {};
  /**
   * In `text-content`, the paths a value may name (the simple fields of the text's data type): a
   * value naming another is marked. Null checks nothing.
   */
  @property({ attribute: false }) knownPaths: ReadonlyArray<string> | null = null;
  private _knownPaths: ReadonlySet<string> | null = null;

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

  /** Rich text with standard texts or placeholders shows its formatting in a toolbar above the text, not a floating menu. */
  private get _hasToolbar(): boolean {
    return this.mode === 'block-v2' || this.mode === 'text-content';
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
    } else if (changed.has('texts') && this._view && this.mode === 'block-v2') {
      this._refreshTexts();
    }
    if (changed.has('knownPaths')) {
      this._knownPaths = this.knownPaths ? new Set(this.knownPaths) : null;
      // Draws the marks again; the text does not change.
      if (this._view) this._view.dispatch(this._view.state.tr);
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
    if (this.mode === 'text-content') return textContentSchema;
    return this.mode === 'inline' ? richTextInlineSchema : richTextBlockSchema;
  }

  /**
   * [doc] as the value it emits: in block-v2, each standard text naming its text, with its content
   * when edited; in text-content, placeholders without their empty attributes.
   */
  private _json(doc: ProsemirrorNode): unknown {
    if (this.mode === 'block-v2') return toData(doc.toJSON());
    if (this.mode === 'text-content') return withoutEmptyFieldAttrs(doc.toJSON());
    return doc.toJSON();
  }

  /**
   * Inserts a placeholder at the cursor (text-content only): a value naming [attrs].path, an
   * expression, or a blank labelled [attrs].label. Its id is made from its path or label when not
   * given, unique in the text. Returns the id, or null when nothing was inserted.
   */
  insertPlaceholder(attrs: PlaceholderAttrs): string | null {
    const view = this._view;
    const type = view?.state.schema.nodes.field;
    if (!view || !type || this.mode !== 'text-content') return null;
    if (!attrs.path && !attrs.label) return null;
    const id = attrs.id ?? placeholderId(attrs.path ?? attrs.label ?? '', idsIn(view.state.doc));
    const node = type.create({
      id,
      path: attrs.path ?? null,
      format: attrs.format ?? null,
      expression: attrs.expression ?? null,
      optional: attrs.optional ? true : null,
      label: attrs.label ?? null,
    });
    view.dispatch(view.state.tr.replaceSelectionWith(node).scrollIntoView());
    view.focus();
    return id;
  }

  /** Changes the placeholder [id] names (text-content only): [attrs] over what it has. */
  updatePlaceholder(id: string, attrs: PlaceholderAttrs): void {
    const view = this._view;
    if (!view || this.mode !== 'text-content') return;
    let tr = view.state.tr;
    view.state.doc.descendants((node, pos) => {
      if (node.type.name === 'field' && node.attrs.id === id) {
        tr = tr.setNodeMarkup(pos, undefined, { ...node.attrs, ...attrs });
      }
    });
    if (tr.docChanged) view.dispatch(tr);
  }

  /**
   * Inserts [text], a standard text the field offers, as it is (block-v2 only): after the paragraph
   * or text the cursor is in, or in place of an empty value.
   */
  insertText(text: OfferedText): void {
    const view = this._view;
    if (!view || this.mode !== 'block-v2') return;
    let node: ProsemirrorNode;
    try {
      node = view.state.schema.nodeFromJSON(standardTextNode(structuredClone(text)));
    } catch {
      return;
    }
    const { doc, selection } = view.state;
    const empty =
      doc.childCount === 1 && doc.firstChild?.isTextblock && doc.firstChild.content.size === 0;
    const tr = empty
      ? view.state.tr.replaceWith(0, doc.content.size, node)
      : view.state.tr.insert(
          selection.$from.depth === 0 ? selection.from : selection.$from.after(1),
          node,
        );
    view.dispatch(tr.scrollIntoView());
    view.focus();
  }

  /** What each standard text shows, from [texts] as they are now: the text as it is, or the values of an edited one. */
  private _refreshTexts(): void {
    const view = this._view;
    if (!view) return;
    let doc: ProsemirrorNode;
    try {
      doc = ProsemirrorNode.fromJSON(
        this._schema,
        fromData(toData(view.state.doc.toJSON()), this.texts) as Record<string, unknown>,
      );
    } catch {
      return;
    }
    if (doc.eq(view.state.doc)) return;
    view.dispatch(
      view.state.tr
        .replaceWith(0, view.state.doc.content.size, doc.content)
        .setMeta('addToHistory', false),
    );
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
      nodeViews:
        this.mode === 'block-v2'
          ? {
              standardText: (node, view, getPos) =>
                new StandardTextView(
                  node,
                  view,
                  getPos,
                  this.placeholderLabels,
                  () => this.readOnly,
                ),
            }
          : {},
      editable: () => !this.readOnly,
      dispatchTransaction: (tr) => {
        if (!this._view) return;
        const newState = this._view.state.apply(tr);
        this._view.updateState(newState);
        this._syncPlaceholderState(newState.doc);
        this._syncFormatButtons();
        if (this.mode === 'text-content' && (tr.selectionSet || tr.docChanged)) {
          this._emitSelectedPlaceholder(newState);
        }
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

  /** Tells whether a placeholder is selected, and which: `placeholder-select` with its attributes, or null. */
  private _emitSelectedPlaceholder(state: EditorState): void {
    const selection = state.selection;
    const attrs =
      selection instanceof NodeSelection && selection.node.type.name === 'field'
        ? { ...selection.node.attrs }
        : null;
    this.dispatchEvent(new CustomEvent('placeholder-select', { detail: { attrs }, bubbles: true }));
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
    const given =
      value && typeof value === 'object' && !Array.isArray(value) ? value : this._emptyDoc;
    const raw = this.mode === 'block-v2' ? (fromData(given, this.texts) as JsonObject) : given;
    try {
      return ProsemirrorNode.fromJSON(this._schema, raw as Record<string, unknown>);
    } catch {
      return ProsemirrorNode.fromJSON(this._schema, this._emptyDoc as Record<string, unknown>);
    }
  }

  private _buildPlugins(): Plugin[] {
    const plugins = buildRichTextInputPlugins(
      this.mode,
      this._schema,
      () => !this.readOnly,
      !this._hasToolbar,
    );
    return this.mode === 'text-content'
      ? [...plugins, unknownValuesPlugin(() => this._knownPaths)]
      : plugins;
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

  /** The standard texts to insert (block-v2): each by name, saying what it still misses. */
  private _renderInserts(labels: PlaceholderLabels): unknown {
    if (this.mode !== 'block-v2' || !this.offersTexts || this.texts.length === 0) return nothing;
    const count = new Map<string, number>();
    for (const t of this.texts) count.set(t.key, (count.get(t.key) ?? 0) + 1);
    return html`
      <span class="ep-rich-text-toolbar-group ep-rich-text-inserts">
        <select
          class="ep-select ep-select-sm ep-rich-text-insert"
          aria-label=${labels.insertText ?? 'Add a standard text'}
          data-testid="rich-text-insert-text"
          @change=${(e: Event) => {
            const select = e.target as HTMLSelectElement;
            const text = select.value === '' ? undefined : this.texts[Number(select.value)];
            select.value = '';
            if (text) this.insertText(text);
          }}
        >
          <option value="">${labels.insertText ?? 'Add a standard text'}…</option>
          ${this.texts.map((t, index) => {
            const about = (count.get(t.key) ?? 0) > 1 && t.about ? ` (${t.about})` : '';
            const missing = t.missing?.length
              ? ` · ${(labels.missing ?? '{0} missing').replace('{0}', String(t.missing.length))}`
              : '';
            return html`<option value=${String(index)} title=${t.description ?? nothing}>
              ${t.name}${about}${missing}
            </option>`;
          })}
        </select>
      </span>
    `;
  }
}

/** The words of a rich-text input's standard texts. */
export interface PlaceholderLabels {
  /** What the choice of a standard text to insert says before one is chosen. */
  insertText?: string;
  /** After a text's name in that choice: how many of its values the data lacks; `{0}` is the count. */
  missing?: string;
  /** The button that makes a standard text the person's own. */
  edit?: string;
  /** The button that removes a standard text. */
  remove?: string;
  /** Beside the name of a standard text the person made their own. */
  edited?: string;
}

declare global {
  interface HTMLElementTagNameMap {
    'epistola-rich-text-input': EpistolaRichTextInput;
  }
}

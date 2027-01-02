// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * ProseMirror NodeView for expression chips.
 *
 * Renders as an inline `<span class="expression-chip">` showing either:
 * - The resolved value from the current data example (e.g., "John Doe")
 * - The raw expression as fallback (e.g., `{{customer.name}}`)
 *
 * Click opens the shared expression dialog. Drag selections can include the
 * expression atom so expression-rich text can be copied and pasted.
 *
 * - Enter → save expression
 * - Escape → cancel (delete if isNew, else close)
 * - Auto-opens dialog when `isNew` is true
 */

import type { Node as ProsemirrorNode } from 'prosemirror-model';
import type { EditorView, NodeView } from 'prosemirror-view';
import type { FieldPath } from '../engine/schema-paths.js';
import { evaluateExpression, formatResolvedValue } from '../engine/resolve-expression.js';
import { DEFAULT_LOCALE } from '../engine/locale.js';
import { inlineExpressionPathDisabled } from '../schema-editor/binding-compatibility.js';
import { isRichTextDoc, renderInlineRichText } from './inline-rich-text-rendering.js';
import { openExpressionDialog } from '../ui/expression-dialog.js';
import { collapseEditorSelection } from './selection.js';

export interface ExpressionNodeViewOptions {
  getFieldPaths: () => FieldPath[];
  getExampleData?: () => Record<string, unknown> | undefined;
  /** The example data with a placeholder for each value that is missing: what to show when an expression finds nothing. */
  getPlaceholderData?: () => Record<string, unknown> | undefined;
  /**
   * Returns the BCP-47 locale the editor session resolved (variant attribute
   * → tenant default → app default). Read on every `evaluateExpression` call
   * so locale changes during a session would re-format on the next refresh.
   * Optional — falls back to `"en-US"` when absent.
   */
  getLocale?: () => string;
}

/**
 * An expression that is only a path, such as `params.address.street`. Only of one of these is a
 * placeholder what the reader misses: any other makes something of its values, and would make
 * something else of a placeholder than the document does of nothing.
 */
const READS_ONE_VALUE = /^\s*(?:\w+|`[^`]+`)(?:\[\d+\])*(?:\.(?:\w+|`[^`]+`)(?:\[\d+\])*)*\s*$/;

export class ExpressionNodeView implements NodeView {
  /** All live instances, for bulk refresh when data example changes. */
  private static _instances = new Set<ExpressionNodeView>();

  /** Refresh the display of all live expression chips (e.g., after example switch). */
  static refreshAll(): void {
    for (const instance of ExpressionNodeView._instances) {
      instance._updateDisplay();
    }
  }

  dom: HTMLSpanElement;
  private _leftBrace: HTMLSpanElement;
  private _content: HTMLSpanElement;
  private _rightBrace: HTMLSpanElement;
  private _node: ProsemirrorNode;
  private _view: EditorView;
  private _getPos: () => number | undefined;
  private _dialogOpen = false;
  private _getFieldPaths: () => FieldPath[];
  private _getExampleData: (() => Record<string, unknown> | undefined) | undefined;
  private _getPlaceholderData: (() => Record<string, unknown> | undefined) | undefined;
  private _getLocale: (() => string) | undefined;

  /** Monotonic counter to discard stale async resolution results. */
  private _displayGeneration = 0;

  constructor(
    node: ProsemirrorNode,
    view: EditorView,
    getPos: () => number | undefined,
    options: ExpressionNodeViewOptions,
  ) {
    this._node = node;
    this._view = view;
    this._getPos = getPos;
    this._getFieldPaths = options.getFieldPaths;
    this._getExampleData = options.getExampleData;
    this._getPlaceholderData = options.getPlaceholderData;
    this._getLocale = options.getLocale;

    // Create the chip element
    this.dom = document.createElement('span');
    this.dom.className = 'expression-chip';
    this.dom.contentEditable = 'false';

    this._leftBrace = document.createElement('span');
    this._leftBrace.className = 'expression-chip-brace expression-chip-brace-left';
    this._leftBrace.textContent = '{{';

    this._content = document.createElement('span');
    this._content.className = 'expression-chip-content';

    this._rightBrace = document.createElement('span');
    this._rightBrace.className = 'expression-chip-brace expression-chip-brace-right';
    this._rightBrace.textContent = '}}';

    this.dom.append(this._leftBrace, this._content, this._rightBrace);
    this._updateDisplay();

    // Click → open dialog. ProseMirror already received the preceding
    // mousedown, which keeps drag selection working without changing this UX.
    this.dom.addEventListener('click', (e) => {
      e.preventDefault();
      e.stopPropagation();
      collapseEditorSelection(this._view);
      this._openDialog();
    });

    // Auto-open for new expressions
    if (node.attrs.isNew) {
      // Small delay so the node is rendered and positioned in the DOM
      requestAnimationFrame(() => this._openDialog());
    }

    ExpressionNodeView._instances.add(this);
  }

  update(node: ProsemirrorNode): boolean {
    if (node.type !== this._node.type) return false;
    this._node = node;
    this._updateDisplay();
    return true;
  }

  destroy(): void {
    ExpressionNodeView._instances.delete(this);
    this._displayGeneration++; // invalidate any in-flight async resolution
  }

  // Let ProseMirror own pointer selection and clipboard handling while keeping
  // the chip's click-to-edit interaction isolated in the listener above.
  stopEvent(event: Event): boolean {
    return !['mousedown', 'mouseup', 'copy', 'cut', 'paste'].includes(event.type);
  }

  ignoreMutation(): boolean {
    return true;
  }

  // ---------------------------------------------------------------------------
  // Display
  // ---------------------------------------------------------------------------

  private _updateDisplay(): void {
    const expr = this._node.attrs.expression as string;
    if (!expr) {
      this._setRawExpressionDisplay('...');
      this.dom.title = 'Click to edit expression';
      return;
    }

    const data = this._getExampleData?.();
    if (!data) {
      // No data example available — show raw expression
      this._setRawExpressionDisplay(expr);
      this.dom.title = expr;
      return;
    }

    // Show raw expression immediately, then kick off async resolution
    this._setRawExpressionDisplay(expr);
    this.dom.title = expr;
    this._resolveAndDisplay(expr, data);
  }

  private _resolveAndDisplay(expr: string, data: Record<string, unknown>): void {
    const generation = ++this._displayGeneration;
    const locale = this._getLocale?.() ?? DEFAULT_LOCALE;

    const placeholders = this._getPlaceholderData?.();
    const evaluated = evaluateExpression(expr, data, locale).then((result) =>
      result === undefined && placeholders && READS_ONE_VALUE.test(expr)
        ? evaluateExpression(expr, placeholders, locale)
        : result,
    );
    evaluated.then((result) => {
      // Discard stale result (example switched or node destroyed since we started)
      if (generation !== this._displayGeneration) return;

      // Rich-text doc: render inline content with marks; warn if block content
      // (lists, multi-paragraph) was passed — inline bindings can't host blocks.
      if (isRichTextDoc(result)) {
        const { fragment, hasBlockContent } = renderInlineRichText(result);
        this._setResolvedDomDisplay(fragment, hasBlockContent);
        this.dom.title = hasBlockContent
          ? `{{${expr}}} — block content (lists, paragraphs) was dropped; use a Rich Text Variable component for block content.`
          : `{{${expr}}}`;
        return;
      }

      const formatted = formatResolvedValue(result);
      if (formatted !== undefined) {
        // Resolved: show value as text, expression in tooltip
        this._setResolvedDisplay(formatted);
        this.dom.title = `{{${expr}}}`;
      }
      // Unresolved: keep the {{expression}} already set in _updateDisplay
    });
  }

  private _setRawExpressionDisplay(expr: string): void {
    this.dom.classList.add('is-raw');
    this._leftBrace.hidden = false;
    this._rightBrace.hidden = false;
    this._content.textContent = expr;
  }

  private _setResolvedDisplay(value: string): void {
    this.dom.classList.remove('is-raw');
    this.dom.classList.remove('expression-chip-has-block-warn');
    this._leftBrace.hidden = true;
    this._rightBrace.hidden = true;
    this._content.textContent = value;
  }

  private _setResolvedDomDisplay(fragment: DocumentFragment, hasBlockContent: boolean): void {
    this.dom.classList.remove('is-raw');
    this.dom.classList.toggle('expression-chip-has-block-warn', hasBlockContent);
    this._leftBrace.hidden = true;
    this._rightBrace.hidden = true;
    this._content.replaceChildren(fragment);
    if (hasBlockContent) {
      const warn = document.createElement('span');
      warn.className = 'expression-chip-warn-icon';
      warn.textContent = '⚠️';
      warn.setAttribute('aria-hidden', 'true');
      this._content.appendChild(warn);
    }
  }

  // ---------------------------------------------------------------------------
  // Dialog
  // ---------------------------------------------------------------------------

  private _openDialog(): void {
    if (this._dialogOpen) return;
    this._dialogOpen = true;

    const expr = this._node.attrs.expression as string;

    openExpressionDialog({
      initialValue: expr,
      fieldPaths: this._getFieldPaths(),
      getExampleData: this._getExampleData,
      locale: this._getLocale?.() ?? DEFAULT_LOCALE,
      enableBuilderMode: true,
      label: 'Expression',
      placeholder: 'e.g. customer.name',
      // Inline expression chips live inside paragraphs — block-level rich
      // text fields can't render here, so the picker greys them out.
      pathDisabled: inlineExpressionPathDisabled,
    }).then(({ value }) => {
      this._dialogOpen = false;
      if (value !== null) {
        this._updateAttrs({ expression: value, isNew: false });
      } else if (this._node.attrs.isNew) {
        this._deleteNode();
      }
      this._view.focus();
    });
  }

  // ---------------------------------------------------------------------------
  // ProseMirror transactions
  // ---------------------------------------------------------------------------

  private _updateAttrs(attrs: Record<string, unknown>): void {
    const pos = this._getPos();
    if (pos == null) return;
    const tr = this._view.state.tr.setNodeMarkup(pos, undefined, {
      ...this._node.attrs,
      ...attrs,
    });
    this._view.dispatch(tr);
  }

  private _deleteNode(): void {
    const pos = this._getPos();
    if (pos == null) return;
    const tr = this._view.state.tr.delete(pos, pos + this._node.nodeSize);
    this._view.dispatch(tr);
  }
}

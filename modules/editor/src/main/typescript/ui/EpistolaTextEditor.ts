// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * EpistolaTextEditor — Lit component wrapping ProseMirror for rich text editing.
 *
 * Light DOM (no Shadow DOM) so global CSS applies to ProseMirror content.
 *
 * Undo integration:
 * - On first doc-changing PM transaction, pushes a TextChange onto the
 *   engine's undo stack with ops that delegate to PM's native history.
 * - The engine calls ops.undo()/redo() to walk PM's history one step at a time,
 *   using undoDepth() as the session boundary.
 * - Character-level undo works even after blur (PM's history persists).
 *
 * Content sync:
 * - Internal changes (typing) → debounced dispatch UpdateNodeProps to engine
 *   with skipUndo (PM handles character-level undo natively via TextChange).
 * - External changes (engine undo snapshot, inspector edit) → replace PM state.
 * - JSON equality comparison prevents unnecessary PM state replacement.
 *
 * PM state preservation (Phase 2):
 * - On disconnect, caches PM EditorState in the engine so that if the block
 *   is restored via undo, character-level undo history is preserved.
 * - On connect, checks for a cached state and restores it if available.
 * - Revives ops on TextChange entries so they delegate to PM again.
 */

import { LitElement, html } from 'lit';
import { customElement, property } from 'lit/decorators.js';
import { styleMap } from 'lit/directives/style-map.js';
import { EditorState } from 'prosemirror-state';
import { EditorView } from 'prosemirror-view';
import { undo, redo, undoDepth } from 'prosemirror-history';
import { Node as ProsemirrorNode } from 'prosemirror-model';
import { epistolaSchema } from '../prosemirror/schema.js';
import { createPlugins } from '../prosemirror/plugins.js';
import { ExpressionNodeView } from '../prosemirror/ExpressionNodeView.js';
import type { EditorEngine } from '../engine/EditorEngine.js';
import { TextChange } from '../engine/text-change.js';
import type { TextChangeOps } from '../engine/undo.js';
import type { NodeId } from '../types/index.js';
import { type DocumentIndexes, isAncestor } from '../engine/indexes.js';
import { rewriteExpressionsInContent } from '../engine/alias-rewrite.js';
import { DEFAULT_LOCALE } from '../engine/locale.js';
import { collapseEditorSelection } from '../prosemirror/selection.js';
import { LIST_MARKERS_INSIDE_CLASS, listMarkersInside } from './list-markers.js';

const DEBOUNCE_MS = 300;

export interface TextEditorFocusOptions {
  collapseSelection?: boolean;
}

@customElement('epistola-text-editor')
export class EpistolaTextEditor extends LitElement {
  override createRenderRoot() {
    return this;
  }

  @property({ attribute: false }) nodeId?: NodeId;
  @property({ attribute: false }) content: unknown = null;
  @property({ attribute: false }) resolvedStyles: Record<string, string> = {};
  @property({ attribute: false }) engine?: EditorEngine;
  @property({ type: Boolean }) isSelected = false;

  private _pmView: EditorView | null = null;
  private _pmContainer: HTMLDivElement | null = null;
  private _lastContentJson: string = '';
  private _debounceTimer: ReturnType<typeof setTimeout> | null = null;
  private _unsubExample: (() => void) | null = null;
  private _unsubDocChange: (() => void) | null = null;

  /** The TextChangeOps for this PM view. Used to identify our session on the undo stack. */
  private _ops: TextChangeOps | null = null;
  /** True while the engine is calling undo/redo through our ops. Prevents re-entrant dispatch. */
  private _isEngineOp = false;
  /** True while PM has unsent edits (debounce pending). Prevents external sync from overwriting PM. */
  private _hasPendingEdits = false;

  // ---------------------------------------------------------------------------
  // Lifecycle
  // ---------------------------------------------------------------------------

  override firstUpdated(): void {
    this._mount();
  }

  override connectedCallback(): void {
    super.connectedCallback();
    // Moving a block (a keyed `repeat` moving its element) disconnects and reconnects this same
    // element: disconnectedCallback destroyed the ProseMirror view, and firstUpdated will not run
    // again, so mount it here.
    if (this.hasUpdated && !this._pmView) this._mount();
  }

  private _mount(): void {
    this._pmContainer = this.querySelector('.prosemirror-container');
    if (!this._pmContainer) return;
    this._createProseMirror();

    // Refresh expression chips when data example or document changes
    if (this.engine) {
      this._unsubExample = this.engine.events.on('example:change', () => {
        ExpressionNodeView.refreshAll();
      });
      this._unsubDocChange = this.engine.events.on('doc:change', ({ command, indexes }) => {
        ExpressionNodeView.refreshAll();
        this._handleAliasRename(command, indexes);
      });
    }
  }

  override updated(changed: Map<string, unknown>): void {
    // Sync external content changes (e.g., engine undo snapshot, inspector edit).
    // Skip while PM has unsent edits — user's typing takes precedence.
    if (changed.has('content') && this._pmView && !this._hasPendingEdits) {
      this._syncFromExternal();
    }

    // Blur ProseMirror when deselected
    if (changed.has('isSelected') && !this.isSelected && this._pmView) {
      const pmDom = this._pmView.dom;
      if (pmDom.contains(document.activeElement)) {
        (document.activeElement as HTMLElement)?.blur();
      }
    }
  }

  override disconnectedCallback(): void {
    // Flush any pending debounce before disconnecting
    this._cancelDebounce();
    if (this._hasPendingEdits && this._pmView) {
      this._dispatchContentToEngine(this._pmView.state.doc);
    }

    // Unsubscribe from example changes
    this._unsubExample?.();
    this._unsubExample = null;
    this._unsubDocChange?.();
    this._unsubDocChange = null;

    // Cache PM EditorState for history preservation across delete/undo cycles
    if (this._pmView && this.engine && this.nodeId) {
      this.engine.cachePmState(this.nodeId, this._pmView.state);
    }

    // Clear local ops ref. TextChange entries still hold the old ops object,
    // but isAlive() will return false after _destroyProseMirror nullifies _pmView.
    // reviveTextChangeOps reconnects them when a new editor mounts for this nodeId.
    this._ops = null;
    this._destroyProseMirror();
    super.disconnectedCallback();
  }

  // ---------------------------------------------------------------------------
  // Alias rename handling
  // ---------------------------------------------------------------------------

  /** Guard against re-entrant alias rewrites (our own dispatch triggers doc:change). */
  private _isRewritingAlias = false;

  /**
   * Rewrite expression chips when a parent loop/datatable's itemAlias changes.
   * Triggered by doc:change events carrying aliasRename metadata.
   *
   * Determines rewrite direction from the actual document state: the metadata
   * carries both alias values; the current alias on the loop node tells us
   * which direction to rewrite.
   */
  private _handleAliasRename(command: unknown, indexes: DocumentIndexes): void {
    if (this._isRewritingAlias || !this.engine || !this.nodeId || !command) return;
    const cmd = command as { type?: string; nodeId?: string; metadata?: Record<string, unknown> };
    if (cmd.type !== 'UpdateNodeProps' || !cmd.metadata?.aliasRename) return;

    const rename = cmd.metadata.aliasRename as { oldAlias: string; newAlias: string };
    if (!rename.oldAlias || !rename.newAlias) return;

    // Only rewrite if this text block is a descendant of the renamed loop
    const sourceNodeId = cmd.nodeId as NodeId;
    if (!isAncestor(this.nodeId, sourceNodeId, indexes)) return;

    // Determine direction from actual document state
    const loopNode = this.engine.doc.nodes[sourceNodeId];
    const currentAlias = loopNode?.props?.itemAlias as string | undefined;
    if (!currentAlias) return;

    const from = currentAlias === rename.newAlias ? rename.oldAlias : rename.newAlias;
    const to = currentAlias;

    // Rewrite ProseMirror content
    const node = this.engine.doc.nodes[this.nodeId];
    if (!node?.props?.content) return;

    const newContent = rewriteExpressionsInContent(node.props.content, from, to);
    if (newContent === node.props.content) return;

    // Dispatch with skipUndo — the alias change's undo will trigger reverse rewrite
    this._isRewritingAlias = true;
    try {
      this.engine.dispatch(
        {
          type: 'UpdateNodeProps',
          nodeId: this.nodeId,
          props: { ...node.props, content: newContent },
        },
        { skipUndo: true },
      );
    } finally {
      this._isRewritingAlias = false;
    }
  }

  // ---------------------------------------------------------------------------
  // ProseMirror setup
  // ---------------------------------------------------------------------------

  private _createProseMirror(): void {
    if (!this._pmContainer) return;

    // Resolve component inputs on every call. Canvas nodes are normally keyed
    // by node ID, but these callbacks must also remain safe if a host updates a
    // mounted editor's engine or node identity through another lifecycle path.
    const getFieldPaths = () => {
      const engine = this.engine;
      const nodeId = this.nodeId;
      return engine && nodeId ? engine.getAvailableVariablesAt(nodeId) : (engine?.fieldPaths ?? []);
    };
    const getExampleData = () => {
      const engine = this.engine;
      const nodeId = this.nodeId;
      return engine
        ? nodeId
          ? engine.getEvaluationContextAt(nodeId)
          : engine.getExampleData()
        : undefined;
    };
    const getPlaceholderData = () =>
      this.engine && this.nodeId ? this.engine.getPlaceholderContextAt(this.nodeId) : undefined;
    // Effective BCP-47 locale the host resolved (variant attribute → tenant
    // default → app default). Read fresh per call so a future locale change
    // mid-session would re-format on the next refresh.
    const getLocale = () => this.engine?.locale ?? DEFAULT_LOCALE;

    const plugins = createPlugins(epistolaSchema, {
      expressionNodeViewOptions: { getFieldPaths, getExampleData, getPlaceholderData, getLocale },
    });

    // Check for cached PM state (preserved across delete/undo cycles)
    const cached = this.nodeId ? this.engine?.getCachedPmState(this.nodeId) : undefined;
    let editorState: EditorState;

    if (cached) {
      // Verify the cached state's doc matches the current engine content
      const cachedState = cached as EditorState;
      const cachedJson = JSON.stringify(cachedState.doc.toJSON());
      const engineJson = JSON.stringify(this.content);
      if (cachedJson === engineJson) {
        // Content matches — restore PM state with history intact
        editorState = cachedState;
      } else {
        // Content diverged — create fresh state
        const doc = this._parseContent(this.content);
        editorState = EditorState.create({ doc, plugins });
      }
    } else {
      const doc = this._parseContent(this.content);
      editorState = EditorState.create({ doc, plugins });
    }

    this._pmView = new EditorView(this._pmContainer, {
      state: editorState,
      // A read-only template's text is read, not typed into.
      editable: () => this.engine?.readOnly !== true,
      // An empty block says it takes typing, and how a data field goes in (prosemirror.css shows it).
      attributes: (state) =>
        isEmptyTextDoc(state.doc) && this.engine?.readOnly !== true
          ? { 'data-empty': 'true', 'data-placeholder': EMPTY_TEXT_PLACEHOLDER }
          : ({} as Record<string, string>),
      nodeViews: {
        expression: (node, view, getPos) =>
          new ExpressionNodeView(node, view, getPos, {
            getFieldPaths,
            getExampleData,
            getPlaceholderData,
            getLocale,
          }),
      },
      dispatchTransaction: (tr) => {
        if (!this._pmView) return;
        const newState = this._pmView.state.apply(tr);
        this._pmView.updateState(newState);

        // Only schedule content sync for user-initiated changes.
        // Engine-initiated changes (ops.undo/redo) are synced by the engine itself.
        if (tr.docChanged && !this._isEngineOp) {
          this._onPmDocChanged(newState.doc);
        }
      },
      handleDOMEvents: {
        focus: () => {
          // Ensure the block is selected in the engine when ProseMirror gets focus
          if (this.nodeId && this.engine?.selectedNodeId !== this.nodeId) {
            this.engine?.selectNode(this.nodeId);
          }
          return false;
        },
        // Block PM's built-in beforeinput handler for historyUndo/historyRedo.
        // The engine's keydown handler owns undo/redo routing — without this,
        // the browser fires beforeinput(historyUndo) AND our keydown handler
        // routes through engine.undo(), causing a double undo per keystroke.
        beforeinput: (_view: EditorView, e: Event) => {
          const inputType = (e as InputEvent).inputType;
          if (inputType === 'historyUndo' || inputType === 'historyRedo') {
            e.preventDefault();
            return true;
          }
          return false;
        },
      },
    });

    this._lastContentJson = JSON.stringify(this._pmView.state.doc.toJSON());
    this._ops = this._createOps();

    // Revive TextChange entries that reference this nodeId
    if (this.nodeId && this.engine) {
      this.engine.reviveTextChangeOps(this.nodeId, this._ops);
    }
  }

  /** Create TextChangeOps that close over this component's PM view. */
  private _createOps(): TextChangeOps {
    return {
      isAlive: () => this._pmView !== null && this._pmView.dom.isConnected,
      undoDepth: () => (this._pmView ? undoDepth(this._pmView.state) : 0),
      undo: () => this._runEngineHistoryOp(undo),
      redo: () => this._runEngineHistoryOp(redo),
      getContent: () => (this._pmView ? this._pmView.state.doc.toJSON() : null),
    };
  }

  /**
   * Step ProseMirror's history for the engine. The engine syncs the result itself (TextChange), so
   * a sync still pending from typing is dropped first: it holds the document from before this step,
   * and firing afterwards it wrote that back, leaving the engine (and what is saved) with text the
   * editor no longer shows (#1508).
   */
  private _runEngineHistoryOp(op: typeof undo): boolean {
    const view = this._pmView;
    if (!view) return false;
    this._cancelDebounce();
    this._hasPendingEdits = false;
    this._isEngineOp = true;
    try {
      return op(view.state, view.dispatch);
    } finally {
      this._isEngineOp = false;
      this._lastContentJson = JSON.stringify(view.state.doc.toJSON());
    }
  }

  private _destroyProseMirror(): void {
    this._pmView?.destroy();
    this._pmView = null;
  }

  /** Move keyboard focus into the rich-text surface after its block is selected. */
  focusEditor(options: TextEditorFocusOptions = {}): void {
    if (!this._pmView) return;

    if (options.collapseSelection) collapseEditorSelection(this._pmView);
    this._pmView.focus();
  }

  /**
   * Let go of the text: no selected range, in ProseMirror or in the browser, and no focus. For a
   * press on the block's header, its handle, after which no text should stay highlighted.
   */
  releaseText(): void {
    const view = this._pmView;
    if (!view) return;
    collapseEditorSelection(view);
    const selection = view.dom.ownerDocument.getSelection();
    if (selection?.anchorNode && view.dom.contains(selection.anchorNode))
      selection.removeAllRanges();
    const active = view.dom.ownerDocument.activeElement;
    if (active instanceof HTMLElement && view.dom.contains(active)) active.blur();
  }

  // ---------------------------------------------------------------------------
  // TextChange integration
  // ---------------------------------------------------------------------------

  /**
   * Check if the current editing session already has a TextChange entry on
   * top of the undo stack. Compares by ops identity (same PM view instance).
   */
  private _isCurrentSessionOnStack(): boolean {
    const top = this.engine?.peekUndo();
    if (!top || !(top instanceof TextChange)) return false;
    return top.ops === this._ops;
  }

  /**
   * Called on every PM doc-changing transaction (user typing).
   * Pushes a TextChange on first change of a new session, then schedules
   * a debounced content sync to the engine.
   */
  private _onPmDocChanged(pmDoc: ProsemirrorNode): void {
    if (!this.engine || !this.nodeId || !this._pmView || !this._ops) return;

    // Push TextChange entry on first change of a new editing session
    if (!this._isCurrentSessionOnStack()) {
      this.engine.pushTextChange(
        new TextChange({
          nodeId: this.nodeId,
          ops: this._ops,
          contentBefore: this.content, // current engine content = "before" snapshot
          undoDepthAtStart: undoDepth(this._pmView.state) - 1, // depth was just incremented by this transaction
        }),
      );
    }

    this._scheduleContentDispatch(pmDoc);
  }

  // ---------------------------------------------------------------------------
  // Content sync — debounced dispatch
  // ---------------------------------------------------------------------------

  /**
   * Schedule a debounced content dispatch to the engine.
   * Purely a sync mechanism — no undo logic.
   */
  private _scheduleContentDispatch(pmDoc: ProsemirrorNode): void {
    this._hasPendingEdits = true;
    this._cancelDebounce();
    this._debounceTimer = setTimeout(() => {
      this._debounceTimer = null;
      this._dispatchContentToEngine(pmDoc);
    }, DEBOUNCE_MS);
  }

  /**
   * Dispatch PM content to engine with skipUndo.
   * The TextChange entry on the undo stack owns undo for this content.
   */
  private _dispatchContentToEngine(pmDoc: ProsemirrorNode): void {
    if (!this.engine || !this.nodeId) return;
    const json = pmDoc.toJSON();
    const jsonStr = JSON.stringify(json);
    if (jsonStr === this._lastContentJson) return;

    this._lastContentJson = jsonStr;
    this._hasPendingEdits = false;
    this.engine.dispatch(
      {
        type: 'UpdateNodeProps',
        nodeId: this.nodeId,
        props: { content: json },
      },
      { skipUndo: true },
    );
  }

  private _cancelDebounce(): void {
    if (this._debounceTimer !== null) {
      clearTimeout(this._debounceTimer);
      this._debounceTimer = null;
    }
  }

  /**
   * Sync from external changes (engine undo snapshot, inspector edit).
   * Compares PM's current state against the incoming engine content.
   */
  private _syncFromExternal(): void {
    if (!this._pmView) return;

    const engineJson = JSON.stringify(this.content);
    const pmJson = JSON.stringify(this._pmView.state.doc.toJSON());
    if (pmJson === engineJson) {
      // Already in sync — update tracking to match
      this._lastContentJson = engineJson;
      return;
    }

    // Cancel pending debounce — external change takes precedence
    this._cancelDebounce();
    this._hasPendingEdits = false;

    const doc = this._parseContent(this.content);
    const newState = EditorState.create({
      doc,
      plugins: this._pmView.state.plugins,
    });
    this._pmView.updateState(newState);
    this._lastContentJson = engineJson;
  }

  private _parseContent(content: unknown): ProsemirrorNode {
    if (content && typeof content === 'object' && 'type' in content) {
      try {
        return ProsemirrorNode.fromJSON(epistolaSchema, content as Record<string, unknown>);
      } catch {
        // Fall through to default
      }
    }
    // Default empty doc
    return epistolaSchema.node('doc', null, [epistolaSchema.node('paragraph')]);
  }

  // ---------------------------------------------------------------------------
  // Render
  // ---------------------------------------------------------------------------

  override render() {
    const markersInside = listMarkersInside(this.resolvedStyles['text-align']);
    return html`
      <div
        class="prosemirror-container ${markersInside ? LIST_MARKERS_INSIDE_CLASS : ''}"
        style=${styleMap(this.resolvedStyles)}
      ></div>
    `;
  }
}

declare global {
  interface HTMLElementTagNameMap {
    'epistola-text-editor': EpistolaTextEditor;
  }
}

const EMPTY_TEXT_PLACEHOLDER = 'Type text, or {{ for a data field';

/** One empty paragraph, as a new Text block starts: nothing typed yet. */
function isEmptyTextDoc(doc: ProsemirrorNode): boolean {
  if (doc.childCount !== 1) return false;
  const only = doc.firstChild!;
  return only.isTextblock && only.content.size === 0;
}

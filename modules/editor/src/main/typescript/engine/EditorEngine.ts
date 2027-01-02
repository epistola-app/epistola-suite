// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * EditorEngine — the headless core of the editor.
 *
 * Owns the document state, derived indexes, command dispatch,
 * undo/redo, and change notification. Framework-agnostic.
 */

import type {
  TemplateDocument,
  NodeId,
  SlotId,
  PageSettings,
  EditorTheme,
  Node,
} from '../types/index.js';
import { type FieldPath, extractFieldPaths } from './schema-paths.js';
import { applySchemaDefaults } from '../schema-editor/examples/example-generation.js';
import type { JsonObject, JsonSchema } from '../schema-editor/types.js';
import { SYSTEM_PARAMETER_PATHS, SYSTEM_PARAM_MOCK_DATA } from './system-params.js';
import type { StyleRegistry } from '@epistola.app/epistola-catalog';
import { type DocumentIndexes, buildIndexes } from './indexes.js';
import {
  type AnyCommand,
  type CommandResult,
  applyCommand,
  changesLockedContent,
} from './commands.js';
import { UndoStack } from './undo.js';
import { type MarginTree, collapseMargins } from './margin-collapse.js';
import type { Change, ChangeContext } from './change.js';
import { CommandChange } from './command-change.js';
import { TextChange } from './text-change.js';
import type { TextChangeOps } from './undo.js';
import { type ComponentRegistry, type ScopeDeclaration, isPageBand } from './registry.js';
import type { JsonSchemaNode } from '../json-schema/schema-node.js';
import { type SchemaCursor, schemaRootCursor } from './schema-navigator.js';
import { materializeScopeDeclaration, type SchemaScopeEnvironment } from './schema-scopes.js';
import type { EditorFeatures, EditorFeatureFlag } from './feature-flags.js';
import { DEFAULT_LOCALE } from './locale.js';
import { deepFreeze } from './freeze.js';
import { defaultStyleRegistry } from './style-registry.js';
import { EventEmitter, type EngineEvents } from './events.js';
import {
  blockDefaultStyles,
  getInheritableKeys,
  resolveDocumentStyles,
  resolveNodeStyles,
  resolvePageSettings,
  resolvePresetStyles,
} from './styles.js';

/** Shared, so the contract-defaults cache also holds while no example is set. */
const NO_EXAMPLE_DATA: Record<string, unknown> = Object.freeze({});

// ---------------------------------------------------------------------------
// Engine
// ---------------------------------------------------------------------------

export class EditorEngine {
  private _doc: TemplateDocument;
  private _indexes: DocumentIndexes;
  private _events = new EventEmitter<EngineEvents>();
  private _undoStack: UndoStack;
  private _selectedNodeId: NodeId | null = null;
  readonly registry: ComponentRegistry;
  /**
   * Nothing changes the document: every command is refused. For a template that is shown but
   * cannot be changed here (a catalog supplied by Epistola, or a viewer without the author role);
   * the UI follows it, so it does not look editable.
   */
  readonly readOnly: boolean;
  readonly styleRegistry: StyleRegistry;
  private _theme: EditorTheme | undefined;
  private _resolvedDocStyles!: Record<string, unknown>;
  private _inheritableKeys: Set<string>;
  private _resolvedPageSettings!: PageSettings;

  private _dataModel: object | undefined;
  private _dataExamples: object[] | undefined;
  private _currentExampleIndex: number = 0;
  private _fieldPathsCache: FieldPath[] | undefined;
  private _contractDefaultsCache: { source: object; filled: Record<string, unknown> } | undefined;
  private _dataSchemaRoot: SchemaCursor | undefined;

  /**
   * Resolved feature state forwarded by the host. The contract is the
   * `EditorFeatures` interface; `isFeatureEnabled(flag)` is the typed boolean
   * read API and catches typos at the call site. Always defined; an unset
   * feature reads as disabled.
   */
  readonly features: Readonly<EditorFeatures>;

  /**
   * Effective BCP-47 locale for this editing session. Resolved by the host
   * (variant attribute `system.locale`/`locale` → tenant default → app
   * default — `TenantLocaleResolver.resolve(tenant, variantAttributes)`)
   * and forwarded so the editor's expression previews format dates with
   * the same locale the PDF render will use. Defaults to `"en-US"` when
   * the host doesn't supply one.
   */
  readonly locale: string;

  /** Generic component state store (e.g. table cell selection). */
  private _componentState = new Map<string, unknown>();

  /** PM EditorState cache for preserving history across delete/undo cycles. */
  private _pmStateCache = new Map<NodeId, unknown>();

  /** ChangeContext instance shared with all Change implementations. */
  private _changeCtx: ChangeContext;

  constructor(
    doc: TemplateDocument,
    registry: ComponentRegistry,
    options?: {
      theme?: EditorTheme;
      styleRegistry?: StyleRegistry;
      undoDepth?: number;
      dataModel?: object;
      dataExamples?: object[];
      features?: EditorFeatures;
      locale?: string;
      readOnly?: boolean;
    },
  ) {
    this.registry = registry;
    this.readOnly = options?.readOnly === true;
    this.styleRegistry = options?.styleRegistry ?? defaultStyleRegistry;
    this._theme = options?.theme;
    this._doc = deepFreeze(structuredClone(doc));
    this._indexes = buildIndexes(this._doc);
    this._undoStack = new UndoStack(options?.undoDepth ?? 100);
    this._inheritableKeys = getInheritableKeys(this.styleRegistry);
    this._dataModel = options?.dataModel;
    this._dataSchemaRoot = options?.dataModel
      ? schemaRootCursor(options.dataModel as JsonSchemaNode)
      : undefined;
    this._dataExamples = options?.dataExamples;
    this.features = Object.freeze({ ...options?.features });
    this.locale =
      options?.locale && options.locale.trim().length > 0 ? options.locale : DEFAULT_LOCALE;
    this._recomputeStyles();

    // Build the ChangeContext that Change implementations use
    this._changeCtx = {
      stack: this._undoStack,
      applySilent: (command: AnyCommand) => this._dispatchSilent(command),
      syncContent: (nodeId: NodeId, content: unknown) => {
        this.dispatch({ type: 'UpdateNodeProps', nodeId, props: { content } }, { skipUndo: true });
      },
      applySnapshot: (nodeId: NodeId, content: unknown) => {
        const command: AnyCommand = {
          type: 'UpdateNodeProps',
          nodeId,
          props: { content: content != null ? structuredClone(content) : null },
        };
        if (this._doc.nodes[nodeId]) this.dispatch(command, { skipUndo: true });
        else this._applyToKept(command);
      },
      undo: () => this.undo(),
      redo: () => this.redo(),
    };
  }

  // -----------------------------------------------------------------------
  // Events
  // -----------------------------------------------------------------------

  get events(): EventEmitter<EngineEvents> {
    return this._events;
  }

  // -----------------------------------------------------------------------
  // Feature flags
  // -----------------------------------------------------------------------

  /**
   * Returns true when the named flag is set to `true` on the engine.
   * The `flag` parameter is constrained to keys of `EditorFeatures`
   * so typos fail the compile rather than silently reading `undefined`.
   * Unset flags read as `false`.
   */
  isFeatureEnabled(flag: EditorFeatureFlag): boolean {
    return this.features[flag]?.enabled === true;
  }

  // -----------------------------------------------------------------------
  // Read-only accessors
  // -----------------------------------------------------------------------

  get doc(): TemplateDocument {
    return this._doc;
  }

  get indexes(): DocumentIndexes {
    return this._indexes;
  }

  get selectedNodeId(): NodeId | null {
    return this._selectedNodeId;
  }

  getNode(id: NodeId) {
    return this._doc.nodes[id];
  }

  getSlot(id: SlotId) {
    return this._doc.slots[id];
  }

  get theme(): EditorTheme | undefined {
    return this._theme;
  }

  get dataModel(): object | undefined {
    return this._dataModel;
  }

  get dataExamples(): object[] | undefined {
    return this._dataExamples;
  }

  get currentExampleIndex(): number {
    return this._currentExampleIndex;
  }

  /** The currently selected data example, or undefined if none. */
  get currentExample(): object | undefined {
    return this._dataExamples?.[this._currentExampleIndex];
  }

  /** Extracted field paths from the data model + system parameters, cached lazily. */
  get fieldPaths(): FieldPath[] {
    if (!this._fieldPathsCache) {
      const dataFields = this._dataModel ? extractFieldPaths(this._dataModel) : [];
      this._fieldPathsCache = [...dataFields, ...SYSTEM_PARAMETER_PATHS];
    }
    return this._fieldPathsCache;
  }

  /**
   * Get the current example's data, unwrapping the backend DataExample wrapper
   * format `{ id, name, data: {...} }` if present.
   *
   * A property the example leaves out is filled from the data contract's
   * `default`, as preview and generation fill it, so the canvas shows what the
   * document will. Always includes system parameter mock data (e.g.,
   * `sys.pages.current`) for expression preview in the editor. When no example
   * data is set, returns just the defaults and the system mock data.
   */
  getExampleData(): Record<string, unknown> {
    const example = this.currentExample as Record<string, unknown> | undefined;
    const data = example
      ? typeof example.id === 'string' && typeof example.data === 'object' && example.data !== null
        ? (example.data as Record<string, unknown>)
        : example
      : NO_EXAMPLE_DATA;
    return { ...this._withContractDefaults(data), ...SYSTEM_PARAM_MOCK_DATA };
  }

  /**
   * Cached per example object: the examples and the contract are fixed for the
   * engine's lifetime, and every expression chip asks on each refresh.
   */
  private _withContractDefaults(data: Record<string, unknown>): Record<string, unknown> {
    if (!this._dataModel) return data;
    if (this._contractDefaultsCache?.source !== data) {
      this._contractDefaultsCache = {
        source: data,
        filled: applySchemaDefaults(this._dataModel as JsonSchema, data as JsonObject, {
          includeOptional: true,
        }),
      };
    }
    return this._contractDefaultsCache.filled;
  }

  /**
   * Get all available variables at a specific position in the document tree.
   *
   * Returns template variables, scoped variables (from ancestor components with
   * scope providers), and system parameters in one array. The `scope` and `system`
   * flags on each FieldPath distinguish categories for UI grouping.
   *
   * Computed fresh on each call so prop changes take effect immediately.
   */
  getAvailableVariablesAt(nodeId: NodeId): FieldPath[] {
    const ancestorState = this._collectAncestorScopeState(nodeId);
    // A stencil's content does not see the template's data unless it reads it.
    const dataFields =
      this._dataModel && !ancestorState.isolated ? extractFieldPaths(this._dataModel) : [];
    const scopedFields = ancestorState.fields;
    const inPageBlock = this._isInsidePageBlock(nodeId);
    const sysParams = inPageBlock
      ? SYSTEM_PARAMETER_PATHS
      : SYSTEM_PARAMETER_PATHS.filter((fp) => !fp.pageOnly);
    return [...dataFields, ...scopedFields, ...sysParams];
  }

  /**
   * Get the evaluation context at a specific position in the document tree.
   *
   * Returns example data enriched with scoped variable values from ancestor
   * scope providers. Each ancestor scope receives the accumulated context from
   * its parents, enabling inner scopes to reference outer scope variables.
   */
  getEvaluationContextAt(nodeId: NodeId): Record<string, unknown> {
    return this._collectAncestorScopeState(nodeId, this.getExampleData()).evaluationContext ?? {};
  }

  /**
   * [getEvaluationContextAt], with a placeholder (`<name>`) for each parameter that has no value there.
   * For what shows a value and finds none; a condition or a loop would take a placeholder for a value.
   */
  getPlaceholderContextAt(nodeId: NodeId): Record<string, unknown> {
    return this._collectAncestorScopeState(nodeId, this.getExampleData()).placeholderContext ?? {};
  }

  /** Materialize a node's declarative scope against the real ancestor environment. */
  getScopeDeclarationAt(nodeId: NodeId, nodeOverride?: Node): ScopeDeclaration | null {
    const node = nodeOverride ?? this._doc.nodes[nodeId];
    if (!node) return null;
    const declaration = this.registry.get(node.type)?.scopeProvider?.(node, {});
    if (!declaration) return null;

    const ancestorState = this._collectAncestorScopeState(nodeId);
    const materialized = materializeScopeDeclaration(declaration, ancestorState.environment);
    return { ...declaration, variables: materialized.variables };
  }

  /** Check if a node is inside a page header or footer (or is one itself). */
  private _isInsidePageBlock(nodeId: NodeId): boolean {
    const node = this._doc.nodes[nodeId];
    if (node && isPageBand(node.type)) return true;
    let current: NodeId | undefined = this._indexes.parentNodeByNodeId.get(nodeId);
    while (current !== undefined) {
      const ancestor = this._doc.nodes[current];
      if (ancestor && isPageBand(ancestor.type)) return true;
      current = this._indexes.parentNodeByNodeId.get(current);
    }
    return false;
  }

  /**
   * Collect scoped fields, schema bindings and preview data from all ancestors. A lexical scope (a
   * stencil instance) saves what was in scope where it opens; isolated, its content starts again
   * from `sys` alone. A slot that restores the scope (a placeholder's fill) goes back to what was
   * saved, with the enclosing scope's data passed under a name when the node says so.
   */
  private _collectAncestorScopeState(
    nodeId: NodeId,
    evaluationContext?: Record<string, unknown>,
  ): {
    fields: FieldPath[];
    environment: SchemaScopeEnvironment;
    evaluationContext?: Record<string, unknown>;
    placeholderContext?: Record<string, unknown>;
    isolated: boolean;
  } {
    interface ScopeState {
      fields: FieldPath[];
      environment: SchemaScopeEnvironment;
      data?: Record<string, unknown>;
      /** [data], with a placeholder for each value that is missing. */
      shown?: Record<string, unknown>;
      isolated: boolean;
    }
    let state: ScopeState = {
      fields: [],
      environment: { dataRoot: this._dataSchemaRoot, bindings: {} },
      data: evaluationContext,
      shown: evaluationContext,
      isolated: false,
    };
    /** Per open lexical scope: what was in scope where it opened, and the data it added. */
    const opened: Array<{
      outer: ScopeState;
      own?: Record<string, unknown>;
      ownShown?: Record<string, unknown>;
    }> = [];

    const path = this._getAncestorsRootToNode(nodeId);
    path.forEach((ancestorId, i) => {
      const node = this._doc.nodes[ancestorId];
      if (!node) return;
      const def = this.registry.get(node.type);
      const scope = def?.scopeProvider?.(node, { evaluationContext: state.data });
      if (scope) {
        const own = scope.evaluationData;
        const ownShown = scope.placeholderData ?? own;
        if (scope.lexical) {
          opened.push({ outer: state, own, ownShown });
          if (scope.lexical.isolated) {
            const sys = state.data?.sys;
            const kept = state.data === undefined ? undefined : sys === undefined ? {} : { sys };
            state = {
              fields: [],
              environment: { dataRoot: undefined, bindings: {} },
              data: kept,
              shown: kept,
              isolated: true,
            };
          }
        }
        const materialized = materializeScopeDeclaration(scope, state.environment);
        state = {
          fields: [...state.fields, ...materialized.variables],
          environment: materialized.environment,
          data: own ? { ...state.data, ...own } : state.data,
          shown: ownShown ? { ...state.shown, ...ownShown } : state.shown,
          isolated: state.isolated,
        };
      }
      const restore = def?.restoresScope;
      if (restore && opened.length > 0) {
        const next = path[i + 1] ?? nodeId;
        const slotId = this._indexes.parentSlotByNodeId.get(next);
        if (slotId && this._doc.slots[slotId]?.name === restore.slot) {
          const enclosing = opened.pop()!;
          const passAs = restore.passAs?.(node);
          const { outer, own, ownShown } = enclosing;
          const passed = passAs ? Object.values(own ?? {})[0] : undefined;
          state =
            passAs && passed !== undefined
              ? {
                  ...outer,
                  data: { ...outer.data, [passAs]: passed },
                  shown: { ...outer.shown, [passAs]: Object.values(ownShown ?? {})[0] },
                }
              : outer;
        }
      }
    });
    return {
      fields: state.fields,
      environment: state.environment,
      evaluationContext: state.data,
      placeholderContext: state.shown,
      isolated: state.isolated,
    };
  }

  /** Get ancestors of nodeId ordered root-to-node (excluding nodeId itself). */
  private _getAncestorsRootToNode(nodeId: NodeId): NodeId[] {
    const ancestors: NodeId[] = [];
    let current: NodeId | undefined = this._indexes.parentNodeByNodeId.get(nodeId);
    while (current !== undefined) {
      ancestors.unshift(current);
      current = this._indexes.parentNodeByNodeId.get(current);
    }
    return ancestors;
  }

  /** Switch the active data example by index. Notifies example listeners. */
  setCurrentExample(index: number): void {
    if (index === this._currentExampleIndex) return;
    if (!this._dataExamples || index < 0 || index >= this._dataExamples.length) return;
    this._currentExampleIndex = index;
    const example = this._dataExamples[index];
    this._events.emit('example:change', { index, example });
  }

  get resolvedDocStyles(): Record<string, unknown> {
    return this._resolvedDocStyles;
  }

  get resolvedPageSettings(): PageSettings {
    return this._resolvedPageSettings;
  }

  /** Resolve a single node's final styles through the full cascade. */
  getResolvedNodeStyles(nodeId: NodeId): Record<string, unknown> {
    return collapseMargins(nodeId, this._marginTree(), this._resolveOwnNodeStyles(nodeId));
  }

  /** The tree the margin collapse reads: each node's styles before collapsing, its children and parent. */
  private _marginTree(): MarginTree {
    return {
      ownStyles: (id) => this._resolveOwnNodeStyles(id as NodeId),
      type: (id) => this._doc.nodes[id as NodeId]?.type,
      children: (id) =>
        (this._doc.nodes[id as NodeId]?.slots ?? []).flatMap(
          (slotId) => this._doc.slots[slotId]?.children ?? [],
        ),
      parent: (id) => this._indexes.parentNodeByNodeId.get(id as NodeId),
      spacingUnit: this._theme?.spacingUnit ?? 4,
    };
  }

  private _resolveOwnNodeStyles(nodeId: NodeId): Record<string, unknown> {
    const node = this._doc.nodes[nodeId];
    if (!node) return {};

    const def = this.registry.get(node.type);
    const presetStyles = resolvePresetStyles(this._theme?.blockStylePresets, node.stylePreset);
    return resolveNodeStyles(
      this._resolvedDocStyles,
      this._inheritableKeys,
      presetStyles,
      node.styles,
      blockDefaultStyles(
        node.type,
        def?.defaultStyles,
        this._theme?.defaultBlockStyles as Record<string, unknown> | null | undefined,
      ),
    );
  }

  /** Update the theme (e.g. when loading a different theme). */
  setTheme(theme: EditorTheme | undefined): void {
    this._theme = theme;
    this._recomputeStyles();
    this._notify(false);
  }

  private _recomputeStyles(): void {
    this._resolvedDocStyles = resolveDocumentStyles(
      this._theme?.documentStyles as Record<string, unknown> | undefined,
      this._doc.documentStylesOverride as Record<string, unknown> | undefined,
    );
    this._resolvedPageSettings = resolvePageSettings(
      this._theme?.pageSettings as PageSettings | undefined,
      this._doc.pageSettingsOverride,
    );
  }

  // -----------------------------------------------------------------------
  // Selection
  // -----------------------------------------------------------------------

  selectNode(nodeId: NodeId | null): void {
    if (this._selectedNodeId === nodeId) return;
    this._selectedNodeId = nodeId;
    this._events.emit('selection:change', { nodeId });
  }

  /**
   * Compute the best next selection when removing a node.
   * Preference: next sibling -> previous sibling -> parent node -> null.
   */
  getNextSelectionAfterRemove(nodeId: NodeId): NodeId | null {
    if (nodeId === this._doc.root) return null;

    const parentSlotId = this._indexes.parentSlotByNodeId.get(nodeId);
    if (!parentSlotId) return null;
    const parentSlot = this._doc.slots[parentSlotId];
    if (!parentSlot) return null;

    const index = parentSlot.children.indexOf(nodeId);
    if (index < 0) return null;

    const nextSibling = parentSlot.children[index + 1];
    if (nextSibling) return nextSibling;

    const previousSibling = parentSlot.children[index - 1];
    if (previousSibling) return previousSibling;

    return this._indexes.parentNodeByNodeId.get(nodeId) ?? null;
  }

  // -----------------------------------------------------------------------
  // Component state (generic key-value store for component-specific state)
  // -----------------------------------------------------------------------

  /** Set component state and emit a change event. */
  setComponentState(key: string, value: unknown): void {
    this._componentState.set(key, value);
    this._events.emit('component-state:change', { key, value });
  }

  /** Get component state by key. */
  getComponentState<T>(key: string): T | undefined {
    return this._componentState.get(key) as T | undefined;
  }

  // -----------------------------------------------------------------------
  // Command dispatch
  // -----------------------------------------------------------------------

  /**
   * Dispatch a command, updating the document state.
   * Returns the result including any inverse command for undo.
   *
   * @param options.skipUndo — if true, do not push to undo stack (used by
   *   external components that manage their own undo, e.g. ProseMirror).
   * @param options.bypassLock — if true, skip the slot-lock check that
   *   normally rejects mutations targeting locked slots. Used by domain
   *   code (e.g. the stencil inspector) that legitimately needs to swap
   *   the content of a locked subtree (Discard / Upgrade flows). The
   *   engine doesn't know *why* a caller bypasses; it just offers the
   *   mechanism.
   */
  dispatch(
    command: AnyCommand,
    options?: { skipUndo?: boolean; bypassLock?: boolean },
  ): CommandResult {
    if (this.readOnly) return { ok: false, error: 'This template cannot be changed here' };
    const result = applyCommand(this._doc, this._indexes, command, this.registry, {
      bypassLock: options?.bypassLock,
    });

    if (result.ok) {
      this._doc = deepFreeze(result.doc);
      if (result.structureChanged) {
        this._indexes = buildIndexes(this._doc);
      }
      this._recomputeStyles();

      if (!options?.skipUndo && result.inverse) {
        this._undoStack.push(new CommandChange(result.inverse));
      }

      this._notify(result.structureChanged, command.type, command);
    }

    return result;
  }

  /**
   * Push a TextChange entry onto the undo stack. Called by the text editor
   * on the first doc-changing PM transaction of a new editing session.
   * Clears the redo stack (new action invalidates redo history).
   */
  pushTextChange(entry: TextChange): void {
    this._undoStack.push(entry);
  }

  /** Peek at the top of the undo stack (used by text editor to check current session). */
  peekUndo(): Change | undefined {
    return this._undoStack.peekUndo();
  }

  /**
   * Dispatch a command without recording it in the undo stack.
   * Used internally by undo/redo via ChangeContext.
   *
   * Lock checks are bypassed: the original command that produced this
   * inverse was already validated (or was itself a deliberate bypass),
   * so replaying it must also be allowed. A change to content that was
   * locked since is not replayed at all: {@link undo} passes over it.
   */
  private _dispatchSilent(command: AnyCommand): CommandResult {
    const result = applyCommand(this._doc, this._indexes, command, this.registry, {
      bypassLock: true,
    });

    if (result.ok) {
      this._doc = deepFreeze(result.doc);
      if (result.structureChanged) {
        this._indexes = buildIndexes(this._doc);
      }
      this._recomputeStyles();
      this._notify(result.structureChanged, command.type, command);
      return result;
    }

    return this._applyToKept(command) ?? result;
  }

  /** Applies [command] to content a block keeps out of the document, see `applyToKept`; null when none does. */
  private _applyToKept(command: AnyCommand): CommandResult | null {
    for (const definition of this.registry.all()) {
      const result = definition.applyToKept?.(command, (doc, c) =>
        applyCommand(doc, buildIndexes(doc), c, this.registry, { bypassLock: true }),
      );
      if (result) return result;
    }
    return null;
  }

  // -----------------------------------------------------------------------
  // Undo / redo
  // -----------------------------------------------------------------------

  /**
   * Take back the last change. One made to content that is locked now is no longer this document's
   * to take back (a stencil edited in place, stored since): it is dropped, and the one before it is
   * taken back instead.
   */
  undo(): boolean {
    let change = this._undoStack.peekUndo();
    while (change && this._changesLocked(change)) {
      this._undoStack.popUndo();
      change = this._undoStack.peekUndo();
    }
    if (!change) return false;
    return change.undoStep(this._changeCtx);
  }

  /** Make the last change taken back again, passing over locked content as {@link undo} does. */
  redo(): boolean {
    let change = this._undoStack.peekRedo();
    while (change && this._changesLocked(change)) {
      this._undoStack.popRedo();
      change = this._undoStack.peekRedo();
    }
    if (!change) return false;
    return change.redoStep(this._changeCtx);
  }

  get canUndo(): boolean {
    return this._undoStack.canUndo && this._anyUnlocked(this._undoStack.undoEntries());
  }

  get canRedo(): boolean {
    return this._undoStack.canRedo && this._anyUnlocked(this._undoStack.redoEntries());
  }

  private _anyUnlocked(changes: Iterable<Change>): boolean {
    for (const change of changes) if (!this._changesLocked(change)) return true;
    return false;
  }

  private _changesLocked(change: Change): boolean {
    const command: AnyCommand | null =
      change instanceof CommandChange
        ? change.command
        : change instanceof TextChange
          ? { type: 'UpdateNodeProps', nodeId: change.nodeId, props: {} }
          : null;
    return (
      command !== null && changesLockedContent(this._doc, this._indexes, command, this.registry)
    );
  }

  // -----------------------------------------------------------------------
  // PM state cache (Phase 2: preserve history across delete/undo)
  // -----------------------------------------------------------------------

  /** Cache a PM EditorState when a text block is disconnected. */
  cachePmState(nodeId: NodeId, state: unknown): void {
    this._pmStateCache.set(nodeId, state);
  }

  /** Retrieve and consume a cached PM EditorState (one-time use). */
  getCachedPmState(nodeId: NodeId): unknown | undefined {
    const state = this._pmStateCache.get(nodeId);
    if (state) this._pmStateCache.delete(nodeId);
    return state;
  }

  /**
   * Revive TextChange entries that reference a given nodeId by reconnecting
   * their ops. Called when a text editor reconnects after a delete/undo cycle.
   */
  reviveTextChangeOps(nodeId: NodeId, ops: TextChangeOps): void {
    for (const entry of this._undoStack.undoEntries()) {
      if (
        entry instanceof TextChange &&
        entry.nodeId === nodeId &&
        (!entry.ops || !entry.ops.isAlive())
      ) {
        entry.ops = ops;
      }
    }
    for (const entry of this._undoStack.redoEntries()) {
      if (
        entry instanceof TextChange &&
        entry.nodeId === nodeId &&
        (!entry.ops || !entry.ops.isAlive())
      ) {
        entry.ops = ops;
      }
    }
  }

  // -----------------------------------------------------------------------
  // Replace document (e.g., loading a new template)
  // -----------------------------------------------------------------------

  replaceDocument(doc: TemplateDocument, commandType: string = 'ReplaceDocument'): void {
    this._doc = deepFreeze(structuredClone(doc));
    this._indexes = buildIndexes(this._doc);
    this._recomputeStyles();
    this._undoStack.clear();
    this._pmStateCache.clear();
    this._componentState.clear();
    this._selectedNodeId = null;
    this._notify(true, commandType);
  }

  // -----------------------------------------------------------------------
  // Subscription
  // -----------------------------------------------------------------------

  private _notify(structureChanged: boolean, commandType?: string, command?: unknown): void {
    this._events.emit('doc:change', {
      doc: this._doc,
      indexes: this._indexes,
      structureChanged,
      commandType,
      command,
    });
  }
}

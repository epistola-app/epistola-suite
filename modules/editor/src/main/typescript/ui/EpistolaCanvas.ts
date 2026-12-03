// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { LitElement, html, nothing } from 'lit';
import { customElement, property, state } from 'lit/decorators.js';
import { repeat } from 'lit/directives/repeat.js';
import { styleMap } from 'lit/directives/style-map.js';
import {
  draggable,
  dropTargetForElements,
} from '@atlaskit/pragmatic-drag-and-drop/element/adapter';
import {
  attachClosestEdge,
  extractClosestEdge,
} from '@atlaskit/pragmatic-drag-and-drop-hitbox/closest-edge';
import type { TemplateDocument, NodeId, SlotId } from '../types/index.js';
import type { EditorEngine } from '../engine/EditorEngine.js';
import type { SlotRenderOptions } from '../engine/registry.js';
import { isDragData, isBlockDrag, type DragData } from '../dnd/types.js';
import { resolveDropOnBlockEdge, canDropHere, type Edge } from '../dnd/drop-logic.js';
import { handleDrop } from '../dnd/drop-handler.js';
import { isSlotLocked } from '../engine/locks.js';
import { icon } from './icons.js';
import { EDITOR_UI_ANCHORS } from './editor-ui-anchors.js';
import { isCollapsible, countChildren } from './collapse.js';
import { toStyleMap, DEFAULT_SPACING_UNIT_PT } from './style-css.js';
import type { EpistolaTextEditor, TextEditorFocusOptions } from './EpistolaTextEditor.js';
import './EpistolaTextEditor.js';

const TEXT_SELECTION_DRAG_THRESHOLD_PX = 4;

@customElement('epistola-canvas')
export class EpistolaCanvas extends LitElement {
  override createRenderRoot() {
    return this;
  }

  @property({ attribute: false }) engine?: EditorEngine;
  @property({ attribute: false }) doc?: TemplateDocument;
  @property({ attribute: false }) selectedNodeId: NodeId | null = null;
  @property({ type: Boolean }) cleanMode = false;

  @state() private _collapsedNodes = new Set<NodeId>();

  private _dndCleanup: (() => void) | null = null;
  private _unsubComponentState?: () => void;
  private _subscribedEngine?: EditorEngine;
  private _textPointerDown: { nodeId: NodeId; x: number; y: number; textHadFocus: boolean } | null =
    null;
  /** The block whose own header the pointer went down on: selected on click, its text not focused. */
  private _headerPointerDown: NodeId | null = null;

  private get _spacingUnit(): number {
    return this.engine?.theme?.spacingUnit ?? DEFAULT_SPACING_UNIT_PT;
  }

  private _handleSelect(e: Event, nodeId: NodeId) {
    // Read-only blocks (parent slot locked, no editable: true breaking the
    // chain) are pass-through: don't select, don't stop propagation. The
    // click bubbles up so the nearest unlocked ancestor gets selected.
    if (this._isInLockedSlot(nodeId)) return;
    e.stopPropagation();
    this.engine?.selectNode(nodeId);
    // The header is the block's handle (select, delete, drag): it does not start typing, and text
    // selected before is let go rather than left highlighted.
    if (this._headerPointerDown === nodeId) {
      this._headerPointerDown = null;
      this._textPointerDown = null;
      this._releaseTextEditor(nodeId);
      return;
    }
    const mouseEvent = e as MouseEvent;
    const pointerDown = this._textPointerDown;
    const pressedHere = pointerDown?.nodeId === nodeId;
    const wasTextDrag =
      pressedHere &&
      (Math.abs(mouseEvent.clientX - pointerDown.x) > TEXT_SELECTION_DRAG_THRESHOLD_PX ||
        Math.abs(mouseEvent.clientY - pointerDown.y) > TEXT_SELECTION_DRAG_THRESHOLD_PX);
    // A click only collapses a selection left from before, on its way into the text. A double or
    // triple click, a Shift+click, or a click in text already being typed in is the browser's and
    // ProseMirror's own: collapsing it a frame later undid the word, paragraph or extended
    // selection it had just made (#1507).
    const selectsText =
      wasTextDrag ||
      mouseEvent.detail > 1 ||
      mouseEvent.shiftKey ||
      (pressedHere && pointerDown.textHadFocus);
    this._textPointerDown = null;
    this._maybeFocusTextEditor(nodeId, { collapseSelection: !selectsText });
  }

  private _handleTextPointerDown(e: MouseEvent, nodeId: NodeId): void {
    this._textPointerDown = null;
    // Pressed on this block's own header (not a nested block's)? Then focus and click select it
    // without focusing its text. Set before focus, which follows mousedown.
    const header = (e.target as Element | null)?.closest?.('.canvas-block-header');
    if (header && header.closest('.canvas-block')?.getAttribute('data-node-id') === nodeId) {
      this._headerPointerDown = nodeId;
    } else if (this._headerPointerDown === nodeId) {
      this._headerPointerDown = null;
    }
    if (e.button !== 0 || this._isInLockedSlot(nodeId)) return;
    if (this.doc?.nodes[nodeId]?.type !== 'text') return;
    // Read before the press moves focus: was this block's text already the one being typed in?
    const active = this.ownerDocument?.activeElement ?? null;
    const textHadFocus =
      !!active &&
      !!this.querySelector(
        `.canvas-block[data-node-id="${nodeId}"] epistola-text-editor .ProseMirror`,
      )?.contains(active);
    this._textPointerDown = { nodeId, x: e.clientX, y: e.clientY, textHadFocus };
  }

  private _handleCanvasClick() {
    this._textPointerDown = null;
    this.engine?.selectNode(null);
  }

  private _handleDeleteBlock(nodeId: NodeId) {
    if (!this.engine) return;
    if (this._collapsedNodes.has(nodeId)) {
      const next = new Set(this._collapsedNodes);
      next.delete(nodeId);
      this._collapsedNodes = next;
    }
    this.engine.dispatch({ type: 'RemoveNode', nodeId });
    this.engine.selectNode(null);
  }

  private _handleFocus(nodeId: NodeId) {
    if (this._isInLockedSlot(nodeId)) return;
    this.engine?.selectNode(nodeId);
    // Focused by a press on its header: selected, but its text is not where typing starts.
    if (this._headerPointerDown === nodeId) return;
    this._maybeFocusTextEditor(nodeId);
  }

  private _isInLockedSlot(nodeId: NodeId): boolean {
    if (!this.engine || !this.doc) return false;
    const parentSlotId = this.engine.indexes.parentSlotByNodeId.get(nodeId);
    if (!parentSlotId) return false;
    return isSlotLocked(this.doc, parentSlotId, this.engine.indexes, this.engine.registry);
  }

  private _releaseTextEditor(nodeId: NodeId) {
    if (this.doc?.nodes[nodeId]?.type !== 'text') return;
    this.querySelector<EpistolaTextEditor>(
      `.canvas-block[data-node-id="${nodeId}"] epistola-text-editor`,
    )?.releaseText();
  }

  private _maybeFocusTextEditor(nodeId: NodeId, options: TextEditorFocusOptions = {}) {
    const doc = this.doc;
    if (!doc) return;
    const node = doc.nodes[nodeId];
    if (!node || node.type !== 'text') return;

    requestAnimationFrame(() => {
      const blockEl = this.querySelector<HTMLElement>(`.canvas-block[data-node-id="${nodeId}"]`);
      const textEditor = blockEl?.querySelector<EpistolaTextEditor>('epistola-text-editor');
      if (!textEditor) return;
      textEditor.focusEditor(options);
    });
  }

  override updated() {
    this._dndCleanup?.();
    this._dndCleanup = this._setupDnD();

    // Subscribe to component state changes (e.g. table cell selection) so the
    // canvas re-renders when state is updated from within renderCanvas hooks.
    if (this.engine && this.engine !== this._subscribedEngine) {
      this._unsubComponentState?.();
      this._subscribedEngine = this.engine;
      this._unsubComponentState = this.engine.events.on('component-state:change', () => {
        this.requestUpdate();
      });
    }
  }

  override disconnectedCallback() {
    this._dndCleanup?.();
    this._dndCleanup = null;
    this._unsubComponentState?.();
    super.disconnectedCallback();
  }

  // ---------------------------------------------------------------------------
  // DnD setup
  // ---------------------------------------------------------------------------

  private _setupDnD(): (() => void) | null {
    // A read-only template's blocks are not dragged anywhere, nor dropped onto.
    if (!this.engine || !this.doc || this.engine.readOnly) return null;

    const cleanups: (() => void)[] = [];

    // Setup drag sources on canvas blocks (skip root)
    const blocks = this.querySelectorAll<HTMLElement>('.canvas-block[data-node-id]');
    for (const blockEl of blocks) {
      const nodeId = blockEl.dataset.nodeId as NodeId | undefined;
      if (!nodeId || nodeId === this.doc.root) continue;

      const node = this.doc.nodes[nodeId];
      if (!node) continue;

      // Drag source
      cleanups.push(
        draggable({
          element: blockEl,
          dragHandle: this.cleanMode
            ? blockEl
            : (blockEl.querySelector<HTMLElement>('.canvas-block-header') ?? blockEl),
          getInitialData: (): DragData => ({
            source: 'block',
            nodeId,
            blockType: node.type,
          }),
          onDragStart: () => blockEl.classList.add('dragging'),
          onDrop: () => blockEl.classList.remove('dragging'),
        }),
      );

      // Drop target on each block (edge detection for inserting before/after in parent slot)
      cleanups.push(
        dropTargetForElements({
          element: blockEl,
          getData: ({ input, element }) =>
            attachClosestEdge({ nodeId }, { element, input, allowedEdges: ['top', 'bottom'] }),
          canDrop: ({ source }) => {
            const dragData = source.data;
            if (!isDragData(dragData)) return false;

            // Can't drop a block on itself
            if (isBlockDrag(dragData) && dragData.nodeId === nodeId) return false;

            // Resolve parent slot of this block via DOM
            const slotEl = blockEl.closest<HTMLElement>('[data-slot-id]');
            const parentSlotId = slotEl?.dataset.slotId as SlotId | undefined;
            if (!parentSlotId) return false;

            return canDropHere(
              dragData,
              parentSlotId,
              this.doc!,
              this.engine!.indexes,
              this.engine!.registry,
            );
          },
          onDragEnter: ({ self, location }) => {
            // Only show edge indicator if this block is the innermost drop target.
            // A nested slot (inside this block) takes priority.
            if (location.current.dropTargets[0]?.element !== blockEl) return;
            const edge = extractClosestEdge(self.data);
            if (edge === 'top' || edge === 'bottom') {
              blockEl.setAttribute('data-drop-edge', edge);
            }
          },
          onDrag: ({ self, location }) => {
            if (location.current.dropTargets[0]?.element !== blockEl) {
              blockEl.removeAttribute('data-drop-edge');
              return;
            }
            const edge = extractClosestEdge(self.data);
            if (edge === 'top' || edge === 'bottom') {
              blockEl.setAttribute('data-drop-edge', edge);
            }
          },
          onDragLeave: () => {
            blockEl.removeAttribute('data-drop-edge');
          },
          onDrop: ({ self, source, location }) => {
            blockEl.removeAttribute('data-drop-edge');

            // If a deeper target (nested slot) is innermost, skip — it handles the drop
            if (location.current.dropTargets[0]?.element !== blockEl) return;

            const dragData = source.data;
            if (!isDragData(dragData)) return;

            const edge = extractClosestEdge(self.data) as Edge | null;
            if (!edge) return;

            const dropLocation = resolveDropOnBlockEdge(
              nodeId,
              edge,
              this.doc!,
              this.engine!.indexes,
            );
            if (!dropLocation) return;

            this._handleDrop(dragData, dropLocation.targetSlotId, dropLocation.index);
          },
        }),
      );
    }

    // Setup drop targets on ALL slots (empty and non-empty).
    // Empty slots accept drops at index 0.
    // Non-empty slots accept drops in the empty space below children (append).
    const slots = this.querySelectorAll<HTMLElement>('.canvas-slot[data-slot-id]');
    for (const slotEl of slots) {
      const slotId = slotEl.dataset.slotId as SlotId | undefined;
      if (!slotId) continue;

      const slot = this.doc.slots[slotId];
      if (!slot) continue;

      cleanups.push(
        dropTargetForElements({
          element: slotEl,
          canDrop: ({ source }) => {
            const dragData = source.data;
            if (!isDragData(dragData)) return false;
            return canDropHere(
              dragData,
              slotId,
              this.doc!,
              this.engine!.indexes,
              this.engine!.registry,
            );
          },
          onDragEnter: ({ location }) => {
            if (location.current.dropTargets[0]?.element === slotEl) {
              slotEl.classList.add('drag-over');
            }
          },
          onDrag: ({ location }) => {
            if (location.current.dropTargets[0]?.element === slotEl) {
              slotEl.classList.add('drag-over');
            } else {
              slotEl.classList.remove('drag-over');
            }
          },
          onDragLeave: () => {
            slotEl.classList.remove('drag-over');
          },
          onDrop: ({ source, location }) => {
            slotEl.classList.remove('drag-over');

            // Only handle if this slot is the innermost target.
            // If a child block is innermost, its edge handler takes care of it.
            if (location.current.dropTargets[0]?.element !== slotEl) return;

            const dragData = source.data;
            if (!isDragData(dragData)) return;

            // Append at end of slot
            const currentSlot = this.doc!.slots[slotId];
            const index = currentSlot ? currentSlot.children.length : 0;
            this._handleDrop(dragData, slotId, index);
          },
        }),
      );
    }

    return () => cleanups.forEach((fn) => fn());
  }

  // ---------------------------------------------------------------------------
  // Drop handler
  // ---------------------------------------------------------------------------

  private _handleDrop(dragData: DragData, targetSlotId: SlotId, index: number) {
    if (!this.engine) return;
    handleDrop(this.engine, dragData, targetSlotId, index);
  }

  // ---------------------------------------------------------------------------
  // Collapse
  // ---------------------------------------------------------------------------

  private _handleToggleCollapse(e: Event, nodeId: NodeId) {
    e.stopPropagation();
    const next = new Set(this._collapsedNodes);
    if (next.has(nodeId)) {
      next.delete(nodeId);
    } else {
      next.add(nodeId);
    }
    this._collapsedNodes = next;
  }

  private _isCollapsible(nodeId: NodeId): boolean {
    return this.doc ? isCollapsible(this.doc, nodeId) : false;
  }

  private _countChildren(nodeId: NodeId): number {
    return this.doc ? countChildren(this.doc, nodeId) : 0;
  }

  // ---------------------------------------------------------------------------
  // Render
  // ---------------------------------------------------------------------------

  override render() {
    if (!this.doc || !this.engine) {
      return html`<div class="editor-empty">No document</div>`;
    }

    const pageSettings = this.engine.resolvedPageSettings;
    const pageStyle: Record<string, string> = {};
    if (pageSettings.backgroundColor) {
      pageStyle.backgroundColor = pageSettings.backgroundColor;
    }

    return html`
      <div
        class="epistola-canvas ${this.cleanMode ? 'clean-mode' : ''}"
        @click=${this._handleCanvasClick}
      >
        <div class="canvas-page" style=${styleMap(pageStyle)}>
          ${this._renderNodeChildren(this.doc.root)}
        </div>
      </div>
    `;
  }

  private _renderNodeChildren(nodeId: NodeId): unknown {
    const doc = this.doc!;
    const node = doc.nodes[nodeId];
    if (!node) return nothing;

    if (node.slots.length === 0) {
      // Leaf node
      return this._renderLeafNode(nodeId);
    }

    return html` ${node.slots.map((slotId) => this._renderSlot(slotId))} `;
  }

  /**
   * One slot: its blocks, or a drop hint when empty. A block drawing its own canvas may pass
   * `emptyHint` when it labels the slot itself, as the conditional does (#1511); otherwise a slot
   * of a block with several shows its name.
   */
  private _renderSlot(slotId: SlotId, options?: SlotRenderOptions): unknown {
    const doc = this.doc!;
    const slot = doc.slots[slotId];
    if (!slot) return nothing;

    const parentNode = doc.nodes[slot.nodeId];
    const isMultiSlot = parentNode && parentNode.slots.length > 1;

    return html`
      <div
        class="canvas-slot ${slot.children.length === 0 ? 'empty' : ''}"
        data-slot-id=${slotId}
        data-slot-name=${slot.name}
      >
        ${
          slot.children.length === 0
            ? html`<span class="canvas-slot-hint"
                >${options?.emptyHint ?? (isMultiSlot ? slot.name : 'Drop blocks here')}</span
              >`
            : repeat(
                slot.children,
                (childId) => childId,
                (childId) => this._renderBlock(childId),
              )
        }
      </div>
    `;
  }

  private _renderBlock(nodeId: NodeId): unknown {
    const doc = this.doc!;
    const node = doc.nodes[nodeId];
    if (!node) return nothing;

    const isSelected = this.selectedNodeId === nodeId;
    const def = this.engine!.registry.get(node.type);
    const label = def?.getLabel?.(node, this.engine!) ?? def?.label ?? node.type;
    const hint = def?.getHint?.(node, this.engine!);
    const collapsible = this._isCollapsible(nodeId);
    const collapsed = collapsible && this._collapsedNodes.has(nodeId);
    // Read-only blocks (whose parent slot is locked) get no tabindex so they
    // can't be reached via tab or click-focus. The same lock check gates the
    // click/focus handlers in `_handleSelect` / `_handleFocus` so clicks bubble
    // through to the nearest unlocked ancestor.
    const isInLockedSlot = this._isInLockedSlot(nodeId);

    // Resolve styles through the full cascade, filtered by component's applicable styles
    const resolvedStyles = this.engine!.getResolvedNodeStyles(nodeId);
    const applicableStyles = def?.applicableStyles;
    const filteredStyles = filterByApplicableStyles(resolvedStyles, applicableStyles);
    const contentStyle = toStyleMap(filteredStyles, this._spacingUnit);

    return html`
      <div
        class="canvas-block ${isSelected ? 'selected' : ''} ${collapsed ? 'collapsed' : ''}"
        data-testid="canvas-block"
        data-editor-anchor="${EDITOR_UI_ANCHORS.canvasBlock}${
          isSelected ? ` ${EDITOR_UI_ANCHORS.selectedBlock}` : ''
        }"
        data-node-id=${nodeId}
        data-block-label=${label}
        tabindex=${isInLockedSlot ? nothing : '0'}
        @mousedown=${(e: MouseEvent) => this._handleTextPointerDown(e, nodeId)}
        @click=${(e: Event) => this._handleSelect(e, nodeId)}
        @focus=${() => this._handleFocus(nodeId)}
      >
        <!-- Block header -->
        <div class="canvas-block-header">
          ${
            collapsible
              ? html`
                  <button
                    class="canvas-block-collapse"
                    title="${collapsed ? 'Expand' : 'Collapse'}"
                    @click=${(e: Event) => this._handleToggleCollapse(e, nodeId)}
                  >
                    ${icon('chevron-right', 14)}
                  </button>
                `
              : nothing
          }
          <span class="canvas-block-label">${label}</span>
          ${
            hint
              ? html`<span
                  class="canvas-block-hint ${hint.tone}"
                  data-testid="canvas-block-hint"
                  role="img"
                  title=${hint.text}
                  aria-label=${hint.text}
                  >${icon(hint.tone === 'warning' ? 'triangle-alert' : 'info', 12)}</span
                >`
              : nothing
          }
          ${
            collapsed
              ? html`<span class="canvas-block-child-count"
                  >${(() => {
                    const count = this._countChildren(nodeId);
                    return count === 0 ? 'empty' : `${count} blocks`;
                  })()}</span
                >`
              : nothing
          }
          ${
            isSelected && !this.engine?.readOnly
              ? html`
                  <button
                    class="canvas-block-delete"
                    title="Delete block"
                    @click=${(e: Event) => {
                      e.stopPropagation();
                      this._handleDeleteBlock(nodeId);
                    }}
                  >
                    ${icon('trash-2', 14)}
                  </button>
                `
              : nothing
          }
        </div>

        <!-- Block content area (hidden when collapsed) -->
        ${
          collapsed
            ? nothing
            : html`
                <div
                  class="canvas-block-content ${node.type === 'text' ? 'text-type' : ''}"
                  style=${styleMap(contentStyle)}
                >
                  ${this._renderBlockContent(nodeId)}
                </div>
              `
        }
      </div>
    `;
  }

  private _renderBlockContent(nodeId: NodeId): unknown {
    const doc = this.doc!;
    const node = doc.nodes[nodeId];
    if (!node) return nothing;

    // Delegate to component's renderCanvas hook if present (checked first so
    // leaf components like image can provide custom rendering)
    const def = this.engine!.registry.get(node.type);
    if (def?.renderCanvas) {
      return def.renderCanvas({
        node,
        doc,
        engine: this.engine!,
        renderSlot: (slotId: SlotId, options?: SlotRenderOptions) =>
          this._renderSlot(slotId, options),
        selectedNodeId: this.selectedNodeId,
      });
    }

    // For leaf nodes with no slots, show a content placeholder
    if (node.slots.length === 0) {
      return this._renderLeafNode(nodeId);
    }

    // Default: render all slots
    return html` ${node.slots.map((slotId) => this._renderSlot(slotId))} `;
  }

  private _renderLeafNode(nodeId: NodeId): unknown {
    const doc = this.doc!;
    const node = doc.nodes[nodeId];
    if (!node) return nothing;

    switch (node.type) {
      case 'text': {
        const resolvedStyles = this.engine!.getResolvedNodeStyles(nodeId);
        const def = this.engine!.registry.get(node.type);
        const applicableStyles = def?.applicableStyles;
        const filteredStyles = filterByApplicableStyles(resolvedStyles, applicableStyles);
        const textStyles = toStyleMap(filteredStyles, this._spacingUnit);
        return html`
          <epistola-text-editor
            .nodeId=${nodeId}
            .content=${node.props?.content ?? null}
            .resolvedStyles=${textStyles}
            .engine=${this.engine}
            .isSelected=${this.selectedNodeId === nodeId}
          ></epistola-text-editor>
        `;
      }
      case 'separator': {
        const resolvedStyles = this.engine!.getResolvedNodeStyles(nodeId);
        const def = this.engine!.registry.get(node.type);
        const filteredStyles = filterByApplicableStyles(resolvedStyles, def?.applicableStyles);
        const wrapperStyle = toStyleMap(filteredStyles, this._spacingUnit);
        const props = node.props ?? {};
        const thickness = (props.thickness as string) || '1pt';
        const width = (props.width as string) || '100%';
        const color = (props.color as string) || '#d1d5db';
        const lineStyle = (props.style as string) || 'solid';
        return html`<div
          class="canvas-separator"
          style=${styleMap({ ...wrapperStyle, 'text-align': 'center' })}
        >
          <hr
            style=${styleMap({
              width,
              border: 'none',
              'border-top': `${thickness} ${lineStyle} ${color}`,
              margin: '0 auto',
            })}
          />
        </div>`;
      }
      case 'pagebreak':
        return html`<div class="canvas-pagebreak">
          <div class="canvas-pagebreak-line"></div>
          <span class="canvas-pagebreak-label">Page Break</span>
          <div class="canvas-pagebreak-line"></div>
        </div>`;
      default:
        return html`<div class="canvas-leaf-default">${node.type}</div>`;
    }
  }
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

/**
 * Filter a resolved styles object to only include properties the component supports.
 * Uses prefix matching: an allowlist entry like 'margin' matches 'marginTop', 'marginBottom', etc.
 */
function filterByApplicableStyles(
  styles: Record<string, unknown>,
  applicableStyles: 'all' | string[] | undefined,
): Record<string, unknown> {
  if (!applicableStyles || applicableStyles === 'all') return styles;
  if (applicableStyles.length === 0) return {};
  const result: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(styles)) {
    if (applicableStyles.includes(key)) {
      result[key] = value;
    } else if (applicableStyles.some((allowed) => key.startsWith(allowed))) {
      result[key] = value;
    }
  }
  return result;
}

declare global {
  interface HTMLElementTagNameMap {
    'epistola-canvas': EpistolaCanvas;
  }
}

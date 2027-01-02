// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Command definitions and execution for the editor engine.
 *
 * Each command:
 *  1. Validates preconditions
 *  2. Produces a new TemplateDocument (immutable update)
 *  3. Returns an inverse Command for undo
 */

import type { TemplateDocument, Node, Slot, NodeId, SlotId } from '../types/index.js';
import type { DocumentIndexes } from './indexes.js';
import { isAncestor } from './indexes.js';
import type { ComponentRegistry } from './registry.js';
import { pageBandNestingError, subtreeOf } from './page-bands.js';
import { isSlotLocked } from './locks.js';
import { nanoid } from 'nanoid';

/**
 * Options that control reducer behaviour.
 *
 * `bypassLock` skips the engine's slot-lock check. Used by domain code
 * (e.g. the stencil inspector during Discard / Upgrade flows) that needs
 * to swap content inside a locked subtree. The engine offers the
 * mechanism without knowing why callers use it.
 */
export interface ApplyOptions {
  bypassLock?: boolean;
}

// ---------------------------------------------------------------------------
// Command types
// ---------------------------------------------------------------------------

/** Built-in command types (strongly typed with discriminated union). */
export type Command =
  | InsertNode
  | RemoveNode
  | MoveNode
  | UpdateNodeProps
  | UpdateNodeStyles
  | SetStylePreset
  | ReplaceNode
  | UpdateDocumentStyles
  | UpdatePageSettings
  | AddColumnSlot
  | RemoveColumnSlot;

/**
 * Any valid command — either a built-in Command or a component-specific
 * command dispatched via the registry's commandHandler hook.
 *
 * The index signature allows object literals with arbitrary properties
 * to be passed to dispatch() without excess-property errors.
 */
export type AnyCommand = Command | { type: string; [key: string]: unknown };

export interface InsertNode {
  type: 'InsertNode';
  /** The new node to insert (with pre-generated ID). */
  node: Node;
  /** Slots that belong to this node. */
  slots: Slot[];
  /** Target slot to insert into. */
  targetSlotId: SlotId;
  /** Index within the slot's children array. -1 = append. */
  index: number;
  /** For undo restoration — descendant nodes to re-add (populated by RemoveNode inverse). */
  _restoreNodes?: Node[];
}

export interface RemoveNode {
  type: 'RemoveNode';
  nodeId: NodeId;
}

export interface MoveNode {
  type: 'MoveNode';
  nodeId: NodeId;
  targetSlotId: SlotId;
  index: number;
}

export interface UpdateNodeProps {
  type: 'UpdateNodeProps';
  nodeId: NodeId;
  props: Record<string, unknown>;
  /** Opaque metadata carried through to events and inverse commands. */
  metadata?: Record<string, unknown>;
}

export interface ReplaceNode {
  type: 'ReplaceNode';
  nodeId: NodeId;
  /** New component type (e.g., 'container'). */
  newType: string;
  /** New props to replace the existing props. */
  newProps?: Record<string, unknown>;
}

export interface UpdateNodeStyles {
  type: 'UpdateNodeStyles';
  nodeId: NodeId;
  styles: Record<string, unknown>;
}

export interface SetStylePreset {
  type: 'SetStylePreset';
  nodeId: NodeId;
  stylePreset: string | undefined;
}

export interface UpdateDocumentStyles {
  type: 'UpdateDocumentStyles';
  styles: TemplateDocument['documentStylesOverride'];
}

export interface UpdatePageSettings {
  type: 'UpdatePageSettings';
  settings: TemplateDocument['pageSettingsOverride'];
}

export interface AddColumnSlot {
  type: 'AddColumnSlot';
  nodeId: NodeId;
  size: number;
  /** For undo restoration — the slot to re-add. */
  _restoreSlot?: Slot;
  /** For undo restoration — child nodes to re-add. */
  _restoreNodes?: Node[];
  /** For undo restoration — child slots to re-add (slots owned by restored nodes). */
  _restoreSlots?: Slot[];
}

export interface RemoveColumnSlot {
  type: 'RemoveColumnSlot';
  nodeId: NodeId;
}

// ---------------------------------------------------------------------------
// Result
// ---------------------------------------------------------------------------

export type CommandResult = CommandOk | CommandError;

export interface CommandOk {
  ok: true;
  doc: TemplateDocument;
  inverse: AnyCommand | null;
  /** Whether the command changed the tree structure (added/removed/moved nodes). */
  structureChanged: boolean;
}

export interface CommandError {
  ok: false;
  error: string;
}

// ---------------------------------------------------------------------------
// Apply
// ---------------------------------------------------------------------------

const BUILTIN_COMMAND_TYPES: ReadonlySet<string> = new Set([
  'InsertNode',
  'RemoveNode',
  'MoveNode',
  'UpdateNodeProps',
  'UpdateNodeStyles',
  'SetStylePreset',
  'ReplaceNode',
  'UpdateDocumentStyles',
  'UpdatePageSettings',
  'AddColumnSlot',
  'RemoveColumnSlot',
]);

function isBuiltinCommand(command: AnyCommand): command is Command {
  return BUILTIN_COMMAND_TYPES.has(command.type);
}

export function applyCommand(
  doc: TemplateDocument,
  indexes: DocumentIndexes,
  command: AnyCommand,
  registry: ComponentRegistry,
  options?: ApplyOptions,
): CommandResult {
  if (isBuiltinCommand(command)) {
    return applyBuiltinCommand(doc, indexes, command, registry, options);
  }
  return applyComponentCommand(doc, indexes, command, registry);
}

function applyBuiltinCommand(
  doc: TemplateDocument,
  indexes: DocumentIndexes,
  command: Command,
  registry: ComponentRegistry,
  options?: ApplyOptions,
): CommandResult {
  // Generic slot-lock check, skipped when the caller explicitly opts out.
  // Domain components define what counts as "locked" via SlotTemplate
  // predicates; the engine just enforces what they declared.
  if (!options?.bypassLock) {
    const lockErr = checkLock(doc, indexes, command, registry);
    if (lockErr) return err(lockErr);
  }

  switch (command.type) {
    case 'InsertNode':
      return applyInsertNode(doc, indexes, command, registry);
    case 'RemoveNode':
      return applyRemoveNode(doc, indexes, command);
    case 'MoveNode':
      return applyMoveNode(doc, indexes, command, registry);
    case 'UpdateNodeProps':
      return applyUpdateNodeProps(doc, command);
    case 'UpdateNodeStyles':
      return applyUpdateNodeStyles(doc, command);
    case 'SetStylePreset':
      return applySetStylePreset(doc, command);
    case 'ReplaceNode':
      return applyReplaceNode(doc, command);
    case 'UpdateDocumentStyles':
      return applyUpdateDocumentStyles(doc, command);
    case 'UpdatePageSettings':
      return applyUpdatePageSettings(doc, command);
    case 'AddColumnSlot':
      return applyAddColumnSlot(doc, command);
    case 'RemoveColumnSlot':
      return applyRemoveColumnSlot(doc, indexes, command);
  }
}

/**
 * Returns an error message when the command's affected slot(s) are locked.
 * Returns null otherwise. Document-level commands and component commands
 * are not lock-checked here.
 */
function checkLock(
  doc: TemplateDocument,
  indexes: DocumentIndexes,
  command: Command,
  registry: ComponentRegistry,
): string | null {
  const targets = lockTargetsOf(command, indexes);
  for (const slotId of targets) {
    if (slotId && isSlotLocked(doc, slotId, indexes, registry)) {
      return `Cannot modify locked slot '${slotId}'`;
    }
  }
  return null;
}

/** Whether [command] would change content that is locked now; a component's own command is judged by its node. */
export function changesLockedContent(
  doc: TemplateDocument,
  indexes: DocumentIndexes,
  command: AnyCommand,
  registry: ComponentRegistry,
): boolean {
  if (isBuiltinCommand(command)) return checkLock(doc, indexes, command, registry) !== null;
  const nodeId = (command as { nodeId?: NodeId }).nodeId;
  const slotId = nodeId ? indexes.parentSlotByNodeId.get(nodeId) : undefined;
  return slotId !== undefined && isSlotLocked(doc, slotId, indexes, registry);
}

/**
 * Slot IDs whose locks gate this command. Empty for document-level commands.
 * For node mutations, returns the node's parent slot. For inserts/moves,
 * returns the target slot (and the source's parent for moves).
 */
function lockTargetsOf(command: Command, indexes: DocumentIndexes): (SlotId | undefined)[] {
  switch (command.type) {
    case 'InsertNode':
      return [command.targetSlotId];
    case 'RemoveNode':
      return [indexes.parentSlotByNodeId.get(command.nodeId)];
    case 'MoveNode':
      return [indexes.parentSlotByNodeId.get(command.nodeId), command.targetSlotId];
    case 'UpdateNodeProps':
    case 'UpdateNodeStyles':
    case 'SetStylePreset':
    case 'ReplaceNode':
    case 'AddColumnSlot':
    case 'RemoveColumnSlot':
      return [indexes.parentSlotByNodeId.get(command.nodeId)];
    case 'UpdateDocumentStyles':
    case 'UpdatePageSettings':
      return [];
  }
}

function applyComponentCommand(
  doc: TemplateDocument,
  indexes: DocumentIndexes,
  command: AnyCommand,
  registry: ComponentRegistry,
): CommandResult {
  const commandType = command.type;
  for (const def of registry.all()) {
    if (def.commandTypes?.includes(commandType) && def.commandHandler) {
      return def.commandHandler(doc, indexes, command);
    }
  }
  return { ok: false, error: `Unknown command type: ${commandType}` };
}

function normalizeInsertIndex(index: number, length: number): number {
  return index < 0 || index >= length ? length : index;
}

// ---------------------------------------------------------------------------
// InsertNode
// ---------------------------------------------------------------------------

function applyInsertNode(
  doc: TemplateDocument,
  indexes: DocumentIndexes,
  cmd: InsertNode,
  registry: ComponentRegistry,
): CommandResult {
  const targetSlot = doc.slots[cmd.targetSlotId];
  if (!targetSlot) return err(`Target slot ${cmd.targetSlotId} not found`);

  const parentNode = doc.nodes[targetSlot.nodeId];
  if (!parentNode) return err(`Parent node ${targetSlot.nodeId} not found`);

  // Validate child type allowed
  if (!registry.canContain(parentNode.type, cmd.node.type)) {
    return err(`Node type '${cmd.node.type}' cannot be placed in '${parentNode.type}'`);
  }

  // Validate node doesn't already exist
  if (doc.nodes[cmd.node.id]) {
    return err(`Node ${cmd.node.id} already exists`);
  }

  if (!registry.canInsertInDocument(cmd.node.type, doc)) {
    const nodeDef = registry.get(cmd.node.type);
    const maxInstances = nodeDef?.maxInstancesPerDocument ?? 0;
    const noun = maxInstances === 1 ? 'block' : 'blocks';
    return err(`Only ${maxInstances} '${cmd.node.type}' ${noun} allowed per document`);
  }

  // Page headers and footers may go anywhere in the flow, but never inside one another.
  const insertedSlots: Record<SlotId, Slot> = Object.fromEntries(
    cmd.slots.map((slot) => [slot.id, slot]),
  );
  for (const n of cmd._restoreNodes ?? []) {
    for (const slotId of n.slots) {
      const slot = doc.slots[slotId] ?? insertedSlots[slotId];
      if (slot) insertedSlots[slotId] = slot;
    }
  }
  const nestingError = pageBandNestingError(doc, indexes, cmd.targetSlotId, {
    nodes: [cmd.node, ...(cmd._restoreNodes ?? [])],
    slots: insertedSlots,
  });
  if (nestingError) return err(nestingError);

  const insertIndex = normalizeInsertIndex(cmd.index, targetSlot.children.length);

  // Build new document
  const newNodes: Record<NodeId, Node> = { ...doc.nodes, [cmd.node.id]: cmd.node };
  const newSlots: Record<SlotId, Slot> = { ...doc.slots };

  // Restore descendant nodes from undo (populated by RemoveNode inverse)
  if (cmd._restoreNodes) {
    for (const n of cmd._restoreNodes) newNodes[n.id] = n;
  }

  // Add the node's own slots
  for (const slot of cmd.slots) {
    newSlots[slot.id] = slot;
  }

  // Update target slot's children
  const children = [...targetSlot.children];
  children.splice(insertIndex, 0, cmd.node.id);
  newSlots[cmd.targetSlotId] = { ...targetSlot, children };

  const inverse: RemoveNode = {
    type: 'RemoveNode',
    nodeId: cmd.node.id,
  };

  return ok({ ...doc, nodes: newNodes, slots: newSlots }, inverse, true);
}

// ---------------------------------------------------------------------------
// RemoveNode
// ---------------------------------------------------------------------------

function applyRemoveNode(
  doc: TemplateDocument,
  indexes: DocumentIndexes,
  cmd: RemoveNode,
): CommandResult {
  const node = doc.nodes[cmd.nodeId];
  if (!node) return err(`Node ${cmd.nodeId} not found`);

  if (cmd.nodeId === doc.root) return err('Cannot remove root node');

  const parentSlotId = indexes.parentSlotByNodeId.get(cmd.nodeId);
  if (!parentSlotId) return err(`Node ${cmd.nodeId} has no parent slot`);

  const parentSlot = doc.slots[parentSlotId];
  if (!parentSlot) return err(`Parent slot ${parentSlotId} not found`);

  // Collect all node IDs and slot IDs to remove (subtree)
  const nodeIdsToRemove = new Set<NodeId>();
  const slotIdsToRemove = new Set<SlotId>();
  collectSubtree(doc, cmd.nodeId, nodeIdsToRemove, slotIdsToRemove);

  // Capture the removed subtree for undo
  const removedNodes: Node[] = [];
  const removedSlots: Slot[] = [];
  for (const id of nodeIdsToRemove) removedNodes.push(doc.nodes[id]);
  for (const id of slotIdsToRemove) removedSlots.push(doc.slots[id]);

  // Find index in parent slot
  const indexInParent = parentSlot.children.indexOf(cmd.nodeId);

  // Build new document without the subtree
  const newNodes: Record<NodeId, Node> = {};
  for (const [id, n] of Object.entries(doc.nodes)) {
    if (!nodeIdsToRemove.has(id as NodeId)) {
      newNodes[id as NodeId] = n;
    }
  }

  const newSlots: Record<SlotId, Slot> = {};
  for (const [id, s] of Object.entries(doc.slots)) {
    if (!slotIdsToRemove.has(id as SlotId)) {
      newSlots[id as SlotId] = s;
    }
  }

  // Update parent slot
  newSlots[parentSlotId] = {
    ...parentSlot,
    children: parentSlot.children.filter((id) => id !== cmd.nodeId),
  };

  // Build inverse: re-insert the node (with its subtree) at original position
  // Descendant nodes (excluding the root node itself) must be restored via _restoreNodes
  const descendantNodes = removedNodes.filter((n) => n.id !== cmd.nodeId);
  const inverse: InsertNode = {
    type: 'InsertNode',
    node: node,
    slots: removedSlots,
    targetSlotId: parentSlotId,
    index: indexInParent,
    _restoreNodes: descendantNodes.length > 0 ? descendantNodes : undefined,
  };

  return ok({ ...doc, nodes: newNodes, slots: newSlots }, inverse, true);
}

function collectSubtree(
  doc: TemplateDocument,
  nodeId: NodeId,
  nodeIds: Set<NodeId>,
  slotIds: Set<SlotId>,
): void {
  nodeIds.add(nodeId);
  const node = doc.nodes[nodeId];
  if (!node) return;

  for (const slotId of node.slots) {
    slotIds.add(slotId);
    const slot = doc.slots[slotId];
    if (!slot) continue;
    for (const childId of slot.children) {
      collectSubtree(doc, childId, nodeIds, slotIds);
    }
  }
}

// ---------------------------------------------------------------------------
// MoveNode
// ---------------------------------------------------------------------------

function applyMoveNode(
  doc: TemplateDocument,
  indexes: DocumentIndexes,
  cmd: MoveNode,
  registry: ComponentRegistry,
): CommandResult {
  const node = doc.nodes[cmd.nodeId];
  if (!node) return err(`Node ${cmd.nodeId} not found`);

  if (cmd.nodeId === doc.root) return err('Cannot move root node');

  const targetSlot = doc.slots[cmd.targetSlotId];
  if (!targetSlot) return err(`Target slot ${cmd.targetSlotId} not found`);

  const targetParent = doc.nodes[targetSlot.nodeId];
  if (!targetParent) return err(`Target parent node ${targetSlot.nodeId} not found`);

  // Cycle detection: target cannot be a descendant of the node being moved
  if (isAncestor(targetSlot.nodeId, cmd.nodeId, indexes)) {
    return err('Cannot move a node into its own descendant (cycle)');
  }
  if (targetSlot.nodeId === cmd.nodeId) {
    return err('Cannot move a node into itself');
  }

  // Validate child type allowed
  if (!registry.canContain(targetParent.type, node.type)) {
    return err(`Node type '${node.type}' cannot be placed in '${targetParent.type}'`);
  }

  const moved = subtreeOf(doc, cmd.nodeId);
  const nestingError = moved && pageBandNestingError(doc, indexes, cmd.targetSlotId, moved);
  if (nestingError) return err(nestingError);

  // Find current parent slot
  const currentSlotId = indexes.parentSlotByNodeId.get(cmd.nodeId);
  if (!currentSlotId) return err(`Node ${cmd.nodeId} has no parent slot`);

  const currentSlot = doc.slots[currentSlotId];
  if (!currentSlot) return err(`Current slot ${currentSlotId} not found`);

  const currentIndex = currentSlot.children.indexOf(cmd.nodeId);

  const movingWithinSameSlot = currentSlotId === cmd.targetSlotId;
  const targetChildrenBase = movingWithinSameSlot
    ? currentSlot.children.filter((id) => id !== cmd.nodeId)
    : [...targetSlot.children];
  const insertIndex = normalizeInsertIndex(cmd.index, targetChildrenBase.length);

  // Build inverse
  const inverse: MoveNode = {
    type: 'MoveNode',
    nodeId: cmd.nodeId,
    targetSlotId: currentSlotId,
    index: currentIndex,
  };

  // Build new document
  const newSlots = { ...doc.slots };

  if (movingWithinSameSlot) {
    // Moving within the same slot
    const children = [...targetChildrenBase];
    children.splice(insertIndex, 0, cmd.nodeId);
    newSlots[currentSlotId] = { ...currentSlot, children };
  } else {
    // Moving between slots: remove from source, add to target
    newSlots[currentSlotId] = {
      ...currentSlot,
      children: currentSlot.children.filter((id) => id !== cmd.nodeId),
    };

    const targetChildren = [...targetChildrenBase];
    targetChildren.splice(insertIndex, 0, cmd.nodeId);
    newSlots[cmd.targetSlotId] = { ...targetSlot, children: targetChildren };
  }

  return ok({ ...doc, slots: newSlots }, inverse, true);
}

// ---------------------------------------------------------------------------
// UpdateNodeProps
// ---------------------------------------------------------------------------

function applyUpdateNodeProps(doc: TemplateDocument, cmd: UpdateNodeProps): CommandResult {
  const node = doc.nodes[cmd.nodeId];
  if (!node) return err(`Node ${cmd.nodeId} not found`);

  const oldProps = node.props ?? {};

  const inverse: UpdateNodeProps = {
    type: 'UpdateNodeProps',
    nodeId: cmd.nodeId,
    props: structuredClone(oldProps),
    metadata: cmd.metadata ? structuredClone(cmd.metadata) : undefined,
  };

  const newNode = { ...node, props: structuredClone(cmd.props) };
  const newNodes = { ...doc.nodes, [cmd.nodeId]: newNode };

  return ok({ ...doc, nodes: newNodes }, inverse, false);
}

// ---------------------------------------------------------------------------
// ReplaceNode
// ---------------------------------------------------------------------------

function applyReplaceNode(doc: TemplateDocument, cmd: ReplaceNode): CommandResult {
  const node = doc.nodes[cmd.nodeId];
  if (!node) return err(`Node ${cmd.nodeId} not found`);

  if (cmd.nodeId === doc.root) return err('Cannot replace root node');

  const inverse: ReplaceNode = {
    type: 'ReplaceNode',
    nodeId: cmd.nodeId,
    newType: node.type,
    newProps: node.props ? structuredClone(node.props) : undefined,
  };

  const newNode = {
    ...node,
    type: cmd.newType,
    props: cmd.newProps ? structuredClone(cmd.newProps) : undefined,
  };
  const newNodes = { ...doc.nodes, [cmd.nodeId]: newNode };

  return ok({ ...doc, nodes: newNodes }, inverse, true);
}

// ---------------------------------------------------------------------------
// UpdateNodeStyles
// ---------------------------------------------------------------------------

function applyUpdateNodeStyles(doc: TemplateDocument, cmd: UpdateNodeStyles): CommandResult {
  const node = doc.nodes[cmd.nodeId];
  if (!node) return err(`Node ${cmd.nodeId} not found`);

  const oldStyles = node.styles ?? {};
  const inverse: UpdateNodeStyles = {
    type: 'UpdateNodeStyles',
    nodeId: cmd.nodeId,
    styles: structuredClone(oldStyles),
  };

  const newNode = { ...node, styles: structuredClone(cmd.styles) };
  const newNodes = { ...doc.nodes, [cmd.nodeId]: newNode };

  return ok({ ...doc, nodes: newNodes }, inverse, false);
}

// ---------------------------------------------------------------------------
// SetStylePreset
// ---------------------------------------------------------------------------

function applySetStylePreset(doc: TemplateDocument, cmd: SetStylePreset): CommandResult {
  const node = doc.nodes[cmd.nodeId];
  if (!node) return err(`Node ${cmd.nodeId} not found`);

  const inverse: SetStylePreset = {
    type: 'SetStylePreset',
    nodeId: cmd.nodeId,
    stylePreset: node.stylePreset,
  };

  const newNode = { ...node, stylePreset: cmd.stylePreset };
  const newNodes = { ...doc.nodes, [cmd.nodeId]: newNode };

  return ok({ ...doc, nodes: newNodes }, inverse, false);
}

// ---------------------------------------------------------------------------
// UpdateDocumentStyles
// ---------------------------------------------------------------------------

function applyUpdateDocumentStyles(
  doc: TemplateDocument,
  cmd: UpdateDocumentStyles,
): CommandResult {
  const inverse: UpdateDocumentStyles = {
    type: 'UpdateDocumentStyles',
    styles: doc.documentStylesOverride ? structuredClone(doc.documentStylesOverride) : undefined,
  };

  return ok(
    { ...doc, documentStylesOverride: cmd.styles ? structuredClone(cmd.styles) : undefined },
    inverse,
    false,
  );
}

// ---------------------------------------------------------------------------
// UpdatePageSettings
// ---------------------------------------------------------------------------

function applyUpdatePageSettings(doc: TemplateDocument, cmd: UpdatePageSettings): CommandResult {
  const inverse: UpdatePageSettings = {
    type: 'UpdatePageSettings',
    settings: doc.pageSettingsOverride ? structuredClone(doc.pageSettingsOverride) : undefined,
  };

  return ok(
    { ...doc, pageSettingsOverride: cmd.settings ? structuredClone(cmd.settings) : undefined },
    inverse,
    false,
  );
}

// ---------------------------------------------------------------------------
// AddColumnSlot
// ---------------------------------------------------------------------------

function applyAddColumnSlot(doc: TemplateDocument, cmd: AddColumnSlot): CommandResult {
  const node = doc.nodes[cmd.nodeId];
  if (!node) return err(`Node ${cmd.nodeId} not found`);
  if (node.type !== 'columns') return err('AddColumnSlot only applies to columns nodes');

  const props = node.props ?? {};
  const columnSizes = (props.columnSizes as number[] | undefined) ?? [];
  const newIndex = columnSizes.length;

  // Create the new slot (or restore from undo data)
  let newSlot: Slot;
  if (cmd._restoreSlot) {
    newSlot = structuredClone(cmd._restoreSlot);
  } else {
    newSlot = {
      id: nanoid() as SlotId,
      nodeId: cmd.nodeId,
      name: `column-${newIndex}`,
      children: [],
    };
  }

  const newColumnSizes = [...columnSizes, cmd.size];
  const newSlotIds = [...node.slots, newSlot.id];

  const newNode = {
    ...node,
    slots: newSlotIds,
    props: { ...props, columnSizes: newColumnSizes },
  };

  const newNodes: Record<NodeId, Node> = { ...doc.nodes, [cmd.nodeId]: newNode };
  const newSlots: Record<SlotId, Slot> = { ...doc.slots, [newSlot.id]: newSlot };

  // Restore any child nodes/slots from undo
  if (cmd._restoreNodes) {
    for (const n of cmd._restoreNodes) newNodes[n.id] = structuredClone(n);
  }
  if (cmd._restoreSlots) {
    for (const s of cmd._restoreSlots) newSlots[s.id] = structuredClone(s);
  }

  const inverse: RemoveColumnSlot = {
    type: 'RemoveColumnSlot',
    nodeId: cmd.nodeId,
  };

  return ok({ ...doc, nodes: newNodes, slots: newSlots }, inverse, true);
}

// ---------------------------------------------------------------------------
// RemoveColumnSlot
// ---------------------------------------------------------------------------

function applyRemoveColumnSlot(
  doc: TemplateDocument,
  _indexes: DocumentIndexes,
  cmd: RemoveColumnSlot,
): CommandResult {
  const node = doc.nodes[cmd.nodeId];
  if (!node) return err(`Node ${cmd.nodeId} not found`);
  if (node.type !== 'columns') return err('RemoveColumnSlot only applies to columns nodes');

  const props = node.props ?? {};
  const columnSizes = (props.columnSizes as number[] | undefined) ?? [];
  if (columnSizes.length <= 1) return err('Cannot remove the last column');

  // Remove the last slot
  const lastSlotId = node.slots[node.slots.length - 1];
  const lastSlot = doc.slots[lastSlotId];
  if (!lastSlot) return err(`Last slot ${lastSlotId} not found`);

  // Collect subtree of children in the last slot for undo restoration
  const removedNodeIds = new Set<NodeId>();
  const removedSlotIds = new Set<SlotId>();
  for (const childId of lastSlot.children) {
    collectSubtree(doc, childId, removedNodeIds, removedSlotIds);
  }

  const removedNodes: Node[] = [];
  const removedSlots: Slot[] = [];
  for (const id of removedNodeIds) removedNodes.push(doc.nodes[id]);
  for (const id of removedSlotIds) removedSlots.push(doc.slots[id]);

  const removedSize = columnSizes[columnSizes.length - 1];

  // Build new document
  const newNodes: Record<NodeId, Node> = {};
  for (const [id, n] of Object.entries(doc.nodes)) {
    if (!removedNodeIds.has(id as NodeId)) newNodes[id as NodeId] = n;
  }

  const newSlots: Record<SlotId, Slot> = {};
  for (const [id, s] of Object.entries(doc.slots)) {
    if (id !== lastSlotId && !removedSlotIds.has(id as SlotId)) {
      newSlots[id as SlotId] = s;
    }
  }

  const newColumnSizes = columnSizes.slice(0, -1);
  const newSlotIds = node.slots.slice(0, -1);

  // `columnStyles` may be shorter than the columns but not longer (contract), so the removed
  // column's entry goes with it.
  const columnStyles = props.columnStyles as unknown[] | undefined;
  const newProps: Record<string, unknown> = { ...props, columnSizes: newColumnSizes };
  if (columnStyles && columnStyles.length > newColumnSizes.length) {
    const trimmed = columnStyles.slice(0, newColumnSizes.length);
    if (trimmed.length > 0) newProps.columnStyles = trimmed;
    else delete newProps.columnStyles;
  }

  newNodes[cmd.nodeId] = {
    ...node,
    slots: newSlotIds,
    props: newProps,
  };

  const inverse: AddColumnSlot = {
    type: 'AddColumnSlot',
    nodeId: cmd.nodeId,
    size: removedSize,
    _restoreSlot: lastSlot,
    _restoreNodes: removedNodes.length > 0 ? removedNodes : undefined,
    _restoreSlots: removedSlots.length > 0 ? removedSlots : undefined,
  };

  return ok({ ...doc, nodes: newNodes, slots: newSlots }, inverse, true);
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

function ok(
  doc: TemplateDocument,
  inverse: AnyCommand | null,
  structureChanged: boolean,
): CommandOk {
  return { ok: true, doc, inverse, structureChanged };
}

function err(error: string): CommandError {
  return { ok: false, error };
}

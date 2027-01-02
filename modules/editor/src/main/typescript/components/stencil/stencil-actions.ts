// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Stencil action layer.
 *
 * Pure async functions behind the stencil inspector: start editing a stencil
 * in place, save its working copy, mark it ready, stop editing (back to the
 * saved working copy), refresh an instance, detach. Each takes a
 * {@link StencilActionContext}; UI state (busy spinner, messages) is the
 * inspector's concern.
 *
 * A template uses a stencil by reference (ADR 0006): the instance's content
 * is the stencil's working copy, inlined. So there is nothing to upgrade —
 * saving a stencil refreshes every instance of it in the document — and the
 * template's own part of an instance is its parameter bindings and its fills,
 * which survive every refresh.
 *
 * The engine's lock check rejects mutations of a locked stencil's content.
 * Replacing a whole instance passes `bypassLock: true` to engine.dispatch —
 * the documented escape hatch for exactly this case.
 */

import { nanoid } from 'nanoid';
import type { Node, NodeId, Slot, SlotId, TemplateDocument } from '../../types/index.js';
import type { EditorEngine } from '../../engine/EditorEngine.js';
import { isAncestor } from '../../engine/indexes.js';
import type { StencilCallbacks, StencilRef, StencilWorkingCopy } from './types.js';
import type { StencilEditingState } from './editing-state.js';
import {
  PLACEHOLDER_PROP_FILL_PARAMETERS_AS,
  PLACEHOLDER_SLOT_FILL,
} from '../placeholder/constants.js';
import { isStencil, stencilIdentity, stencilRefOf } from './node-types.js';
import {
  collapse,
  detachedFill,
  expandInstance,
  fetchStencilTree,
  lexicalScopeAt,
  notLoadedIn,
  resolverOver,
  scopeRefs,
  topLevelPlaceholders,
  withFills,
  type DetachedFill,
  type FetchedStencils,
} from './instances.js';
import { missingRequiredParameters } from './parameter-requirements.js';
import { DataTypeResolver } from '../../schema-editor/data-types.js';
import type { JsonSchema } from '../../schema-editor/types.js';

export interface StencilActionContext {
  engine: EditorEngine;
  callbacks: StencilCallbacks;
  editing: StencilEditingState;
  /** The stencil node we are operating on. Must be of `type === 'stencil'`. */
  stencilNodeId: NodeId;
}

// ---------------------------------------------------------------------------
// Public API — one function per high-level user action
// ---------------------------------------------------------------------------

/**
 * Start editing the stencil of this instance, in place. Shows the latest
 * working copy first (keeping the template's fills), then unlocks the
 * instance's content. Refuses a stencil of a read-only catalog, and one that
 * is already being edited in another instance: both would hold their own version
 * of it, and saving one would replace the other (#1638).
 */
export async function startEditing(ctx: StencilActionContext): Promise<StencilWorkingCopy> {
  const ref = requireRef(ctx);
  const fetched = await fetchStencilTree(ref, ctx.callbacks.getStencil);
  const copy = loaded(fetched, ref);
  if (!copy) throw new Error(`Stencil '${ref.stencilKey}' no longer exists`);
  if (!copy.editable) {
    throw new Error(
      `Stencil '${ref.stencilKey}' belongs to the read-only catalog '${ref.catalogKey}'`,
    );
  }
  // Checked after the stencil was loaded, so two instances opened at once cannot both pass.
  if (editedElsewhere(ctx)) {
    throw new Error(
      `Stencil '${ref.stencilKey}' is already being edited in another place in this template. Stop editing it there first.`,
    );
  }
  refreshOrThrow(ctx, fetched);
  // One of this stencil no longer in the document would be edited again, beside this one, when its
  // removal is undone. One of another stencil is still edited then, and saved.
  for (const id of ctx.editing.editedInstances()) {
    const gone = !ctx.engine.doc.nodes[id as NodeId];
    if (gone && ctx.editing.editedStencil(id) === stencilIdentity(ref)) {
      ctx.editing.stop(id);
      // Should undo bring it back, with what was not saved: it then shows the stencil as saved.
      ctx.editing.markBehind(id, true);
    }
  }
  noteInstances(ctx);
  ctx.editing.start(ctx.stencilNodeId, ctx.engine, stencilIdentity(ref));
  // The schema as stored is edited and saved; the instance binds its parameters (ADR 0062 section 2).
  const resolver = new DataTypeResolver(copy.dataTypes ?? null);
  ctx.editing.holdSchema(ctx.stencilNodeId, copy.parameterSchema ?? null, (schema) =>
    resolver.resolveSchema(schema),
  );
  ctx.editing.holdRevision(ctx.stencilNodeId, copy.revision);
  ctx.editing.markSaved(ctx.stencilNodeId, payloadSnapshot(stencilPayload(ctx)));
  return copy;
}

/** Remember the instances in the document, so one removed is known when undo brings it back. */
function noteInstances({
  engine,
  editing,
  callbacks,
}: Omit<StencilActionContext, 'stencilNodeId'>): void {
  for (const node of Object.values(engine.doc.nodes)) {
    const ref = stencilRefOf(node, callbacks.catalogKey);
    if (ref) editing.markSeen(node.id, stencilIdentity(ref));
  }
}

/** Whether the stencil of this instance is being edited in another instance of it in the document. */
export function editedElsewhere(ctx: StencilActionContext): boolean {
  const ref = stencilRef(ctx);
  if (!ref) return false;
  return ctx.editing.editedInstances().some((id) => {
    if (id === ctx.stencilNodeId || !ctx.engine.doc.nodes[id as NodeId]) return false;
    const other = stencilRef({ ...ctx, stencilNodeId: id as NodeId });
    return other !== null && stencilIdentity(other) === stencilIdentity(ref);
  });
}

/** A stencil that was saved, and why another place in the document does not show it yet, if one does not. */
export interface StencilSaved {
  notShownElsewhere: string | null;
}

/**
 * Save the instance's content as the stencil's working copy, with the
 * parameters defined on the instance. The template's fills are not part of
 * the stencil and are left out; stencils nested in the content are saved by
 * reference. Every other instance of the stencil in the document is refreshed.
 * One save at a time: one asked for while another is under way follows it.
 */
export function saveStencil(ctx: StencilActionContext): Promise<StencilSaved> {
  return ctx.editing.inTurn(ctx.stencilNodeId, () => writeStencil(ctx));
}

async function writeStencil(ctx: StencilActionContext): Promise<StencilSaved> {
  const ref = requireRef(ctx);
  if (!ctx.callbacks.saveStencil) throw new Error('saveStencil callback is not configured');
  const payload = stencilPayload(ctx);
  const expectedRevision = ctx.editing.heldRevision(ctx.stencilNodeId);
  const revision = await ctx.callbacks.saveStencil(ref, {
    ...payload,
    ...(expectedRevision !== undefined ? { expectedRevision } : {}),
  });
  if (typeof revision === 'number') ctx.editing.holdRevision(ctx.stencilNodeId, revision);
  ctx.editing.markSaved(ctx.stencilNodeId, payloadSnapshot(payload));
  // The preview renders a stencil as stored, and the template did not change: tell what renders it.
  ctx.engine.events.emit('rendered-content:change', { reason: 'stencil-saved' });
  return { notShownElsewhere: await refreshOtherInstances(ctx, ref) };
}

/** What "Save stencil" sends for this instance: its content without the template's fills, and its parameters. */
function stencilPayload(ctx: StencilActionContext): {
  content: TemplateDocument;
  parameterSchema: NonNullable<ReturnType<typeof parameterSchemaOf>> | null;
} {
  // The schema as stored while it is edited, else (a stencil created in place) what the instance holds.
  const held = ctx.editing.heldSchema(ctx.stencilNodeId);
  const schema = held !== undefined ? held : parameterSchemaOf(stencilNode(ctx));
  return {
    content: extractStencilContent(ctx.engine.doc, ctx.stencilNodeId),
    parameterSchema: schema && declaresParameters(schema) ? schema : null,
  };
}

/**
 * [payload] as a string that is the same whenever its content and parameters are. The extracted
 * content gets a fresh root on every call, so the root is left out and only what is under it counts.
 */
function payloadSnapshot(payload: ReturnType<typeof stencilPayload>): string {
  const { content, parameterSchema } = payload;
  const rootSlotId = content.nodes[content.root]?.slots[0];
  const nodes: Record<string, unknown> = { ...content.nodes };
  delete nodes[content.root];
  const slots: Record<string, unknown> = { ...content.slots };
  const rootChildren = rootSlotId ? (content.slots[rootSlotId]?.children ?? []) : [];
  if (rootSlotId) delete slots[rootSlotId];
  return JSON.stringify({ rootChildren, nodes, slots, parameterSchema });
}

/**
 * What Define parameters wrote, [result], applied to the stencil of [nodeId] whose schema was
 * [initial] (ADR 0062 section 2): a data type at the root of [initial] stays, the dialog having edited
 * the parameters of the stencil's own beside it, and the schema held while the stencil is edited
 * becomes that. Returns the parameters an instance now binds, resolved; undefined when it declares none.
 */
export function defineParameters(
  editing: StencilEditingState,
  nodeId: NodeId,
  initial: JsonSchema | undefined,
  result: JsonSchema,
): JsonSchema | undefined {
  const ref = (initial as { $ref?: unknown } | undefined)?.$ref;
  const stored: JsonSchema = typeof ref === 'string' ? { ...result, $ref: ref } : result;
  const declares = declaresParameters(stored);
  if (editing.heldSchema(nodeId) !== undefined)
    editing.holdSchema(nodeId, declares ? stored : null);
  return declares ? editing.parametersOf(nodeId, stored) : undefined;
}

/** Whether [schema] declares any parameter: properties of its own, or a data type that brings them. */
export function declaresParameters(schema: JsonSchema): boolean {
  return (
    typeof (schema as { $ref?: unknown }).$ref === 'string' ||
    Object.keys(schema.properties ?? {}).length > 0
  );
}

function parameterSchemaOf(node: Node) {
  return isStencil(node) ? node.props.parameterSchemaSnapshot : undefined;
}

/**
 * Save the stencil of every instance being edited whose content or parameters changed since it was
 * last saved or shown. Runs before each save of the template (the stencil's `onBeforeSave`), so
 * what the author changes in a stencil is not lost on a reload when they did not press
 * "Save stencil". An instance no longer in the document is skipped.
 */
export async function saveEditedStencils(
  engine: EditorEngine,
  callbacks: StencilCallbacks,
  editing: StencilEditingState,
): Promise<void> {
  if (!callbacks.saveStencil) return;
  noteInstances({ engine, callbacks, editing });
  for (const id of editing.editedInstances()) {
    const ctx: StencilActionContext = { engine, callbacks, editing, stencilNodeId: id as NodeId };
    // Judged when its turn comes: a save under way may be of the same change.
    await editing.inTurn(id, async () => {
      const node = engine.doc.nodes[id as NodeId];
      if (!editing.isEditing(id) || !isStencil(node) || !node.props.stencilKey) return;
      if (editing.hasUnsaved(id, payloadSnapshot(stencilPayload(ctx)))) await writeStencil(ctx);
    });
  }
  // One that could not be loaded may be by now, and undo may have brought one back.
  await refreshInstancesBehind({ engine, callbacks, editing });
}

/**
 * Save the working copy, mark it ready and stop editing. Refuses while a
 * required parameter of this instance is unbound, since the stencil's own
 * check would then fail on the template that just wrote it.
 */
export async function saveAndMarkReady(ctx: StencilActionContext): Promise<StencilSaved> {
  const ref = requireRef(ctx);
  if (!ctx.callbacks.markStencilReady) {
    throw new Error('markStencilReady callback is not configured');
  }
  const node = stencilNode(ctx);
  if (isStencil(node) && node.props.parameterSchemaSnapshot) {
    const missing = missingRequiredParameters(
      node.props.parameterSchemaSnapshot,
      node.props.parameterBindings ?? {},
    );
    if (missing.length > 0) {
      throw new Error(
        `Configure required ${missing.length === 1 ? 'parameter' : 'parameters'} first: ${missing.join(', ')}`,
      );
    }
  }
  await saveStencil(ctx);
  await ctx.callbacks.markStencilReady(ref);
  ctx.editing.stop(ctx.stencilNodeId, ctx.engine);
  return { notShownElsewhere: await refreshInstancesBehind(ctx) };
}

/**
 * Stop editing: show the stencil's saved working copy again, discarding what
 * was not saved, and lock the content. The template's fills are kept. When the
 * stencil no longer exists there is nothing to show instead, so the content stays
 * for the author to detach.
 */
export async function stopEditing(ctx: StencilActionContext): Promise<void> {
  const ref = requireRef(ctx);
  const fetched = await fetchStencilTree(ref, ctx.callbacks.getStencil);
  if (loaded(fetched, ref)) refreshOrThrow(ctx, fetched);
  ctx.editing.stop(ctx.stencilNodeId, ctx.engine);
  await refreshInstancesBehind(ctx);
}

/**
 * Convert this stencil into a regular `container`, severing the link to
 * the stencil. Children are preserved. Done at once; what follows only shows the saved
 * stencil where editing this one kept it from being shown.
 */
export async function detach(
  ctx: Pick<StencilActionContext, 'engine' | 'stencilNodeId'> & {
    editing?: StencilEditingState;
    callbacks?: StencilCallbacks | null;
  },
): Promise<void> {
  ctx.engine.dispatch({
    type: 'ReplaceNode',
    nodeId: ctx.stencilNodeId,
    newType: 'container',
    newProps: {},
  });
  const { engine, editing, callbacks } = ctx;
  editing?.stop(ctx.stencilNodeId, engine);
  if (editing && callbacks) await refreshInstancesBehind({ engine, editing, callbacks });
}

// ---------------------------------------------------------------------------
// Instances
// ---------------------------------------------------------------------------

/**
 * Re-expand instance [instanceId] from [fetched] (which must hold its stencil),
 * keeping its bindings and fills. Not a change of the author's, so not one that
 * undo takes back (#1640).
 *
 * Changes nothing, and returns why, when the stencil's content may not stand
 * where the instance is, when a stencil in it could not be loaded, or when it would replace or drop an instance inside it
 * whose stencil is being edited: its changes would be gone, and the next save
 * would store what replaced them.
 *
 * A fill whose placeholder the stencil no longer has is not shown, but kept: undoing
 * the rename or removal of the placeholder brings the text back with it.
 */
function refreshInstance(
  { engine, editing, callbacks }: Omit<StencilActionContext, 'stencilNodeId'>,
  instanceId: NodeId,
  fetched: FetchedStencils,
): string | null {
  const doc = engine.doc;
  const node = doc.nodes[instanceId];
  if (!isStencil(node)) throw new Error(`Stencil node ${instanceId} not found`);
  const ref = stencilRef({ engine, callbacks, stencilNodeId: instanceId });
  const notLoaded = ref && notLoadedIn(fetched, ref);
  if (notLoaded) return couldNotLoad(notLoaded);
  const parentSlotId = engine.indexes.parentSlotByNodeId.get(instanceId);
  if (!parentSlotId) throw new Error(`Stencil node ${instanceId} has no parent`);
  const parentSlot = doc.slots[parentSlotId];
  const index = parentSlot.children.indexOf(instanceId);
  const scope = lexicalScopeAt(doc, parentSlotId, engine.indexes, callbacks.catalogKey);

  const source = {
    nodes: doc.nodes as Record<string, Node>,
    slots: doc.slots as Record<string, Slot>,
  };
  const parked = new Map<string, DetachedFill>(
    // Not what is somewhere in the document again, moved back by an undo: it would be there twice.
    [...editing.parkedFills(instanceId)].filter(
      ([, fill]) => !Object.keys(fill.nodes).some((id) => source.nodes[id]),
    ),
  );
  const expanded = expandInstance(
    node,
    withFills(node, source, parked),
    scope.catalogKey,
    resolverOver(fetched),
    scopeRefs(scope),
  );
  const edited = editing
    .editedInstances()
    .find(
      (id) => isAncestor(id as NodeId, instanceId, engine.indexes) && !expanded.keptNodeIds.has(id),
    );
  if (edited) {
    const key = stencilRef({ engine, callbacks, stencilNodeId: edited as NodeId })?.stencilKey;
    return `Stencil '${key}' inside it is still being edited. Stop editing that one first.`;
  }

  const selected = engine.selectedNodeId;
  const silently = { bypassLock: true, skipUndo: true };
  const removed = engine.dispatch({ type: 'RemoveNode', nodeId: instanceId }, silently);
  const inserted = engine.dispatch(
    {
      type: 'InsertNode',
      node: expanded.node,
      slots: [expanded.childrenSlot, ...expanded.descendantSlots],
      targetSlotId: parentSlotId,
      index,
      _restoreNodes: expanded.descendants.length > 0 ? expanded.descendants : undefined,
    },
    silently,
  );
  if (!inserted.ok && removed.ok && removed.inverse) engine.dispatch(removed.inverse, silently);
  if (selected && engine.doc.nodes[selected]) engine.selectNode(selected);
  if (!inserted.ok) return inserted.error;
  for (const [name, fill] of parked) {
    if (fill.children.every((id) => expanded.keptNodeIds.has(id))) {
      editing.unparkFill(instanceId, name);
    }
  }
  for (const finding of expanded.findings) {
    if (finding.problem !== 'UNKNOWN_PLACEHOLDER' || finding.instanceNodeId !== instanceId)
      continue;
    const fill = detachedFill(node, source, finding.name!);
    if (fill) editing.parkFill(instanceId, finding.name!, fill);
  }
  return null;
}

/** Refresh the instance [ctx] acts on, or say why it cannot be. */
function refreshOrThrow(ctx: StencilActionContext, fetched: FetchedStencils): void {
  const reason = refreshInstance(ctx, ctx.stencilNodeId, fetched);
  if (reason) throw new Error(reason);
}

/** The working copy of [ref] in [fetched]; null when there is no such stencil. */
function loaded(fetched: FetchedStencils, ref: StencilRef): StencilWorkingCopy | null {
  const copy = fetched.get(stencilIdentity(ref));
  if (copy === undefined) {
    throw new Error(couldNotLoad(ref));
  }
  return copy;
}

const couldNotLoad = (ref: StencilRef) =>
  `Stencil '${ref.stencilKey}' could not be loaded. Try again.`;

/**
 * Refresh every instance of [ref] in the document but the one being acted on. One that cannot be
 * refreshed now, because the stencil could not be loaded or it, or another inside it, is being edited
 * (a save may finish after its author went on in another instance), keeps showing what it showed until
 * editing stops ({@link refreshInstancesBehind}), and so does one that was removed, should undo bring
 * it back. Returns why one was not refreshed, or null.
 */
async function refreshOtherInstances(
  ctx: StencilActionContext,
  ref: StencilRef,
): Promise<string | null> {
  for (const id of ctx.editing.seenInstancesOf(stencilIdentity(ref))) {
    if (!ctx.engine.doc.nodes[id as NodeId]) ctx.editing.markBehind(id, true);
  }
  const others = Object.values(ctx.engine.doc.nodes).filter((n) => {
    if (n.id === ctx.stencilNodeId) return false;
    const r = stencilRefOf(n, ctx.callbacks.catalogKey);
    return r !== null && stencilIdentity(r) === stencilIdentity(ref);
  });
  if (others.length === 0) return null;
  const fetched = await fetchStencilTree(ref, ctx.callbacks.getStencil);
  const reasons = others.map((other) => refreshOrMarkBehind(ctx, other.id, ref, fetched));
  return reasons.find((reason) => reason !== null) ?? null;
}

/**
 * Refresh the instances that could not be when their stencil was saved, now that editing one
 * stopped or the template is saved. One that still cannot be, or that is not in the document until
 * undo brings it back, is tried again the next time. Returns why one was not refreshed, or null.
 */
async function refreshInstancesBehind(
  ctx: Omit<StencilActionContext, 'stencilNodeId'>,
): Promise<string | null> {
  let notRefreshed: string | null = null;
  for (const id of ctx.editing.instancesBehind()) {
    const ref = stencilRef({ ...ctx, stencilNodeId: id as NodeId });
    // One being edited shows the author's version, and is refreshed when that ends.
    if (!ref || ctx.editing.isEditing(id)) {
      // Something else than a stencil now, such as a detached one.
      if (!ref && ctx.engine.doc.nodes[id as NodeId]) ctx.editing.markBehind(id, false);
      continue;
    }
    const fetched = await fetchStencilTree(ref, ctx.callbacks.getStencil);
    notRefreshed ??= refreshOrMarkBehind(ctx, id as NodeId, ref, fetched);
  }
  return notRefreshed;
}

/** Refresh instance [id] of [ref], or remember that it shows an earlier version and return why. */
function refreshOrMarkBehind(
  ctx: Omit<StencilActionContext, 'stencilNodeId'>,
  id: NodeId,
  ref: StencilRef,
  fetched: FetchedStencils,
): string | null {
  // Not there (removed while the stencil was read, or replaced by an earlier refresh around it), being
  // edited (it shows the author's version), or of a stencil that is gone: nothing to say about it.
  const passedOver =
    !ctx.engine.doc.nodes[id] ||
    ctx.editing.isEditing(id) ||
    fetched.get(stencilIdentity(ref)) === null;
  const reason = passedOver ? null : refreshInstance(ctx, id, fetched);
  ctx.editing.markBehind(id, passedOver || reason !== null);
  return reason;
}

/**
 * The content of instance [instanceId] as its stencil's working copy, in
 * stored form: the instance's children under a new root, without the fills of
 * the stencil's own placeholders (those are the using document's), with
 * stencils nested in it stored by reference.
 */
export function extractStencilContent(doc: TemplateDocument, instanceId: NodeId): TemplateDocument {
  const instance = doc.nodes[instanceId];
  if (!instance) throw new Error(`Node ${instanceId} not found`);
  const childrenSlot = instance.slots.map((s) => doc.slots[s]).find((s) => s !== undefined);
  const rootChildren = childrenSlot ? [...childrenSlot.children] : [];

  const nodes: Record<string, Node> = {};
  const slots: Record<string, Slot> = {};
  const collect = (nodeId: string): void => {
    const node = doc.nodes[nodeId as NodeId];
    if (!node || nodes[nodeId]) return;
    nodes[nodeId] = node;
    for (const s of node.slots) {
      const slot = doc.slots[s];
      if (!slot) continue;
      slots[s] = slot;
      slot.children.forEach(collect);
    }
  };
  rootChildren.forEach(collect);

  // The stencil's own placeholders: their fills belong to the using document.
  for (const placeholder of topLevelPlaceholders(rootChildren, nodes, slots).values()) {
    for (const s of placeholder.slots) {
      const slot = slots[s];
      if (!slot || slot.name !== PLACEHOLDER_SLOT_FILL) continue;
      slot.children.forEach((c) => removeSubtree(c, nodes, slots));
      slots[s] = { ...slot, children: [] };
    }
    const props: Record<string, unknown> = { ...placeholder.props };
    delete props[PLACEHOLDER_PROP_FILL_PARAMETERS_AS];
    nodes[placeholder.id] = { ...placeholder, props };
  }

  // Inlining prefixed the stencil's own IDs with the instance's; give them back,
  // so the stencil keeps its IDs however often it is edited in place.
  const nodePrefix = `${instanceId}:`;
  const slotPrefix = `${instanceId}:s:`;
  const nodeId = (id: string) => (id.startsWith(nodePrefix) ? id.slice(nodePrefix.length) : id);
  const slotId = (id: string) => (id.startsWith(slotPrefix) ? id.slice(slotPrefix.length) : id);
  const outNodes: Record<string, Node> = {};
  for (const node of Object.values(nodes)) {
    outNodes[nodeId(node.id)] = {
      ...node,
      id: nodeId(node.id) as NodeId,
      slots: node.slots.map((s) => slotId(s) as SlotId),
    };
  }
  const outSlots: Record<string, Slot> = {};
  for (const slot of Object.values(slots)) {
    outSlots[slotId(slot.id)] = {
      ...slot,
      id: slotId(slot.id) as SlotId,
      nodeId: nodeId(slot.nodeId) as NodeId,
      children: slot.children.map((c) => nodeId(c) as NodeId),
    };
  }

  const rootId = nanoid() as NodeId;
  const rootSlotId = nanoid() as SlotId;
  outNodes[rootId] = { id: rootId, type: 'root', slots: [rootSlotId] };
  outSlots[rootSlotId] = {
    id: rootSlotId,
    nodeId: rootId,
    name: 'children',
    children: rootChildren.map((c) => nodeId(c) as NodeId),
  };
  return collapse({
    modelVersion: 1,
    root: rootId,
    nodes: outNodes as TemplateDocument['nodes'],
    slots: outSlots as TemplateDocument['slots'],
    themeRef: { type: 'inherit' },
  });
}

function removeSubtree(id: string, nodes: Record<string, Node>, slots: Record<string, Slot>) {
  const node = nodes[id];
  if (!node) return;
  delete nodes[id];
  for (const s of node.slots) {
    const slot = slots[s];
    delete slots[s];
    slot?.children.forEach((c) => removeSubtree(c, nodes, slots));
  }
}

// ---------------------------------------------------------------------------
// Internal helpers
// ---------------------------------------------------------------------------

function stencilNode(ctx: StencilActionContext): Node {
  const node = ctx.engine.doc.nodes[ctx.stencilNodeId];
  if (!node) throw new Error(`Stencil node ${ctx.stencilNodeId} not found`);
  return node;
}

/** The stencil this instance names. Null when unlinked. */
export function stencilRef(
  ctx: Pick<StencilActionContext, 'engine' | 'callbacks' | 'stencilNodeId'>,
): StencilRef | null {
  const doc = ctx.engine.doc;
  const parentSlotId = ctx.engine.indexes.parentSlotByNodeId.get(ctx.stencilNodeId);
  const contextCatalog = parentSlotId
    ? lexicalScopeAt(doc, parentSlotId, ctx.engine.indexes, ctx.callbacks.catalogKey).catalogKey
    : ctx.callbacks.catalogKey;
  return stencilRefOf(doc.nodes[ctx.stencilNodeId], contextCatalog);
}

function requireRef(ctx: StencilActionContext): StencilRef {
  const ref = stencilRef(ctx);
  if (!ref) throw new Error('This stencil block is not linked to a stencil');
  return ref;
}

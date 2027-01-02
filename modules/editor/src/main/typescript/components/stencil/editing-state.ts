// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Which stencil instances the author is editing the stencil of, in place.
 *
 * A template uses a stencil by reference, so an instance's content is the
 * stencil's working copy and is locked. Editing it is a session state of the
 * editor, not part of the document: saving the template stores the instance
 * as a reference whatever its content shows. What the author changes reaches
 * the stencil through "Save stencil", and through every save of the template
 * while it is being edited (the stencil's `onBeforeSave`), so a reload never
 * loses it. To save only what changed, the state keeps a snapshot of what was
 * last saved, or shown, per edited instance.
 *
 * One state per stencil definition (one per mounted editor). The slot-lock
 * predicate reads it; changes are announced as the `stencil:editing`
 * component state so the canvas and inspector re-render.
 */

import type { AnyCommand, CommandResult } from '../../engine/commands.js';
import type { NodeId, SlotId, TemplateDocument } from '../../types/index.js';
import type { JsonSchema } from '../../schema-editor/types.js';
import type { DetachedFill } from './instances.js';

/** Component-state key announcing that the set of edited instances changed. */
export const STENCIL_EDITING_STATE_KEY = 'stencil:editing';

interface ComponentStateSink {
  setComponentState(key: string, value: unknown): void;
}

/** A stencil's parameter schema as stored, held while it is edited, and how to read its parameters. */
interface HeldSchema {
  schema: JsonSchema | null;
  resolve: (schema: JsonSchema) => JsonSchema;
}

const FILL_ROOT = '__fill__' as NodeId;

/** [fill] as a document of its own. */
function documentOf(fill: DetachedFill): TemplateDocument {
  const root = { id: FILL_ROOT, type: 'root', slots: [fill.slotId] };
  const slot = { id: fill.slotId, nodeId: FILL_ROOT, name: 'children', children: fill.children };
  return {
    modelVersion: 1,
    root: FILL_ROOT,
    nodes: { ...fill.nodes, [FILL_ROOT]: root },
    slots: { ...fill.slots, [fill.slotId]: slot },
    themeRef: { type: 'inherit' },
  } as TemplateDocument;
}

/** The fill [before] with what [doc], its document, holds now. */
function fillOf(doc: TemplateDocument, before: DetachedFill): DetachedFill {
  const { [FILL_ROOT]: _root, ...nodes } = doc.nodes;
  const { [before.slotId]: slot, ...slots } = doc.slots;
  return { ...before, children: [...slot.children], nodes, slots };
}

export class StencilEditingState {
  private readonly _editing = new Set<string>();
  private readonly _saved = new Map<string, string>();
  private readonly _schemas = new Map<string, HeldSchema>();
  private readonly _revisions = new Map<string, number>();
  private readonly _turns = new Map<string, Promise<unknown>>();
  private readonly _stencils = new Map<string, string>();
  private readonly _behind = new Set<string>();
  private readonly _parked = new Map<string, Map<string, DetachedFill>>();
  private readonly _seen = new Map<string, string>();

  /**
   * Hold [schema], the stencil's parameter schema as stored, while the stencil of [nodeId] is edited
   * (ADR 0062 section 2): Define parameters edits it and saving writes it, while the instance carries
   * its parameters, [resolve]d. Without [resolve], the one held before is kept.
   */
  holdSchema(
    nodeId: NodeId | string,
    schema: JsonSchema | null,
    resolve?: (schema: JsonSchema) => JsonSchema,
  ): void {
    this._schemas.set(nodeId, {
      schema,
      resolve: resolve ?? this._schemas.get(nodeId)?.resolve ?? ((s) => s),
    });
  }

  /** The schema held for [nodeId]; undefined when none is (a stencil created in place, whose instance holds it). */
  heldSchema(nodeId: NodeId | string): JsonSchema | null | undefined {
    return this._schemas.get(nodeId)?.schema;
  }

  /** [schema]'s parameters, as the stencil of [nodeId] resolves them. */
  parametersOf(nodeId: NodeId | string, schema: JsonSchema): JsonSchema {
    return (this._schemas.get(nodeId)?.resolve ?? ((s: JsonSchema) => s))(schema);
  }

  /** Record the revision the stencil of [nodeId] was opened at or last saved as; undefined: not known. */
  holdRevision(nodeId: NodeId | string, revision: number | undefined): void {
    if (revision === undefined) this._revisions.delete(nodeId);
    else this._revisions.set(nodeId, revision);
  }

  /** The revision a save of the stencil of [nodeId] is based on, whatever was read of it since. */
  heldRevision(nodeId: NodeId | string): number | undefined {
    return this._revisions.get(nodeId);
  }

  /**
   * Run [save] once every earlier save of the stencil of [nodeId] is done, so it is based on the
   * revision that one made (#1642). An earlier save that failed does not stop it.
   */
  inTurn<T>(nodeId: NodeId | string, save: () => Promise<T>): Promise<T> {
    const previous = this._turns.get(nodeId) ?? Promise.resolve();
    const turn = previous.catch(() => undefined).then(save);
    this._turns.set(nodeId, turn);
    return turn;
  }

  isEditing(nodeId: NodeId | string): boolean {
    return this._editing.has(nodeId);
  }

  /** The instances being edited. */
  editedInstances(): string[] {
    return [...this._editing];
  }

  /** Record [snapshot] as what the stencil of [nodeId] holds now. */
  markSaved(nodeId: NodeId | string, snapshot: string): void {
    this._saved.set(nodeId, snapshot);
  }

  /** Whether [snapshot] differs from what the stencil of [nodeId] was last known to hold. */
  hasUnsaved(nodeId: NodeId | string, snapshot: string): boolean {
    return this._saved.get(nodeId) !== snapshot;
  }

  /** The stencil (its identity) [nodeId] was opened to edit, also once it is no longer in the document. */
  editedStencil(nodeId: NodeId | string): string | undefined {
    return this._stencils.get(nodeId);
  }

  /** Whether instance [nodeId] still shows an earlier version of its stencil, because refreshing it was refused. */
  markBehind(nodeId: NodeId | string, behind: boolean): void {
    if (behind) this._behind.add(nodeId);
    else this._behind.delete(nodeId);
  }

  /** The instances that still show an earlier version of their stencil. */
  instancesBehind(): string[] {
    return [...this._behind];
  }

  /** Remember that instance [nodeId] of [stencil] (its identity) is in the document. */
  markSeen(nodeId: NodeId | string, stencil: string): void {
    this._seen.set(nodeId, stencil);
  }

  /** The instances of [stencil] that are, or once were, in the document: undo can bring one back. */
  seenInstancesOf(stencil: string): string[] {
    return [...this._seen].filter(([, seen]) => seen === stencil).map(([id]) => id);
  }

  /**
   * Apply [command], by [apply], to the kept fill it is about; null when it is about none. Undo and
   * redo reach what was written there this way while its placeholder is gone.
   */
  changeParked(
    command: AnyCommand,
    apply: (doc: TemplateDocument, command: AnyCommand) => CommandResult,
  ): CommandResult | null {
    const { nodeId, targetSlotId } = command as { nodeId?: NodeId; targetSlotId?: SlotId };
    for (const fills of this._parked.values()) {
      for (const [name, fill] of fills) {
        const about =
          (nodeId !== undefined && fill.nodes[nodeId]) ||
          (targetSlotId !== undefined &&
            (targetSlotId === fill.slotId || fill.slots[targetSlotId]));
        if (!about) continue;
        const result = apply(documentOf(fill), command);
        if (result.ok) fills.set(name, fillOf(result.doc, fill));
        return result;
      }
    }
    return null;
  }

  /**
   * Keep what the document wrote into placeholder [name] of instance [nodeId], which its stencil no
   * longer has: when the placeholder is there again (its rename or removal is undone), so is the text.
   */
  parkFill(nodeId: NodeId | string, name: string, fill: DetachedFill): void {
    const fills = this._parked.get(nodeId) ?? new Map<string, DetachedFill>();
    fills.set(name, fill);
    this._parked.set(nodeId, fills);
  }

  /** The fill kept for placeholder [name] of instance [nodeId] is in the document again. */
  unparkFill(nodeId: NodeId | string, name: string): void {
    this._parked.get(nodeId)?.delete(name);
  }

  /** The fills kept for instance [nodeId], by the name of their placeholder. */
  parkedFills(nodeId: NodeId | string): ReadonlyMap<string, DetachedFill> {
    return this._parked.get(nodeId) ?? new Map();
  }

  /** Start editing [stencil] (its identity) in [nodeId]; with [engine], announce it. */
  start(nodeId: NodeId | string, engine?: ComponentStateSink, stencil?: string): void {
    this._editing.add(nodeId);
    if (stencil !== undefined) this._stencils.set(nodeId, stencil);
    engine?.setComponentState(STENCIL_EDITING_STATE_KEY, [...this._editing]);
  }

  /** Stop editing the stencil of [nodeId]; with [engine], announce it. */
  stop(nodeId: NodeId | string, engine?: ComponentStateSink): void {
    this._editing.delete(nodeId);
    this._saved.delete(nodeId);
    this._schemas.delete(nodeId);
    this._revisions.delete(nodeId);
    this._stencils.delete(nodeId);
    engine?.setComponentState(STENCIL_EDITING_STATE_KEY, [...this._editing]);
  }
}

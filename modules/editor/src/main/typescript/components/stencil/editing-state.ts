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

import type { NodeId } from '../../types/index.js';
import type { JsonSchema } from '../../schema-editor/types.js';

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

export class StencilEditingState {
  private readonly _editing = new Set<string>();
  private readonly _saved = new Map<string, string>();
  private readonly _schemas = new Map<string, HeldSchema>();
  private readonly _revisions = new Map<string, number>();
  private readonly _turns = new Map<string, Promise<unknown>>();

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

  /** Start editing the stencil of [nodeId]; with [engine], announce it. */
  start(nodeId: NodeId | string, engine?: ComponentStateSink): void {
    this._editing.add(nodeId);
    engine?.setComponentState(STENCIL_EDITING_STATE_KEY, [...this._editing]);
  }

  /** Stop editing the stencil of [nodeId]; with [engine], announce it. */
  stop(nodeId: NodeId | string, engine?: ComponentStateSink): void {
    this._editing.delete(nodeId);
    this._saved.delete(nodeId);
    this._schemas.delete(nodeId);
    this._revisions.delete(nodeId);
    engine?.setComponentState(STENCIL_EDITING_STATE_KEY, [...this._editing]);
  }
}

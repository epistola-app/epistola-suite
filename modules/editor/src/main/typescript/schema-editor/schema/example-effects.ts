// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * What a schema command did to the example data, so its undo can take back exactly that.
 *
 * Renaming a field moves its example values to the new name, and removing a field takes its values
 * out (#1519). The schema history keeps schema snapshots only, so undo must reverse those changes to
 * the examples separately. It reverses the change itself, not a snapshot of the examples, because
 * the examples may have been edited between the command and its undo, and those edits stay. The
 * snapshots each example keeps for its own undo follow the same changes, so taking back an edit does
 * not take back the schema's.
 */

import type { JsonObject } from '../types.js';
import { removeExampleKey, renameExampleKey } from './migration.js';

export type ExampleDataEffect =
  | { type: 'rename'; path: string[]; from: string; to: string }
  | {
      type: 'remove';
      path: string[];
      name: string;
      /** Each example's data just before the removal, by example id: where undo finds the values. */
      before: Record<string, JsonObject>;
      /** The snapshots of the examples' own undo the removal changed, by what it made of them. */
      snapshots?: WeakMap<JsonObject, JsonObject>;
    };

/** Apply [effect] to one example's data (the command, or its redo). */
export function applyExampleEffect(data: JsonObject, effect: ExampleDataEffect): JsonObject {
  return effect.type === 'rename'
    ? renameExampleKey(data, effect.path, effect.from, effect.to)
    : removeExampleKey(data, effect.path, effect.name);
}

/** Take [effect] back from the data of example [exampleId] (the undo). */
export function revertExampleEffect(
  data: JsonObject,
  exampleId: string,
  effect: ExampleDataEffect,
): JsonObject {
  if (effect.type === 'rename') return renameExampleKey(data, effect.path, effect.to, effect.from);
  const before = effect.before[exampleId];
  return before ? restoreExampleKey(data, before, effect.path, effect.name) : data;
}

/** Apply [effect] to a snapshot of an example's own undo. */
export function applyToSnapshot(snapshot: JsonObject, effect: ExampleDataEffect): JsonObject {
  const changed = applyExampleEffect(snapshot, effect);
  if (effect.type === 'remove') (effect.snapshots ??= new WeakMap()).set(changed, snapshot);
  return changed;
}

/** Take [effect] back from a snapshot of the undo of example [exampleId]. */
export function revertInSnapshot(
  snapshot: JsonObject,
  exampleId: string,
  effect: ExampleDataEffect,
): JsonObject {
  const before = effect.type === 'remove' ? effect.snapshots?.get(snapshot) : undefined;
  return before && effect.type === 'remove'
    ? restoreExampleKey(snapshot, before, effect.path, effect.name)
    : revertExampleEffect(snapshot, exampleId, effect);
}

/**
 * Copy the values of key [name] at [pathSegments] from [source] back into [data] wherever [data] has
 * none. Array items pair up by position, so an item added since gets nothing and an item removed
 * since stays removed. Returns a new object; does not mutate the input.
 */
export function restoreExampleKey(
  data: JsonObject,
  source: JsonObject,
  pathSegments: string[],
  name: string,
): JsonObject {
  const result = structuredClone(data);
  restoreRecursive(result, source, pathSegments, 0, name);
  return result;
}

function restoreRecursive(
  target: unknown,
  source: unknown,
  pathSegments: string[],
  depth: number,
  name: string,
): void {
  if (!isContainer(target) || !isContainer(source)) return;
  if (Array.isArray(target) || Array.isArray(source)) {
    if (!Array.isArray(target) || !Array.isArray(source)) return;
    target.forEach((item, i) => restoreRecursive(item, source[i], pathSegments, depth, name));
    return;
  }
  if (depth >= pathSegments.length) {
    if (Object.hasOwn(source, name) && !Object.hasOwn(target, name)) {
      target[name] = structuredClone(source[name]);
    }
    return;
  }
  const segment = pathSegments[depth];
  if (Object.hasOwn(target, segment) && Object.hasOwn(source, segment)) {
    restoreRecursive(target[segment], source[segment], pathSegments, depth + 1, name);
  }
}

function isContainer(value: unknown): value is Record<string, unknown> | unknown[] {
  return value !== null && typeof value === 'object';
}

/**
 * The effects of schema commands, kept in step with the schema history: one entry for every entry
 * there, `null` for a command that left the examples alone.
 */
export class ExampleEffectHistory {
  private undoStack: (ExampleDataEffect | null)[] = [];
  private redoStack: (ExampleDataEffect | null)[] = [];

  push(effect: ExampleDataEffect | null): void {
    this.undoStack.push(effect);
    this.redoStack = [];
  }

  /** The effect to take back for the schema undo just done. */
  undo(): ExampleDataEffect | null {
    const effect = this.undoStack.pop() ?? null;
    this.redoStack.push(effect);
    return effect;
  }

  /** The effect to apply again for the schema redo just done. */
  redo(): ExampleDataEffect | null {
    const effect = this.redoStack.pop() ?? null;
    this.undoStack.push(effect);
    return effect;
  }

  /** Follows examples whose id a save replaced ([ids], new by old), so undo still finds them. */
  renameExamples(ids: ReadonlyMap<string, string>): void {
    for (const effect of [...this.undoStack, ...this.redoStack]) {
      if (effect?.type !== 'remove') continue;
      effect.before = Object.fromEntries(
        Object.entries(effect.before).map(([id, data]) => [ids.get(id) ?? id, data]),
      );
    }
  }

  clear(): void {
    this.undoStack = [];
    this.redoStack = [];
  }
}

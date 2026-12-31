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
 *
 * An example's data and each of its snapshots had a value of their own under a removed field, so a
 * removal remembers per object what it was made from, and {@link ExampleEffectHistory.follow} hands
 * that on to whatever replaces the object.
 */

import type { JsonObject } from '../types.js';
import { removeExampleKey, renameExampleKey } from './migration.js';

export type ExampleDataEffect =
  | { type: 'rename'; path: string[]; from: string; to: string }
  | {
      type: 'remove';
      path: string[];
      name: string;
      /** Each example's data just before the removal, by example id: where undo finds the values of data not in [sources]. */
      before: Record<string, JsonObject>;
      /** What the removal made its data and snapshots from, by what is there now. */
      sources?: WeakMap<JsonObject, JsonObject>;
    };

/** Apply [effect] to an example's data, or to a snapshot of its own undo (the command, or its redo). */
export function applyExampleEffect(data: JsonObject, effect: ExampleDataEffect): JsonObject {
  if (effect.type === 'rename') return renameExampleKey(data, effect.path, effect.from, effect.to);
  const changed = removeExampleKey(data, effect.path, effect.name);
  (effect.sources ??= new WeakMap()).set(changed, data);
  return changed;
}

/** Take [effect] back from the data of example [exampleId], or from a snapshot of its undo. */
export function revertExampleEffect(
  data: JsonObject,
  exampleId: string,
  effect: ExampleDataEffect,
): JsonObject {
  if (effect.type === 'rename') return renameExampleKey(data, effect.path, effect.to, effect.from);
  const before = effect.sources?.get(data) ?? effect.before[exampleId];
  return before ? restoreExampleKey(data, before, effect.path, effect.name) : data;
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

  /** [to] took the place of [from], an example's data or a snapshot of it: undo finds its values by [to]. */
  follow(from: JsonObject, to: JsonObject): void {
    for (const effect of this.undoStack) {
      const source = effect?.type === 'remove' ? effect.sources?.get(from) : undefined;
      if (source && effect?.type === 'remove') effect.sources!.set(to, source);
    }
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

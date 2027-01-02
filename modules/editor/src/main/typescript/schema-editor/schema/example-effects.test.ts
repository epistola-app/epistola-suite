// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import type { JsonObject } from '../types.js';
import {
  applyExampleEffect,
  ExampleEffectHistory,
  restoreExampleKey,
  revertExampleEffect,
  type ExampleDataEffect,
} from './example-effects.js';

describe('restoreExampleKey', () => {
  it('puts a value back at the top level and in a nested object', () => {
    const source: JsonObject = { note: 'x', customer: { phone: '06' } };
    expect(restoreExampleKey({}, source, [], 'note')).toEqual({ note: 'x' });
    expect(restoreExampleKey({ customer: {} }, source, ['customer'], 'phone')).toEqual({
      customer: { phone: '06' },
    });
  });

  it('pairs array items by position and leaves added items alone', () => {
    const source: JsonObject = { lines: [{ c: 'red' }, { c: 'blue' }] };
    const data: JsonObject = { lines: [{}, {}, { sku: 'new' }] };
    expect(restoreExampleKey(data, source, ['lines'], 'c')).toEqual({
      lines: [{ c: 'red' }, { c: 'blue' }, { sku: 'new' }],
    });
  });

  it('never overwrites a value set since', () => {
    expect(restoreExampleKey({ note: 'new' }, { note: 'old' }, [], 'note')).toEqual({
      note: 'new',
    });
  });

  it('does not recreate a parent removed since', () => {
    expect(restoreExampleKey({}, { customer: { phone: '06' } }, ['customer'], 'phone')).toEqual({});
  });

  it('does not mutate its input', () => {
    const data: JsonObject = { customer: {} };
    restoreExampleKey(data, { customer: { phone: '06' } }, ['customer'], 'phone');
    expect(data).toEqual({ customer: {} });
  });
});

describe('example effects', () => {
  it('a removal applied and reverted gives the data back', () => {
    const data: JsonObject = { note: 'x', name: 'Jan' };
    const effect: ExampleDataEffect = {
      type: 'remove',
      path: [],
      name: 'note',
      before: { e1: data },
    };
    const removed = applyExampleEffect(data, effect);
    expect(removed).toEqual({ name: 'Jan' });
    expect(revertExampleEffect(removed, 'e1', effect)).toEqual(data);
  });

  it('a removal leaves an example it has no data for alone on revert', () => {
    const effect: ExampleDataEffect = { type: 'remove', path: [], name: 'note', before: {} };
    expect(revertExampleEffect({ name: 'Jan' }, 'new-example', effect)).toEqual({ name: 'Jan' });
  });

  it('a rename reverted moves the value back', () => {
    const effect: ExampleDataEffect = { type: 'rename', path: [], from: 'note', to: 'remark' };
    const renamed = applyExampleEffect({ note: 'x' }, effect);
    expect(renamed).toEqual({ remark: 'x' });
    expect(revertExampleEffect(renamed, 'e1', effect)).toEqual({ note: 'x' });
  });
});

describe('ExampleEffectHistory', () => {
  it('stays in step with the schema history, nulls included', () => {
    const history = new ExampleEffectHistory();
    const rename: ExampleDataEffect = { type: 'rename', path: [], from: 'a', to: 'b' };
    history.push(rename);
    history.push(null);

    expect(history.undo()).toBeNull();
    expect(history.undo()).toBe(rename);
    expect(history.redo()).toBe(rename);
    history.push(null);
    expect(history.redo()).toBeNull();
  });

  it("finds a removal's values by what took the place of the data it changed", () => {
    const history = new ExampleEffectHistory();
    const effect: ExampleDataEffect = {
      type: 'remove',
      path: [],
      name: 'note',
      before: { e1: { note: 'as it was at the removal' } },
    };
    const snapshot = applyExampleEffect({ note: 'earlier', name: 'Jan' }, effect);
    history.push(effect);

    const replaced: JsonObject = { name: 'Piet' };
    history.follow(snapshot, replaced);
    expect(revertExampleEffect(replaced, 'e1', effect)).toEqual({ note: 'earlier', name: 'Piet' });
    // Data the removal knows nothing of has the values of its example at the time.
    expect(revertExampleEffect({}, 'e1', effect)).toEqual({ note: 'as it was at the removal' });
  });

  it('finds the values of an example a save gave another id', () => {
    const history = new ExampleEffectHistory();
    const data: JsonObject = { note: 'x' };
    history.push({ type: 'remove', path: [], name: 'note', before: { new: data, kept: {} } });
    history.renameExamples(new Map([['new', 'stored']]));

    const effect = history.undo()!;
    expect(revertExampleEffect({}, 'stored', effect)).toEqual(data);
    expect(effect).toMatchObject({ before: { stored: data, kept: {} } });
  });
});

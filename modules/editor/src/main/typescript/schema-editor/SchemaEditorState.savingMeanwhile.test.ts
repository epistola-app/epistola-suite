// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { SchemaEditorState, type SchemaRules } from './SchemaEditorState.js';
import type { DataExample, JsonSchema, SaveCallbacks } from './types.js';

/**
 * A save takes time, and the author goes on editing meanwhile. What was sent is saved; what was
 * changed since is not.
 */

const withFields = (...names: string[]): JsonSchema => ({
  type: 'object',
  properties: Object.fromEntries(names.map((name) => [name, { type: 'string' }])),
});
const example = (id: string, data = {}): DataExample => ({ id, name: `Example ${id}`, data });

/** A state whose host answers a save only once `answer` is called. */
function pending<R>(
  callback: 'onSaveSchema' | 'onSaveDataExamples' | 'onUpdateDataExample',
  examples: DataExample[] = [],
  rules: SchemaRules = {},
) {
  let answer!: (result: R) => void;
  const callbacks = {
    [callback]: () => new Promise<R>((resolve) => (answer = resolve)),
  } as unknown as SaveCallbacks;
  const state = new SchemaEditorState(withFields('a'), examples, callbacks, rules);
  return { state, answer: (result: R) => answer(result) };
}

type Saved = { success: boolean; dataExamples?: DataExample[] };

describe('editing while a save is under way', () => {
  it('leaves a schema change made since unsaved', async () => {
    const { state, answer } = pending<Saved>('onSaveSchema');
    state.setDraftSchema(withFields('a', 'b'));
    const saving = state.saveSchema();
    state.setDraftSchema(withFields('a', 'b', 'c'));
    answer({ success: true });
    await saving;

    expect(state.schema).toEqual(withFields('a', 'b', 'c'));
    expect(state.isSchemaDirty).toBe(true);
    state.setDraftSchema(withFields('a', 'b'));
    expect(state.isSchemaDirty).toBe(false);
  });

  it('leaves an example change made since unsaved', async () => {
    const { state, answer } = pending<Saved>('onSaveDataExamples', [example('1')]);
    state.updateDraftExample('1', { data: { a: 'sent' } });
    const saving = state.saveExamples();
    state.updateDraftExample('1', { data: { a: 'typed since' } });
    answer({ success: true });
    await saving;

    expect(state.dataExamples[0].data).toEqual({ a: 'typed since' });
    expect(state.isExamplesDirty).toBe(true);
  });

  it('gives an example its stored id when another was added since', async () => {
    const { state, answer } = pending<Saved>('onSaveDataExamples', [example('1')]);
    state.addDraftExample(example('nano-2'));
    const saving = state.saveExamples();
    state.addDraftExample(example('nano-3'));
    answer({ success: true, dataExamples: [example('1'), example('two')] });
    await saving;

    expect(state.dataExamples.map((e) => e.id)).toEqual(['1', 'two', 'nano-3']);
    expect(state.isExampleCommitted('two')).toBe(true);
    expect(state.isExampleCommitted('nano-3')).toBe(false);
    expect(state.isExamplesDirty).toBe(true);
  });

  it('saves examples sent with the schema the same way', async () => {
    const { state, answer } = pending<Saved>('onSaveSchema', [example('1')]);
    state.setDraftSchema(withFields('a', 'b'));
    state.updateDraftExample('1', { data: { a: 'sent' } });
    const saving = state.saveSchema(false, true);
    state.updateDraftExample('1', { data: { a: 'typed since' } });
    answer({ success: true, dataExamples: [example('1', { a: 'sent' })] });
    await saving;

    expect(state.isSchemaDirty).toBe(false);
    expect(state.isExamplesDirty).toBe(true);
  });

  it('leaves the format setting changed since unsaved', async () => {
    const { state, answer } = pending<Saved>('onSaveSchema', [], { checkFormats: true });
    state.setDraftSchema(withFields('a', 'b'));
    const saving = state.saveSchema();
    state.setCheckFormats(false);
    answer({ success: true });
    await saving;

    expect(state.checkFormats).toBe(false);
    expect(state.isSchemaDirty).toBe(true);
  });

  it('knows a schema imported as JSON since from the one that was sent', async () => {
    const { state, answer } = pending<Saved>('onSaveSchema');
    state.setDraftSchema(withFields('a', 'b'));
    const saving = state.saveSchema();
    state.setRawJsonSchema({ type: 'object', oneOf: [{}, {}] }, 'json-only');
    answer({ success: true });
    await saving;

    expect(state.isSchemaDirty).toBe(true);
  });
});

it('saving one example leaves the changes to another unsaved', async () => {
  const { state, answer } = pending<{ success: boolean; example?: DataExample }>(
    'onUpdateDataExample',
    [example('1'), example('2')],
  );
  state.updateDraftExample('2', { data: { a: 'unsaved' } });
  const saving = state.saveSingleExample('1', { data: { a: 'saved' } });
  answer({ success: true, example: example('1', { a: 'saved' }) });
  await saving;

  expect(state.isExamplesDirty).toBe(true);
  state.updateDraftExample('2', { data: {} });
  expect(state.isExamplesDirty).toBe(false);
});

it('sees a schema opened as JSON again as changed after another was saved over it', async () => {
  const { state, answer } = pending<Saved>('onSaveSchema');
  const raw = { type: 'object', oneOf: [{}, {}] };
  state.setRawJsonSchema(raw, 'json-only', true);
  state.setRawJsonSchema(null, 'visual');
  state.setDraftSchema(withFields('a'));
  const saving = state.saveSchema();
  answer({ success: true });
  await saving;
  expect(state.isSchemaDirty).toBe(false);

  state.setRawJsonSchema(raw, 'json-only');
  expect(state.isSchemaDirty).toBe(true);
});

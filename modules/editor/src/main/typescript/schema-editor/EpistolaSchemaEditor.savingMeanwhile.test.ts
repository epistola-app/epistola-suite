// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { DataExample, JsonSchema, SaveSchemaResult } from './types.js';

afterEach(() => document.body.replaceChildren());

const schema: JsonSchema = {
  type: 'object',
  properties: { a: { type: 'string' }, b: { type: 'string' } },
};

/** An editor whose host keeps each save waiting until it is answered. */
async function mount(examples: DataExample[]) {
  const saves: { schema: JsonSchema | null; answer: (result: SaveSchemaResult) => void }[] = [];
  const saveControls = document.createElement('div');
  const editor = new EpistolaSchemaEditor();
  editor.init(schema, examples, {
    onSaveSchema: (sent) =>
      new Promise((answer) => saves.push({ schema: structuredClone(sent), answer })),
  });
  document.body.append(editor, saveControls);
  editor.setSaveControlsContainer(saveControls);
  await editor.updateComplete;

  const settle = async () => {
    await new Promise((resolve) => setTimeout(resolve, 0));
    await editor.updateComplete;
  };
  const click = async (root: HTMLElement, selector: string) => {
    root.querySelector<HTMLButtonElement>(selector)!.click();
    await settle();
  };
  return { editor, saves, saveControls, settle, click };
}

const fieldNames = (value: JsonSchema | null | undefined) => Object.keys(value?.properties ?? {});

describe('a field added while a save is under way', () => {
  it('stays unsaved, is saved next, and can still be undone', async () => {
    const { editor, saves, saveControls, settle, click } = await mount([
      { id: 'example-1', name: 'Example 1', data: {} },
    ]);
    await click(editor, '.dc-toolbar .dc-add-field-btn');
    await click(saveControls, '.dc-save-btn');
    await click(editor, '.dc-toolbar .dc-add-field-btn');
    saves[0].answer({ success: true });
    await settle();

    expect(fieldNames(saves[0].schema)).toEqual(['a', 'b', 'field1']);
    expect(editor.contractState?.isSchemaDirty).toBe(true);
    expect(saveControls.textContent).toContain('Unsaved changes');

    await click(saveControls, '.dc-save-btn');
    expect(fieldNames(saves[1].schema)).toEqual(['a', 'b', 'field1', 'field2']);
    saves[1].answer({ success: false, error: 'no' });
    await settle();

    await click(editor, 'button[title="Undo (Ctrl+Z)"]');
    expect(fieldNames(editor.contractState?.schema)).toEqual(['a', 'b', 'field1']);
    expect(editor.contractState?.isSchemaDirty).toBe(false);
  });

  it('keeps the values of a removed field for undo when the save gave the example its id', async () => {
    const { editor, saves, saveControls, settle, click } = await mount([
      { id: 'nano-1', name: 'New', data: { a: 'first', b: 'second' } },
    ]);
    // The first field, `a`, is selected on open.
    await click(editor, '.dc-detail-delete-btn');
    await click(saveControls, '.dc-save-btn');
    await click(editor, '.dc-toolbar .dc-add-field-btn');
    saves[0].answer({
      success: true,
      dataExamples: [{ id: 'new', name: 'New', data: { b: 'second' } }],
    });
    await settle();
    expect(editor.contractState?.dataExamples[0].id).toBe('new');

    await click(editor, 'button[title="Undo (Ctrl+Z)"]');
    await click(editor, 'button[title="Undo (Ctrl+Z)"]');
    expect(editor.contractState?.dataExamples[0].data).toEqual({ a: 'first', b: 'second' });
  });
});

describe('an example changed while the save that gives it its id is under way', () => {
  it('stays the one being edited, is saved next, and the change can be undone', async () => {
    const { editor, saves, saveControls, settle, click } = await mount([
      { id: 'nano-1', name: 'New', data: { a: 'first' } },
    ]);
    const typeInFirstField = async (value: string) => {
      const input = editor.querySelector<HTMLInputElement>('.dc-tree-input')!;
      input.value = value;
      input.dispatchEvent(new Event('change', { bubbles: true }));
      await settle();
    };
    await typeInFirstField('second');
    await click(editor, '.dc-toolbar .dc-add-field-btn');
    await click(saveControls, '.dc-save-btn');
    await typeInFirstField('third');
    saves[0].answer({
      success: true,
      dataExamples: [{ id: 'new', name: 'New', data: { a: 'second' } }],
    });
    await settle();

    expect(editor.contractState?.dataExamples).toEqual([
      { id: 'new', name: 'New', data: { a: 'third' } },
    ]);
    expect(saveControls.textContent).toContain('Unsaved changes');
    expect(editor.querySelector<HTMLInputElement>('.dc-tree-input')!.value).toBe('third');

    await click(editor, '.dc-example-toolbar-btn[title="Undo (Ctrl+Z)"]');
    expect(editor.contractState?.dataExamples[0].data).toEqual({ a: 'second' });
    expect(editor.contractState?.isExamplesDirty).toBe(false);
  });
});

describe('a save nothing was changed during', () => {
  it('leaves nothing to undo', async () => {
    const { editor, saves, saveControls, settle, click } = await mount([
      { id: 'example-1', name: 'Example 1', data: {} },
    ]);
    await click(editor, '.dc-toolbar .dc-add-field-btn');
    await click(saveControls, '.dc-save-btn');
    saves[0].answer({ success: true });
    await settle();

    expect(saveControls.textContent).toContain('Saved');
    expect(editor.querySelector<HTMLButtonElement>('button[title="Undo (Ctrl+Z)"]')!.disabled).toBe(
      true,
    );
  });
});

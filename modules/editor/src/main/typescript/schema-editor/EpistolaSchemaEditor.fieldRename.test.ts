// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { SchemaCommand } from './schema/commands.js';
import type { DataExample, JsonSchema, SchemaField } from './types.js';

afterEach(() => document.body.replaceChildren());

const schema: JsonSchema = {
  type: 'object',
  properties: {
    a: { type: 'string' },
    b: { type: 'integer' },
    address: { type: 'object', properties: { city: { type: 'string' } } },
  },
  required: ['a', 'b'],
};
const data = { a: 'first', b: 2, address: { city: 'Utrecht' } };

async function rename(to: string) {
  const editor = new EpistolaSchemaEditor();
  editor.init(schema, [{ id: 'example-1', name: 'Example 1', data }], {});
  document.body.append(editor);
  await editor.updateComplete;

  // The first field, `a`, is selected on open.
  const name = editor.querySelector<HTMLInputElement>('[data-schema-field-name]')!;
  name.value = to;
  name.dispatchEvent(new Event('change'));
  await editor.updateComplete;
  return { editor, name };
}

describe('renaming a field', () => {
  it('refuses the name of a field beside it, keeping both and their example values', async () => {
    const { editor, name } = await rename('b');

    expect(editor.contractState?.schema).toEqual(schema);
    expect(editor.contractState?.dataExamples[0].data).toEqual(data);
    expect(name.value).toBe('a');
  });

  it('accepts the name of a field in another object', async () => {
    const { editor } = await rename('city');

    expect(Object.keys(editor.contractState!.schema!.properties!)).toEqual([
      'city',
      'b',
      'address',
    ]);
    expect(editor.contractState?.dataExamples[0].data).toEqual({
      city: 'first',
      b: 2,
      address: { city: 'Utrecht' },
    });
  });
});

describe("undoing an example's change after the schema changed", () => {
  async function editExample() {
    const editor = new EpistolaSchemaEditor();
    editor.init(schema, [{ id: 'example-1', name: 'Example 1', data }], {});
    document.body.append(editor);
    await editor.updateComplete;
    const input = editor.querySelector<HTMLInputElement>('.dc-examples-section #dc-field-a')!;
    input.value = 'changed';
    input.dispatchEvent(new Event('change'));
    await editor.updateComplete;
    expect(exampleOf(editor)).toEqual({ ...data, a: 'changed' });
    return editor;
  }
  const exampleOf = (editor: EpistolaSchemaEditor) => editor.contractState!.dataExamples[0].data;
  const undo = async (editor: EpistolaSchemaEditor, section: string) => {
    editor.querySelector<HTMLButtonElement>(`${section} button[title="Undo (Ctrl+Z)"]`)!.click();
    await editor.updateComplete;
  };
  const undoSchema = (editor: EpistolaSchemaEditor) =>
    undo(editor, '.dc-section:not(.dc-examples-section)');
  const undoExample = (editor: EpistolaSchemaEditor) => undo(editor, '.dc-examples-section');

  it('keeps the new name of a renamed field', async () => {
    const editor = await editExample();
    const name = editor.querySelector<HTMLInputElement>('[data-schema-field-name]')!;
    name.value = 'first';
    name.dispatchEvent(new Event('change'));
    await editor.updateComplete;

    await undoExample(editor);
    expect(exampleOf(editor)).toEqual({ first: 'first', b: 2, address: { city: 'Utrecht' } });
  });

  it('does not bring back the value of a removed field', async () => {
    const editor = await editExample();
    editor.querySelector<HTMLButtonElement>('.dc-detail-delete-btn')!.click();
    await editor.updateComplete;

    await undoExample(editor);
    expect(exampleOf(editor)).toEqual({ b: 2, address: { city: 'Utrecht' } });
  });

  describe('with the field removed after its value changed', () => {
    type Internals = {
      _executeCommand: (command: SchemaCommand) => string | null;
      _undo: () => void;
      _undoExampleData: () => void;
      _redoExampleData: () => void;
      _updateExampleData: (id: string, path: string, value: unknown) => void;
      _visualSchema: { fields: SchemaField[] };
      contractState: { dataExamples: DataExample[] };
    };
    const fieldId = (editor: Internals, name: string) =>
      editor._visualSchema.fields.find((field) => field.name === name)!.id;
    const values = (editor: Internals) => editor.contractState.dataExamples[0].data;

    /** With `a` changed from old to new, and then its field removed. */
    const changedThenRemoved = async () => {
      const element = new EpistolaSchemaEditor();
      const properties = { a: { type: 'string' }, b: { type: 'integer' } };
      element.init(
        { type: 'object', properties } as JsonSchema,
        [{ id: 'example-1', name: 'Example 1', data: { a: 'old', b: 1 } }],
        {},
      );
      document.body.append(element);
      await element.updateComplete;
      const editor = element as unknown as Internals;
      editor._updateExampleData('example-1', 'a', 'new');
      editor._executeCommand({ type: 'deleteField', fieldId: fieldId(editor, 'a') });
      return editor;
    };

    it('undoes the change after a rename made since is undone too', async () => {
      const editor = await changedThenRemoved();
      editor._executeCommand({
        type: 'updateField',
        fieldId: fieldId(editor, 'b'),
        updates: { name: 'c' },
      });
      editor._undo();
      editor._undo();
      expect(values(editor)).toEqual({ a: 'new', b: 1 });

      editor._undoExampleData();
      expect(values(editor)).toEqual({ a: 'old', b: 1 });
    });

    it('brings back the value as it was when the change was undone first', async () => {
      const editor = await changedThenRemoved();
      editor._undoExampleData();
      editor._undo();
      expect(values(editor)).toEqual({ a: 'old', b: 1 });

      editor._redoExampleData();
      expect(values(editor)).toEqual({ a: 'new', b: 1 });
    });

    it('brings that value back also after another change', async () => {
      const editor = await changedThenRemoved();
      editor._undoExampleData();
      editor._updateExampleData('example-1', 'b', 2);
      editor._undo();
      expect(values(editor)).toEqual({ a: 'old', b: 2 });
    });
  });

  it('undoes the change once the removal is undone', async () => {
    const editor = await editExample();
    editor.querySelector<HTMLButtonElement>('.dc-detail-delete-btn')!.click();
    await editor.updateComplete;
    await undoSchema(editor);
    expect(exampleOf(editor)).toEqual({ ...data, a: 'changed' });

    await undoExample(editor);
    expect(exampleOf(editor)).toEqual(data);
  });
});

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { JsonSchema } from './types.js';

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

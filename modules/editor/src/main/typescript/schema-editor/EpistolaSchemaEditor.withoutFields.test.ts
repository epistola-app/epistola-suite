// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { JsonSchema } from './types.js';

/** A schema without fields of its own can still say something: a title, or what a map holds. */

afterEach(() => document.body.replaceChildren());

const map = { title: 'Map', type: 'object', additionalProperties: { type: 'string' } };

async function mount(schema: object | null) {
  const editor = new EpistolaSchemaEditor();
  editor.init(
    structuredClone(schema) as JsonSchema | null,
    [{ id: 'example-1', name: 'Example 1', data: {} }],
    {},
  );
  document.body.append(editor);
  await editor.updateComplete;
  const click = async (selector: string) => {
    editor.querySelector<HTMLButtonElement>(selector)!.click();
    await editor.updateComplete;
  };
  return { editor, click };
}

const ADD = '.dc-toolbar .dc-add-field-btn';
const UNDO = 'button[title="Undo (Ctrl+Z)"]';
const DELETE = '.dc-detail-delete-btn';

describe('a schema without fields', () => {
  it('is unchanged when the only field added to it is undone', async () => {
    const { editor, click } = await mount(map);
    await click(ADD);
    await click(UNDO);

    expect(editor.contractState?.schemaToSave).toEqual(map);
    expect(editor.contractState?.isSchemaDirty).toBe(false);
  });

  it('keeps its own keywords when the only field is deleted', async () => {
    const { editor, click } = await mount({ ...map, properties: { a: { type: 'string' } } });
    await click(DELETE);

    expect(editor.contractState?.schemaToSave).toEqual({ ...map, properties: {} });
  });

  it('is imported with its keywords', async () => {
    const { editor, click } = await mount(null);
    await click('button[title="Import a JSON Schema"]');
    editor.querySelector<HTMLTextAreaElement>('#dc-import-textarea')!.value = JSON.stringify(map);
    await click('.dc-import-dialog .ep-btn-primary');

    expect(editor.contractState?.schemaToSave).toEqual({ ...map, properties: {} });
  });

  it('is no schema when it says nothing', async () => {
    const { editor, click } = await mount(null);
    await click(ADD);
    await click(DELETE);

    expect(editor.contractState?.schemaToSave).toBeNull();
    expect(editor.contractState?.isSchemaDirty).toBe(false);
  });
});

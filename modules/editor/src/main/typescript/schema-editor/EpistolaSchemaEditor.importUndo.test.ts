// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { JsonSchema } from './types.js';

/** Undoing an import brings the contract back as it was: its schema, and how it is shown. */

afterEach(() => document.body.replaceChildren());

type Json = Record<string, unknown>;

const readOnly: Json = {
  type: 'object',
  properties: {
    id: { type: ['string', 'integer'] },
    size: { type: 'array', prefixItems: [{ type: 'number' }, { type: 'number' }] },
  },
};
const simple: Json = { type: 'object', properties: { name: { type: 'string' } } };

async function mount(schema: Json) {
  const editor = new EpistolaSchemaEditor();
  editor.init(
    structuredClone(schema) as unknown as JsonSchema,
    [{ id: 'example-1', name: 'Example 1', data: {} }],
    {},
  );
  document.body.append(editor);
  await editor.updateComplete;
  return editor;
}

async function importSchema(editor: EpistolaSchemaEditor, schema: Json) {
  editor.querySelector<HTMLButtonElement>('button[title="Import a JSON Schema"]')!.click();
  await editor.updateComplete;
  editor.querySelector<HTMLTextAreaElement>('#dc-import-textarea')!.value = JSON.stringify(schema);
  editor.querySelector<HTMLButtonElement>('.dc-import-dialog .ep-btn-primary')!.click();
  await editor.updateComplete;
}

async function press(editor: EpistolaSchemaEditor, key: string, shiftKey = false) {
  window.dispatchEvent(new KeyboardEvent('keydown', { key, shiftKey, ctrlKey: true }));
  await editor.updateComplete;
}

describe('undoing an import', () => {
  it('brings a read-only contract back read-only and unchanged', async () => {
    const editor = await mount(readOnly);
    await importSchema(editor, simple);
    expect(editor.contractState?.schemaEditMode).toBe('visual');

    editor.querySelector<HTMLButtonElement>('button[title="Undo (Ctrl+Z)"]')!.click();
    await editor.updateComplete;

    expect(editor.contractState?.schemaEditMode).toBe('json-only');
    expect(editor.contractState?.schemaToSave).toEqual(readOnly);
    expect(editor.contractState?.isSchemaDirty).toBe(false);
    expect(editor.textContent).toContain('Visual editor is disabled');
    expect(editor.textContent).toContain('$.properties.id.type');
  });

  it('brings the import back on redo', async () => {
    const editor = await mount(readOnly);
    await importSchema(editor, simple);
    await press(editor, 'z');
    await press(editor, 'z', true);

    expect(editor.contractState?.schemaEditMode).toBe('visual');
    expect(editor.contractState?.schemaToSave).toEqual(simple);
  });

  it('brings the fields back after importing a schema that opens read-only', async () => {
    const editor = await mount(simple);
    await importSchema(editor, readOnly);
    expect(editor.contractState?.schemaEditMode).toBe('json-only');

    await press(editor, 'z');

    expect(editor.contractState?.schemaEditMode).toBe('visual');
    expect(editor.contractState?.schemaToSave).toEqual(simple);
    expect(editor.contractState?.isSchemaDirty).toBe(false);
  });

  it('brings a contract shown inlined back as it is stored, and says that it is', async () => {
    const stored: Json = {
      type: 'object',
      $defs: { name: { type: 'string', maxLength: 80 } },
      properties: { name: { $ref: '#/$defs/name' } },
    };
    const editor = await mount(stored);
    await importSchema(editor, simple);
    expect(editor.textContent).not.toContain('are shown inlined');
    await press(editor, 'z');

    expect(editor.contractState?.schemaToSave).toEqual(stored);
    expect(editor.contractState?.isSchemaDirty).toBe(false);
    expect(editor.textContent).toContain('are shown inlined');
  });
});

describe('undo while typing in the import dialog', () => {
  for (const [what, schema] of [
    ['read-only', readOnly],
    ['visual', simple],
  ] as const) {
    it(`is the text's own for a ${what} contract, and leaves the contract alone`, async () => {
      const other: Json = { type: 'object', properties: { city: { type: 'string' } } };
      const editor = await mount(other);
      await importSchema(editor, schema);
      editor.querySelector<HTMLButtonElement>('button[title="Import a JSON Schema"]')!.click();
      await editor.updateComplete;

      const undo = new KeyboardEvent('keydown', {
        key: 'z',
        ctrlKey: true,
        bubbles: true,
        cancelable: true,
      });
      editor.querySelector('#dc-import-textarea')!.dispatchEvent(undo);
      await editor.updateComplete;

      expect(undo.defaultPrevented).toBe(false);
      expect(editor.contractState?.schemaToSave).toEqual(schema);
    });
  }
});

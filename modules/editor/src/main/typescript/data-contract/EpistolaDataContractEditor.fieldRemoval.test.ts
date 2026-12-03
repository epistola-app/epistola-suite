// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import { EpistolaDataContractEditor } from './EpistolaDataContractEditor.js';
import type { SchemaCommand } from './schema/commands.js';
import type { DataExample, JsonObject, JsonSchema, SchemaField } from './types.js';

/**
 * Removing a field from the contract removes its values from the examples, in the same undoable
 * step. The values used to stay: invisible in the example editor, which shows only what the schema
 * knows, so they could not be removed there (#1519).
 */

const schema: JsonSchema = {
  type: 'object',
  properties: {
    name: { type: 'string' },
    note: { type: 'string' },
    customer: {
      type: 'object',
      properties: { email: { type: 'string' }, phone: { type: 'string' } },
    },
    lines: {
      type: 'array',
      items: {
        type: 'object',
        properties: { sku: { type: 'string' }, colour: { type: 'string' } },
      },
    },
  },
};

const exampleData: JsonObject = {
  name: 'Jan',
  note: 'Call first',
  customer: { email: 'jan@example.com', phone: '0612345678' },
  lines: [
    { sku: 'A-1', colour: 'red' },
    { sku: 'B-2', colour: 'blue' },
  ],
};

type EditorInternals = {
  _executeCommand: (command: SchemaCommand) => string | null;
  _undo: () => void;
  _redo: () => void;
  _updateExampleData: (id: string, path: string, value: unknown) => void;
  _visualSchema: { fields: SchemaField[] };
};

async function mountEditor(
  examples: DataExample[] = [{ id: 'example-1', name: 'Example 1', data: exampleData }],
) {
  const editor = new EpistolaDataContractEditor();
  editor.init(schema, structuredClone(examples), {});
  document.body.append(editor);
  await editor.updateComplete;
  return editor;
}

function internals(editor: EpistolaDataContractEditor): EditorInternals {
  return editor as unknown as EditorInternals;
}

/** The id of the field at [path] (names from the root), as the visual schema has it. */
function fieldId(editor: EpistolaDataContractEditor, ...path: string[]): string {
  let fields = internals(editor)._visualSchema.fields;
  let found: SchemaField | undefined;
  for (const name of path) {
    found = fields.find((field) => field.name === name);
    if (!found) throw new Error(`no field ${path.join('.')}`);
    fields = ('nestedFields' in found ? found.nestedFields : undefined) ?? [];
  }
  return found!.id;
}

function data(editor: EpistolaDataContractEditor): JsonObject {
  return editor.contractState!.dataExamples[0].data;
}

afterEach(() => document.body.replaceChildren());

describe('removing a contract field (#1519)', () => {
  it('removes a top-level field from every example', async () => {
    const editor = await mountEditor([
      { id: 'example-1', name: 'Example 1', data: exampleData },
      { id: 'example-2', name: 'Example 2', data: { name: 'Piet', note: 'Morning' } },
    ]);

    internals(editor)._executeCommand({ type: 'deleteField', fieldId: fieldId(editor, 'note') });

    for (const example of editor.contractState!.dataExamples) {
      expect(example.data).not.toHaveProperty('note');
      expect(example.data).toHaveProperty('name');
    }
  });

  it('removes a nested field and a field of array items', async () => {
    const editor = await mountEditor();

    internals(editor)._executeCommand({
      type: 'deleteField',
      fieldId: fieldId(editor, 'customer', 'phone'),
    });
    internals(editor)._executeCommand({
      type: 'deleteField',
      fieldId: fieldId(editor, 'lines', 'colour'),
    });

    expect(data(editor).customer).toEqual({ email: 'jan@example.com' });
    expect(data(editor).lines).toEqual([{ sku: 'A-1' }, { sku: 'B-2' }]);
  });

  it('brings the values back on undo, and removes them again on redo', async () => {
    const editor = await mountEditor();

    internals(editor)._executeCommand({ type: 'deleteField', fieldId: fieldId(editor, 'note') });
    internals(editor)._undo();
    expect(data(editor).note).toBe('Call first');

    internals(editor)._redo();
    expect(data(editor)).not.toHaveProperty('note');
  });

  it('moves the values back when a rename is undone', async () => {
    const editor = await mountEditor();

    internals(editor)._executeCommand({
      type: 'updateField',
      fieldId: fieldId(editor, 'note'),
      updates: { name: 'remark' },
    });
    expect(data(editor).remark).toBe('Call first');

    internals(editor)._undo();
    expect(data(editor).note).toBe('Call first');
    expect(data(editor)).not.toHaveProperty('remark');
  });
  it('keeps example edits made after the removal when it is undone', async () => {
    const editor = await mountEditor();

    internals(editor)._executeCommand({ type: 'deleteField', fieldId: fieldId(editor, 'note') });
    internals(editor)._updateExampleData('example-1', 'name', 'Piet');
    internals(editor)._undo();

    expect(data(editor).note).toBe('Call first');
    expect(data(editor).name).toBe('Piet');
  });

  it('puts removed values back into array items, also after an item was added', async () => {
    const editor = await mountEditor();

    internals(editor)._executeCommand({
      type: 'deleteField',
      fieldId: fieldId(editor, 'lines', 'colour'),
    });
    internals(editor)._updateExampleData('example-1', 'lines.2', { sku: 'C-3' });
    internals(editor)._undo();

    expect(data(editor).lines).toEqual([
      { sku: 'A-1', colour: 'red' },
      { sku: 'B-2', colour: 'blue' },
      { sku: 'C-3' },
    ]);
  });
});

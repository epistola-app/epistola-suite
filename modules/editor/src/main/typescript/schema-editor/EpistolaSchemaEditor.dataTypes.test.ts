// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it, vi } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import { REACH } from './data-types.fixture.js';
import type { ReachableDataTypes } from './data-types.js';
import type { DataExample, JsonObject, JsonSchema } from './types.js';

afterEach(() => document.body.replaceChildren());

const letter = {
  type: 'object',
  properties: {
    name: { type: 'string' },
    to: { $ref: 'epistola:dataType/shared/address' },
  },
  required: ['to'],
} as unknown as JsonSchema;

async function mount(
  schema: JsonSchema,
  examples: DataExample[],
  dataTypes: ReachableDataTypes | null = REACH,
) {
  const editor = new EpistolaSchemaEditor();
  editor.init(schema, examples, {}, false, {}, 'data contract', { dataTypes });
  document.body.append(editor);
  await editor.updateComplete;
  return editor;
}

async function select(editor: EpistolaSchemaEditor, fieldId: string) {
  editor.querySelector<HTMLElement>(`[data-field-id="${fieldId}"]`)!.click();
  await editor.updateComplete;
}

function errorsOf(editor: EpistolaSchemaEditor, exampleId: string) {
  return (
    (
      editor as unknown as { _exampleValidationErrors: Map<string, { path: string }[]> }
    )._exampleValidationErrors.get(exampleId) ?? []
  );
}

describe('a data contract that names data types', () => {
  it('opens in the visual editor, the field showing its data type by name', async () => {
    const editor = await mount(letter, [
      { id: 'one', name: 'One', data: { to: { city: 'Utrecht' } } },
    ]);

    expect(editor.contractState?.schemaEditMode).toBe('visual');
    expect(
      editor.querySelector('[data-field-id="field:to"] .dc-field-type-badge')?.textContent,
    ).toBe('Address');
  });

  it("shows the data type's fields read-only, with a link to the data type", async () => {
    const editor = await mount(letter, []);
    await select(editor, 'field:to');

    const fields = editor.querySelector('[data-testid="dc-data-type-fields"]')!;
    expect([...fields.querySelectorAll('code')].map((c) => c.textContent)).toEqual([
      'city',
      'postcode',
    ]);
    // The field view merges a data type the data type names into it: the postcode is text.
    expect([...fields.querySelectorAll('.dc-field-type-badge')].map((b) => b.textContent)).toEqual([
      'Text',
      'Text',
    ]);
    expect(fields.querySelector('a')?.getAttribute('href')).toBe(
      '/tenants/t/catalogs/acme/shared/data-types/address',
    );
    expect(
      editor.querySelector<HTMLSelectElement>('[data-testid="dc-field-type-select"]')?.value,
    ).toBe('dataType:epistola:dataType/shared/address');
  });

  it("checks each example against the data types' fields, a value from a data type's example too", async () => {
    const editor = await mount(letter, [
      { id: 'bare', name: 'Bare', data: { to: { postcode: '3511 AB' } } },
      { id: 'long', name: 'Long', data: { to: { city: 'Utrecht', postcode: 'far too long' } } },
      {
        id: 'taken',
        name: 'Taken',
        data: {
          to: { $epistolaExample: 'epistola:dataType/shared/address#utrecht' },
        } as unknown as JsonObject,
      },
    ]);

    expect(errorsOf(editor, 'bare').map((e) => e.path)).toEqual(['$.to.city']);
    expect(errorsOf(editor, 'long').map((e) => e.path)).toEqual(['$.to.postcode']);
    expect(errorsOf(editor, 'taken')).toEqual([]);
  });

  it('makes a field a data type from the type list, which lists its own and its declared catalogs', async () => {
    const editor = await mount(letter, []);
    await select(editor, 'field:name');
    const typeSelect = editor.querySelector<HTMLSelectElement>(
      '[data-testid="dc-field-type-select"]',
    )!;
    expect(
      [...typeSelect.querySelectorAll('optgroup option')].map((o) => o.textContent?.trim()),
    ).toEqual(['Salutation', 'Address (Shared)']);

    typeSelect.value = 'dataType:epistola:dataType/salutation';
    typeSelect.dispatchEvent(new Event('change'));
    await editor.updateComplete;

    expect(editor.contractState!.schema?.properties?.name).toEqual({
      $ref: 'epistola:dataType/salutation',
    });
  });

  it('says so when a field names a data type not reached, and keeps it', async () => {
    const lost = {
      type: 'object',
      properties: { to: { $ref: 'epistola:dataType/nothing' } },
    } as unknown as JsonSchema;
    const editor = await mount(lost, []);
    await select(editor, 'field:to');

    expect(editor.contractState?.schemaEditMode).toBe('visual');
    expect(editor.querySelector('[data-testid="dc-data-type-missing"]')?.textContent).toContain(
      'epistola:dataType/nothing',
    );
    expect(editor.contractState!.schema).toEqual(lost);
  });

  it('without the data types reached, still shows the field, and checks nothing inside it', async () => {
    const editor = await mount(
      letter,
      [{ id: 'bare', name: 'Bare', data: { to: { postcode: '3511 AB' } } }],
      null,
    );

    expect(editor.contractState?.schemaEditMode).toBe('visual');
    expect(errorsOf(editor, 'bare')).toEqual([]);
  });

  it("shows a value taken from a data type's example, offers the others and detaches it", async () => {
    const taken = { $epistolaExample: 'epistola:dataType/shared/address#utrecht' };
    const editor = await mount(letter, [
      { id: 'one', name: 'One', data: { to: taken } as unknown as JsonObject },
    ]);

    const select = editor.querySelector<HTMLSelectElement>(
      '[data-testid="dc-example-taken-select"]',
    )!;
    expect(select.selectedOptions[0].textContent?.trim()).toBe('Utrecht · example of Address');
    // It is not a value the contract does not describe.
    expect(editor.querySelector('.dc-unknown-values')).toBeNull();

    editor.querySelector<HTMLButtonElement>('[data-testid="dc-example-detach"]')!.click();
    await editor.updateComplete;

    expect(editor.contractState!.dataExamples[0].data).toEqual({
      to: { city: 'Utrecht', postcode: '3511 AB' },
    });
    expect(editor.querySelector('[data-testid="dc-example-taken-select"]')).toBeNull();
  });

  it('offers a field that is a data type one of its examples, in place of its own value', async () => {
    const editor = await mount(letter, [{ id: 'one', name: 'One', data: {} }]);

    const take = editor.querySelector<HTMLSelectElement>('[data-testid="dc-example-take-select"]')!;
    take.value = 'epistola:dataType/shared/address#utrecht';
    take.dispatchEvent(new Event('change'));
    await editor.updateComplete;

    expect(editor.contractState!.dataExamples[0].data).toEqual({
      to: { $epistolaExample: 'epistola:dataType/shared/address#utrecht' },
    });
    expect(errorsOf(editor, 'one')).toEqual([]);
    expect(editor.querySelector('[data-testid="dc-example-taken-select"]')).not.toBeNull();
  });

  it("saves a schema change without asking to fix a value taken from a data type's example", async () => {
    const onSaveSchema = vi.fn(async () => ({ success: true }));
    const editor = new EpistolaSchemaEditor();
    const taken = { $epistolaExample: 'epistola:dataType/shared/address#utrecht' };
    editor.init(
      letter,
      [{ id: 'one', name: 'One', data: { to: taken } as unknown as JsonObject }],
      { onSaveSchema },
      false,
      {},
      'data contract',
      { dataTypes: REACH },
    );
    document.body.append(editor);
    await editor.updateComplete;
    const internals = editor as unknown as {
      _executeCommand(command: unknown): void;
      _saveAll(): Promise<void>;
      _showMigrationDialog: boolean;
    };

    internals._executeCommand({
      type: 'updateField',
      fieldId: 'field:name',
      updates: { description: 'Who writes' },
    });
    await internals._saveAll();

    expect(internals._showMigrationDialog).toBe(false);
    expect(onSaveSchema).toHaveBeenCalledOnce();
  });
});

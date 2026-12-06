// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import { REACH, REACH_WITH_CLOSED } from './data-types.fixture.js';
import type { ReachableDataTypes } from './data-types.js';
import type { DataExample, JsonSchema } from './types.js';

afterEach(() => document.body.replaceChildren());

const ADDRESS = 'epistola:dataType/shared/address';

const based = {
  $schema: 'http://json-schema.org/draft-07/schema#',
  allOf: [{ $ref: ADDRESS }],
  type: 'object',
  properties: { reference: { type: 'string' } },
  required: ['reference'],
} as unknown as JsonSchema;

const plain = {
  $schema: 'http://json-schema.org/draft-07/schema#',
  type: 'object',
  properties: { reference: { type: 'string' } },
} as unknown as JsonSchema;

async function mount(
  schema: JsonSchema,
  examples: DataExample[],
  dataTypes: ReachableDataTypes = REACH,
) {
  const editor = new EpistolaSchemaEditor();
  editor.init(schema, examples, {}, false, {}, 'data contract', { dataTypes });
  document.body.append(editor);
  await editor.updateComplete;
  return editor;
}

function errorsOf(editor: EpistolaSchemaEditor, exampleId: string) {
  return (
    (
      editor as unknown as { _exampleValidationErrors: Map<string, { path: string }[]> }
    )._exampleValidationErrors.get(exampleId) ?? []
  );
}

function baseSelect(editor: EpistolaSchemaEditor) {
  return editor.querySelector<HTMLSelectElement>('[data-testid="dc-based-on-select"]')!;
}

async function choose(select: HTMLSelectElement, value: string, editor: EpistolaSchemaEditor) {
  select.value = value;
  select.dispatchEvent(new Event('change'));
  await editor.updateComplete;
}

describe('a data contract based on a data type', () => {
  it("opens in the visual editor, showing the data type's fields read-only beside its own", async () => {
    const editor = await mount(based, []);

    expect(editor.contractState?.schemaEditMode).toBe('visual');
    expect(baseSelect(editor).value).toBe(ADDRESS);
    const baseFields = editor.querySelector(
      '[data-testid="dc-based-on"] [data-testid="dc-data-type-fields"]',
    )!;
    expect([...baseFields.querySelectorAll('code')].map((c) => c.textContent)).toEqual([
      'city',
      'postcode',
    ]);
    expect(baseFields.querySelector('a')?.getAttribute('href')).toBe(
      '/tenants/t/catalogs/acme/shared/data-types/address',
    );
    expect(editor.querySelector('[data-field-id="field:reference"]')).not.toBeNull();
  });

  it('is based on an object data type chosen from the list, written as an allOf in draft 7, and undone', async () => {
    const editor = await mount(plain, []);
    const select = baseSelect(editor);
    // A text data type cannot be what a contract's fields are based on.
    expect([...select.options].map((o) => o.textContent?.trim())).toEqual([
      'No data type',
      'Address (Shared)',
    ]);

    await choose(select, ADDRESS, editor);

    expect(editor.contractState!.schema).toEqual({
      $schema: 'http://json-schema.org/draft-07/schema#',
      allOf: [{ $ref: ADDRESS }],
      type: 'object',
      properties: { reference: { type: 'string' } },
    });

    editor.querySelector<HTMLButtonElement>('.dc-undo-btn')!.click();
    await editor.updateComplete;
    expect(editor.contractState!.schema).toEqual(plain);
  });

  it("checks each example against the data type's fields and its own", async () => {
    const editor = await mount(based, [
      { id: 'no-city', name: 'No city', data: { reference: 'A-1' } },
      { id: 'no-reference', name: 'No reference', data: { city: 'Utrecht' } },
      {
        id: 'long',
        name: 'Long',
        data: { reference: 'A-1', city: 'Utrecht', postcode: 'far too long' },
      },
      { id: 'good', name: 'Good', data: { reference: 'A-1', city: 'Utrecht' } },
    ]);

    expect(errorsOf(editor, 'no-city').map((e) => e.path)).toEqual(['$.city']);
    expect(errorsOf(editor, 'no-reference').map((e) => e.path)).toEqual(['$.reference']);
    expect(errorsOf(editor, 'long').map((e) => e.path)).toEqual(['$.postcode']);
    expect(errorsOf(editor, 'good')).toEqual([]);
  });

  it("offers the data type's examples as the whole example, and detaches one", async () => {
    const onlyBase = { allOf: [{ $ref: ADDRESS }], type: 'object' } as unknown as JsonSchema;
    const editor = await mount(onlyBase, [{ id: 'one', name: 'One', data: {} }]);

    const take = editor.querySelector<HTMLSelectElement>('[data-testid="dc-example-take-select"]')!;
    await choose(take, `${ADDRESS}#utrecht`, editor);
    expect(editor.contractState!.dataExamples[0].data).toEqual({
      $epistolaExample: `${ADDRESS}#utrecht`,
    });
    expect(errorsOf(editor, 'one')).toEqual([]);
    expect(
      editor
        .querySelector<HTMLSelectElement>('[data-testid="dc-example-taken-select"]')!
        .selectedOptions[0].textContent?.trim(),
    ).toBe('Utrecht · example of Address');

    editor.querySelector<HTMLButtonElement>('[data-testid="dc-example-detach"]')!.click();
    await editor.updateComplete;
    expect(editor.contractState!.dataExamples[0].data).toEqual({
      city: 'Utrecht',
      postcode: '3511 AB',
    });
  });

  it('based on a data type that rejects fields it does not name, adds none of its own', async () => {
    const editor = await mount(
      { allOf: [{ $ref: 'epistola:dataType/person' }], type: 'object' } as unknown as JsonSchema,
      [],
      REACH_WITH_CLOSED,
    );

    expect(editor.querySelector('[data-testid="dc-based-on-closed"]')?.textContent).toContain(
      'Person rejects fields',
    );
    expect(editor.querySelector<HTMLButtonElement>('.dc-add-field-btn')!.disabled).toBe(true);

    // With fields of its own, such a data type cannot be chosen.
    const other = await mount(plain, [], REACH_WITH_CLOSED);
    const person = [...baseSelect(other).options].find(
      (o) => o.value === 'epistola:dataType/person',
    )!;
    expect(person.disabled).toBe(true);
  });
});

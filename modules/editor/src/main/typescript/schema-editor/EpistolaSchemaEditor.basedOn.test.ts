// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import { REACH, REACH_WITH_CLOSED } from './data-types.fixture.js';
import type { ReachableDataTypes } from './data-types.js';
import { ANY_ROOT } from './schema/value-root.js';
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

const DRAFT_2020_12 = 'https://json-schema.org/draft/2020-12/schema';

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

  it('is based on an object data type chosen from the list, written as an allOf in 2020-12, and undone', async () => {
    const editor = await mount(plain, []);
    const select = baseSelect(editor);
    // A text data type cannot be what a contract's fields are based on.
    expect([...select.options].map((o) => o.textContent?.trim())).toEqual([
      'No data type',
      'Address (Shared)',
    ]);

    await choose(select, ADDRESS, editor);

    // A schema including a data type is 2020-12 (contract ADR 0009 part 2).
    expect(editor.contractState!.schema).toEqual({
      $schema: DRAFT_2020_12,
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

describe('review findings on based on', () => {
  it('a root reference beside other allOf members keeps them when saved', async () => {
    const mixed = {
      $ref: ADDRESS,
      allOf: [{ required: ['extra'] }],
      type: 'object',
      properties: { extra: { type: 'string' } },
    } as unknown as JsonSchema;
    const saved: unknown[] = [];
    const editor = new EpistolaSchemaEditor();
    editor.init(
      mixed,
      [],
      { onSaveSchema: async (schema) => (saved.push(schema), { success: true }) },
      false,
      {},
      'data contract',
      { dataTypes: REACH },
    );
    document.body.append(editor);
    await editor.updateComplete;

    // Any edit: the schema is then written from the editor, not sent as stored.
    editor.querySelector<HTMLButtonElement>('.dc-add-field-btn')!.click();
    await editor.updateComplete;
    await editor.contractState!.saveSchema(false, true);

    expect(JSON.stringify(saved.at(-1))).toContain('"required":["extra"]');
  });

  it('a data type that is only another data type is shown as based on it', async () => {
    const editor = new EpistolaSchemaEditor();
    editor.init(
      { $ref: ADDRESS } as unknown as JsonSchema,
      [],
      {},
      false,
      { examplesRequired: false, rootTypes: ANY_ROOT },
      'data type',
      { dataTypes: REACH },
    );
    document.body.append(editor);
    await editor.updateComplete;

    expect(editor.contractState?.schemaEditMode).toBe('visual');
    expect(baseSelect(editor).value).toBe(ADDRESS);
  });
});

describe('the dialect where data types are involved (contract ADR 0009 part 2)', () => {
  it('a contract no longer based on a data type is written in the dialect it declared', async () => {
    const editor = await mount(plain, []);
    await choose(baseSelect(editor), ADDRESS, editor);
    await choose(baseSelect(editor), '', editor);

    expect(editor.contractState!.schema).toEqual(plain);
  });

  it('a contract with a field that is a data type is written in 2020-12 once edited', async () => {
    const withField = {
      $schema: 'http://json-schema.org/draft-07/schema#',
      type: 'object',
      properties: { to: { $ref: ADDRESS } },
    } as unknown as JsonSchema;
    const editor = await mount(withField, []);

    editor.querySelector<HTMLButtonElement>('.dc-add-field-btn')!.click();
    await editor.updateComplete;

    expect(editor.contractState!.schema!.$schema).toBe(DRAFT_2020_12);
  });

  it('a contract whose keywords would mean something else in 2020-12 keeps its dialect, and saving waits', async () => {
    // Draft 7 ignores unevaluatedProperties; in 2020-12, beside the base, it would refuse the data type's fields.
    const closed = {
      $schema: 'http://json-schema.org/draft-07/schema#',
      type: 'object',
      properties: { reference: { type: 'string' } },
      unevaluatedProperties: false,
    } as unknown as JsonSchema;
    const editor = await mount(closed, [{ id: 'one', name: 'One', data: {} }]);
    await choose(baseSelect(editor), ADDRESS, editor);

    expect(editor.contractState!.schema!.$schema).toBe('http://json-schema.org/draft-07/schema#');
    const view = editor as unknown as {
      _saveBlocked: boolean;
      _clientValidationMessages: string[];
    };
    expect(view._saveBlocked).toBe(true);
    expect(view._clientValidationMessages.join(' ')).toContain('unevaluatedProperties');

    // Undone, nothing includes a data type: saving is no longer held back by the dialect.
    editor.querySelector<HTMLButtonElement>('.dc-undo-btn')!.click();
    await editor.updateComplete;
    expect(view._clientValidationMessages.join(' ')).not.toContain('unevaluatedProperties');
  });

  it('a new data type is written in 2020-12, as an object and as a value', async () => {
    const editor = new EpistolaSchemaEditor();
    editor.init(
      null,
      [],
      {},
      false,
      { examplesRequired: false, rootTypes: ANY_ROOT },
      'data type',
      { dataTypes: REACH, self: 'postcode' },
    );
    document.body.append(editor);
    await editor.updateComplete;

    editor.querySelector<HTMLButtonElement>('.dc-add-field-btn')!.click();
    await editor.updateComplete;
    expect(editor.contractState!.schema!.$schema).toBe(DRAFT_2020_12);

    (editor as unknown as { _changeRootType(type: string): void })._changeRootType('string');
    await editor.updateComplete;
    expect(editor.contractState!.schema!.$schema).toBe(DRAFT_2020_12);
  });
});

describe('renaming a field of a contract based on a data type', () => {
  it("refuses the name of one of the data type's fields, keeping both example values", async () => {
    const data = { reference: 'A-1', city: 'Utrecht' };
    const editor = await mount(based, [{ id: 'e1', name: 'Example', data }]);
    const name = editor.querySelector<HTMLInputElement>('[data-schema-field-name]')!;
    name.value = 'city';
    name.dispatchEvent(new Event('change'));
    await editor.updateComplete;

    expect(editor.contractState?.dataExamples[0].data).toEqual(data);
    expect(editor.contractState?.schema).toEqual(based);
    expect(name.value).toBe('reference');
  });
});

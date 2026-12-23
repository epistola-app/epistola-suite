// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it, vi } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import { ANY_ROOT } from './schema/value-root.js';
import type { SchemaRules } from './SchemaEditorState.js';
import type { DataExample, JsonObject, JsonSchema, SaveCallbacks } from './types.js';

afterEach(() => document.body.replaceChildren());

/** A data type's rules: any root (contract ADR 0009). */
const DATA_TYPE: SchemaRules = { examplesRequired: false, rootTypes: ANY_ROOT };

const postcode = {
  $schema: 'http://json-schema.org/draft-07/schema#',
  type: 'string',
  pattern: '^[1-9][0-9]{3} ?[A-Z]{2}$',
} as unknown as JsonSchema;

const utrecht = { id: 'utrecht', name: 'Utrecht', data: '3511 AB' as unknown as JsonObject };

async function mount(
  schema: JsonSchema | null,
  examples: DataExample[],
  callbacks: SaveCallbacks = {},
  rules: SchemaRules = DATA_TYPE,
) {
  const editor = new EpistolaSchemaEditor();
  editor.init(schema, examples, callbacks, false, rules, 'data type');
  document.body.append(editor);
  await editor.updateComplete;
  return editor;
}

function rootTypeSelect(editor: EpistolaSchemaEditor) {
  return editor.querySelector<HTMLSelectElement>('[data-testid="dc-root-type-select"]');
}

async function chooseRootType(editor: EpistolaSchemaEditor, type: string) {
  const select = rootTypeSelect(editor)!;
  select.value = type;
  select.dispatchEvent(new Event('change'));
  await editor.updateComplete;
}

describe('a root other than an object, where the rules allow one', () => {
  it('opens in the visual editor as the one value, which cannot be renamed, unrequired or deleted', async () => {
    const editor = await mount(postcode, [utrecht]);

    expect(editor.contractState?.schemaEditMode).toBe('visual');
    expect(rootTypeSelect(editor)?.value).toBe('string');
    expect(editor.querySelector('.dc-add-field-btn')).toBeNull();
    expect(editor.querySelector('.dc-detail-delete-btn')).toBeNull();
    expect(editor.querySelector('.dc-detail-title')?.textContent).toBe('The value');
    expect(
      editor
        .querySelector('[data-schema-field-name]')
        ?.closest('.dc-detail-row')
        ?.hasAttribute('hidden'),
    ).toBe(true);
    expect(
      editor
        .querySelector('#dc-detail-required')
        ?.closest('.dc-detail-row')
        ?.hasAttribute('hidden'),
    ).toBe(true);
  });

  it('gives the host the value schema and the value examples, and takes stored examples back', async () => {
    const onSaveSchema = vi.fn(
      async (_schema: JsonSchema | null, _force?: boolean, dataExamples?: DataExample[]) => ({
        success: true,
        dataExamples,
      }),
    );
    const editor = await mount(postcode, [utrecht], { onSaveSchema });

    const description = editor.querySelector<HTMLTextAreaElement>('.dc-detail-textarea')!;
    description.value = 'A Dutch postcode';
    description.dispatchEvent(new Event('change'));
    await editor.updateComplete;
    const result = await editor.contractState!.saveSchema(false, true);

    expect(result.success).toBe(true);
    expect(onSaveSchema).toHaveBeenCalledWith(
      { ...postcode, description: 'A Dutch postcode' },
      false,
      [utrecht],
    );
    // What came back is wrapped again, so the editor goes on editing the value under its field.
    expect(editor.contractState!.dataExamples[0].data).toEqual({ value: '3511 AB' });
    expect(editor.contractState!.isDirty).toBe(false);
  });

  it("checks an example's value against the value schema", async () => {
    // The editor leaves `pattern` to the server; a length it checks itself.
    const short = { type: 'string', maxLength: 7 } as unknown as JsonSchema;
    const editor = await mount(short, [
      { ...utrecht, data: 'not a postcode' as unknown as JsonObject },
    ]);
    const errors = (editor as unknown as { _exampleValidationErrors: Map<string, unknown[]> })
      ._exampleValidationErrors;
    expect(errors.get('utrecht')?.length).toBeGreaterThan(0);
  });

  it('shows and copies the schema as stored', async () => {
    const editor = await mount(postcode, [utrecht]);
    const toggle = [...editor.querySelectorAll<HTMLButtonElement>('.dc-toolbar button')].find((b) =>
      b.textContent?.includes('JSON'),
    )!;
    toggle.click();
    await editor.updateComplete;
    const json = editor.querySelector('.dc-json-panel')?.textContent ?? '';
    expect(json).toContain('"pattern"');
    expect(json).not.toContain('"properties"');
  });

  it('becomes a value of another type and back to fields, and an undo brings the fields back', async () => {
    const onSaveSchema = vi.fn(async () => ({ success: true }));
    const address = {
      type: 'object',
      properties: { city: { type: 'string' } },
    } as unknown as JsonSchema;
    const editor = await mount(address, [], { onSaveSchema });
    expect(rootTypeSelect(editor)?.value).toBe('object');

    await chooseRootType(editor, 'array');
    await editor.contractState!.saveSchema();
    // A data type is 2020-12 (contract ADR 0009 part 2).
    expect(onSaveSchema).toHaveBeenLastCalledWith(
      {
        $schema: 'https://json-schema.org/draft/2020-12/schema',
        type: 'array',
        items: { type: 'string' },
      },
      false,
      undefined,
    );

    // Another value type changes the value's type.
    await chooseRootType(editor, 'integer');
    await editor.contractState!.saveSchema();
    expect(onSaveSchema).toHaveBeenLastCalledWith(
      { $schema: 'https://json-schema.org/draft/2020-12/schema', type: 'integer' },
      false,
      undefined,
    );

    (editor.querySelector('.dc-undo-btn') as HTMLButtonElement).click();
    (editor.querySelector('.dc-undo-btn') as HTMLButtonElement).click();
    await editor.updateComplete;
    expect(rootTypeSelect(editor)?.value).toBe('object');
    expect(editor.contractState!.schema?.properties).toHaveProperty('city');
  });

  it('names the data type in its text', async () => {
    const editor = await mount({ type: 'object', properties: {} } as unknown as JsonSchema, []);
    expect(editor.querySelector('.dc-add-field-btn')?.textContent).toContain(
      'Add field to data type',
    );
  });
});

describe("a data contract's root", () => {
  it('offers no choice of root type, and a value root stays JSON-only as before', async () => {
    const editor = await mount(postcode, [{ id: 'one', name: 'One', data: {} }], {}, {});
    expect(rootTypeSelect(editor)).toBeNull();
    expect(editor.contractState?.schemaEditMode).toBe('json-only');
  });
});

const saving = () =>
  vi.fn(async (_schema: JsonSchema | null, _force?: boolean, dataExamples?: DataExample[]) => ({
    success: true,
    dataExamples,
  }));

describe('review findings on a value root', () => {
  it('an imported schema the visual editor cannot show is saved as imported, not as a value', async () => {
    const onSaveSchema = saving();
    const editor = await mount(postcode, [utrecht], { onSaveSchema });
    const advanced = {
      type: 'object',
      oneOf: [{ required: ['a'] }, { required: ['b'] }],
      properties: { a: { type: 'string' }, b: { type: 'string' } },
    } as unknown as JsonSchema;

    (editor as unknown as { _importSchema(s: unknown): void })._importSchema(advanced);
    await editor.updateComplete;
    await editor.contractState!.saveSchema(false, true);

    expect(editor.contractState?.schemaEditMode).toBe('json-only');
    expect(onSaveSchema.mock.calls.at(-1)?.[0]).toEqual(advanced);
  });

  it('an example that does not fit a new value root is sent as it was, for the server to refuse', async () => {
    const onSaveSchema = saving();
    const address = {
      type: 'object',
      properties: { city: { type: 'string' } },
    } as unknown as JsonSchema;
    const home = { id: 'home', name: 'Home', data: { city: 'Utrecht' } as unknown as JsonObject };
    const editor = await mount(address, [home], { onSaveSchema });

    await chooseRootType(editor, 'string');
    await editor.contractState!.saveSchema(false, true);

    expect(onSaveSchema.mock.calls.at(-1)?.[2]?.[0]?.data).toEqual({ city: 'Utrecht' });
  });
});

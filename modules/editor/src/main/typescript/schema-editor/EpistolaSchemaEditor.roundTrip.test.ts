// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it, vi } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import { RICH_TEXT_BLOCK_SCHEMA_REF, type JsonSchema } from './types.js';

/**
 * Opening a contract, changing one field and saving must leave every other part of the contract as
 * it was stored: a save sends the whole schema, so what the editor does not carry is lost. A schema
 * the editor cannot give back opens read-only instead. Add a row here for every keyword or shape
 * the editor learns.
 */

const DRAFT_7 = 'http://json-schema.org/draft-07/schema#';
const DRAFT_2020 = 'https://json-schema.org/draft/2020-12/schema';

type Json = Record<string, unknown>;

/** A contract with the field that is edited first, and [properties] beside it. */
function contract(properties: Json, root: Json = {}): Json {
  return { type: 'object', properties: { unrelated: { type: 'string' }, ...properties }, ...root };
}

afterEach(() => document.body.replaceChildren());

async function mount(schema: Json) {
  const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
  const saveControls = document.createElement('div');
  const editor = new EpistolaSchemaEditor();
  editor.init(
    structuredClone(schema) as unknown as JsonSchema,
    [{ id: 'example-1', name: 'Example 1', data: { unrelated: 'x' } }],
    { onSaveSchema },
  );
  document.body.append(editor, saveControls);
  editor.setSaveControlsContainer(saveControls);
  await editor.updateComplete;
  return { editor, saveControls, onSaveSchema };
}

/** What the host is asked to store after the first field gets a description. */
async function savedAfterUnrelatedChange(schema: Json): Promise<unknown> {
  const { editor, saveControls, onSaveSchema } = await mount(schema);
  expect(editor.contractState?.schemaEditMode).toBe('visual');

  const description = editor.querySelector<HTMLTextAreaElement>('.dc-detail-textarea')!;
  description.value = 'Changed';
  description.dispatchEvent(new Event('change'));
  await editor.updateComplete;
  saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!.click();
  await vi.waitFor(() => expect(onSaveSchema).toHaveBeenCalledOnce());
  return onSaveSchema.mock.calls[0][0];
}

function withUnrelatedChange(schema: Json): Json {
  const properties = schema.properties as Record<string, Json>;
  const unrelated = { ...properties.unrelated, description: 'Changed' };
  return { ...schema, properties: { ...properties, unrelated } };
}

const KEPT: Record<string, Json> = {
  'both number bounds': contract({ age: { type: 'integer', minimum: 0, maximum: 120 } }),
  'only a minimum': contract({ amount: { type: 'number', minimum: 0 } }),
  'only a maximum': contract({
    discount: { type: 'number', maximum: 50 },
    age: { type: ['integer', 'null'], maximum: 120 },
    lines: {
      type: 'array',
      items: { type: 'object', properties: { count: { type: 'integer', maximum: 9 } } },
    },
  }),
  'exclusive bounds and a multiple': contract({
    amount: { type: 'number', exclusiveMinimum: 0, exclusiveMaximum: 100, multipleOf: 0.01 },
  }),
  'text rules': contract({
    code: { type: 'string', title: 'Code', pattern: '^[A-Z]+$', minLength: 2, maxLength: 10 },
  }),
  'allowed values': contract({ level: { type: 'string', enum: ['low', 'high'] } }),
  'a fixed value': contract({ kind: { type: 'string', const: 'letter' } }),
  'a number with allowed values': contract({ level: { type: 'integer', enum: [1, 2] } }),
  'fields that may be null': contract({
    note: { type: ['string', 'null'], maxLength: 20 },
    count: { type: ['integer', 'null'], minimum: 1 },
    level: { type: ['string', 'null'], enum: ['low', 'high', null] },
    since: { type: ['string', 'null'], format: 'date', enum: ['2026-01-01', null] },
  }),
  formats: contract({
    email: { type: 'string', format: 'email' },
    id: { type: 'string', format: 'uuid' },
    day: { type: 'string', format: 'date' },
    moment: { type: 'string', format: 'date-time' },
  }),
  'annotations and extensions': contract({
    reference: {
      type: 'string',
      default: 'none',
      examples: ['Z-1'],
      $comment: 'from the case system',
      deprecated: true,
      'x-source': { $ref: '#/anything' },
    },
  }),
  'a rich text field with keywords beside it': contract({
    body: { $ref: RICH_TEXT_BLOCK_SCHEMA_REF, title: 'Body', description: 'The text' },
  }),
  'a data type with keywords beside it': contract({
    home: { $ref: 'epistola:dataType/address', title: 'Home', default: {}, 'x-hint': 'street' },
    others: { type: 'array', items: { $ref: 'epistola:dataType/address', title: 'Other' } },
  }),
  'rules without effect on the type of their field': contract({
    a: { type: 'string', minimum: 1, items: { type: 'string' }, contentEncoding: 'base64' },
    b: { type: 'integer', format: 'int64', maxLength: 5 },
  }),
  'required fields on every level': contract(
    { address: { type: 'object', properties: { city: { type: 'string' } }, required: ['city'] } },
    { required: ['unrelated'] },
  ),
  'lists and the rules of their items': contract({
    tags: {
      type: 'array',
      minItems: 0,
      maxItems: 5,
      uniqueItems: true,
      items: { type: 'string', maxLength: 20, title: 'Tag' },
    },
    lines: {
      type: 'array',
      uniqueItems: false,
      items: {
        type: 'object',
        properties: { sku: { type: 'string', minLength: 3 } },
        required: ['sku'],
        additionalProperties: false,
      },
    },
    anything: { type: 'array' },
    some: { type: 'array', items: { type: 'integer' }, contains: { minimum: 3 }, minContains: 1 },
    loose: { type: 'array', items: { type: 'object' } },
  }),
  'objects and the fields they do not name': contract({
    closed: {
      type: 'object',
      properties: { a: { type: 'string' } },
      additionalProperties: false,
      minProperties: 1,
    },
    map: { type: 'object', additionalProperties: { type: 'integer', minimum: 0 } },
    open: { type: 'object', properties: {} },
  }),
  'the root keywords and the dialect': contract(
    { a: { type: 'string' } },
    {
      $schema: DRAFT_2020,
      $id: 'https://example.com/letter.json',
      title: 'Letter',
      description: 'What a letter needs',
      additionalProperties: { type: 'string' },
      'x-owner': 'letters',
    },
  ),
  'the Draft 7 dialect and a closed root': contract(
    { a: { type: 'string' } },
    { $schema: DRAFT_7, additionalProperties: false },
  ),
};

const READ_ONLY: Record<string, Json> = {
  'several branches': contract({ subject: { oneOf: [{ type: 'string' }, { type: 'integer' }] } }),
  'a definition used by the values of a map': contract(
    { prices: { type: 'object', additionalProperties: { $ref: '#/$defs/price' } } },
    { $defs: { price: { type: 'number', minimum: 0 } } },
  ),
  'a rule beside a reference, which Draft 7 ignores': contract(
    { code: { $ref: '#/definitions/code', maxLength: 5 } },
    { $schema: DRAFT_7, definitions: { code: { type: 'string', maxLength: 50 } } },
  ),
};

describe('saving an unrelated change', () => {
  it.each(Object.entries(KEPT))('keeps %s', async (_name, schema) => {
    expect(await savedAfterUnrelatedChange(schema)).toEqual(withUnrelatedChange(schema));
  });
});

describe('adding a field and undoing it', () => {
  const inlined = contract(
    { price: { $ref: '#/$defs/price' } },
    { $defs: { price: { type: 'number', maximum: 10 } } },
  );

  it.each(Object.entries({ ...KEPT, 'references shown inlined': inlined }))(
    'leaves %s as stored',
    async (_name, schema) => {
      const { editor } = await mount(schema);
      editor.querySelector<HTMLButtonElement>('.dc-toolbar .dc-add-field-btn')!.click();
      await editor.updateComplete;
      expect(editor.contractState?.isSchemaDirty).toBe(true);
      editor.querySelector<HTMLButtonElement>('button[title="Undo (Ctrl+Z)"]')!.click();
      await editor.updateComplete;

      expect(editor.contractState?.schemaToSave).toEqual(schema);
      expect(editor.contractState?.isSchemaDirty).toBe(false);
    },
  );
});

describe('a schema the editor could not give back', () => {
  it.each(Object.entries(READ_ONLY))('opens read-only and unchanged: %s', async (_name, schema) => {
    const { editor } = await mount(schema);

    expect(editor.contractState?.schemaEditMode).toBe('json-only');
    expect(editor.contractState?.schemaToSave).toEqual(schema);
    expect(editor.contractState?.isDirty).toBe(false);
  });
});

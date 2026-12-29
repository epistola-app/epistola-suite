// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it, vi } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { SchemaRules } from './SchemaEditorState.js';
import type { DataExample, JsonSchema, SaveCallbacks } from './types.js';

const DRAFT_2020 = 'https://json-schema.org/draft/2020-12/schema';

const contract = {
  $schema: DRAFT_2020,
  type: 'object',
  properties: { email: { type: 'string', format: 'email' } },
} as JsonSchema;

const examples: DataExample[] = [{ id: 'ex', name: 'Example', data: { email: 'hello' } }];

interface Internals {
  _exampleValidationErrors: Map<string, { path: string; message: string }[]>;
  _saveAll(): Promise<void>;
}

async function mount(
  rules: SchemaRules,
  callbacks: SaveCallbacks = {},
  schema: JsonSchema = contract,
  readOnly = false,
) {
  const editor = new EpistolaSchemaEditor();
  editor.init(schema, examples, callbacks, readOnly, rules);
  document.body.append(editor);
  await editor.updateComplete;
  const internals = editor as unknown as Internals;
  const toggle = () => editor.querySelector<HTMLInputElement>('[data-testid="check-formats"]');
  const errors = () => internals._exampleValidationErrors.get('ex') ?? [];
  return { editor, internals, toggle, errors };
}

afterEach(() => document.body.replaceChildren());

describe('the format check switch (contract ADR 0009 part 2)', () => {
  it('shows what the dialect does for a template without a setting, and checks examples by it', async () => {
    const { toggle, errors } = await mount({ checkFormats: null });
    expect(toggle()?.checked).toBe(false);
    expect(errors()).toEqual([]);
  });

  it('turned on, checks the examples again and asks what it breaks', async () => {
    const checkCompatibility = vi.fn<NonNullable<SaveCallbacks['checkCompatibility']>>(
      async () => ({ breakingChanges: [] }),
    );
    const { editor, toggle, errors } = await mount({ checkFormats: null }, { checkCompatibility });
    vi.useFakeTimers();
    try {
      const input = toggle()!;
      input.checked = true;
      input.dispatchEvent(new Event('change'));
      await editor.updateComplete;
      expect(errors().map((e) => e.path)).toEqual(['$.email']);
      expect(editor.contractState!.isSchemaDirty).toBe(true);
      await vi.runAllTimersAsync();
    } finally {
      vi.useRealTimers();
    }
    expect(checkCompatibility).toHaveBeenLastCalledWith(expect.anything(), { checkFormats: true });
  });

  it('a save sends the setting', async () => {
    const onSaveSchema = vi.fn<NonNullable<SaveCallbacks['onSaveSchema']>>(async () => ({
      success: true,
    }));
    const { editor, internals, toggle, errors } = await mount(
      { checkFormats: true },
      { onSaveSchema },
      contract,
    );
    // On, the example's address is refused; turned off, it is a note and the save goes through.
    expect(errors().map((e) => e.path)).toEqual(['$.email']);
    const input = toggle()!;
    input.checked = false;
    input.dispatchEvent(new Event('change'));
    await editor.updateComplete;
    expect(errors()).toEqual([]);
    await internals._saveAll();
    expect(onSaveSchema).toHaveBeenCalledTimes(1);
    expect(onSaveSchema.mock.calls[0][3]).toBe(false);
  });

  it('decides whether the format of a default is checked too', async () => {
    const withDefault = {
      $schema: DRAFT_2020,
      type: 'object',
      properties: { contact: { type: 'string', format: 'email', default: 'n/a' } },
    } as unknown as JsonSchema;
    const { editor, toggle } = await mount({ checkFormats: false }, {}, withDefault);
    expect(editor.textContent).not.toContain('must be a valid email address');

    const input = toggle()!;
    input.checked = true;
    input.dispatchEvent(new Event('change'));
    await editor.updateComplete;
    expect(editor.textContent).toContain('"Default value" must be a valid email address');
  });

  it('is locked on, and says why, when the contract includes a data type', async () => {
    const based = {
      $schema: DRAFT_2020,
      type: 'object',
      properties: { to: { $ref: 'epistola:dataType/address' } },
    } as unknown as JsonSchema;
    const { editor, toggle } = await mount({ checkFormats: false }, {}, based);
    expect(toggle()?.checked).toBe(true);
    expect(toggle()?.disabled).toBe(true);
    expect(editor.textContent).toContain(
      'always checked because the contract includes a data type',
    );
  });

  it('cannot be changed in a read-only editor', async () => {
    const { toggle } = await mount({ checkFormats: true }, {}, contract, true);
    expect(toggle()?.checked).toBe(true);
    expect(toggle()?.disabled).toBe(true);
  });

  it('is not offered where the host gives no setting, which checks formats', async () => {
    const { toggle, errors } = await mount({});
    expect(toggle()).toBeNull();
    expect(errors().map((e) => e.path)).toEqual(['$.email']);
  });
});

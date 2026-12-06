// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it, vi } from 'vitest';
import { SchemaEditorState } from './SchemaEditorState.js';
import type { JsonSchema, SaveCallbacks } from './types.js';

const DRAFT_7 = 'http://json-schema.org/draft-07/schema#';
const DRAFT_2020 = 'https://json-schema.org/draft/2020-12/schema';

function email(dialect: string): JsonSchema {
  return {
    $schema: dialect,
    type: 'object',
    properties: { email: { type: 'string', format: 'email' } },
  } as JsonSchema;
}

function saving() {
  const onSaveSchema = vi.fn<NonNullable<SaveCallbacks['onSaveSchema']>>(async () => ({
    success: true,
  }));
  const checkCompatibility = vi.fn<NonNullable<SaveCallbacks['checkCompatibility']>>(async () => ({
    breakingChanges: [],
  }));
  return { onSaveSchema, checkCompatibility };
}

describe('SchemaEditorState checkFormats (contract ADR 0009 part 2)', () => {
  it('offers no setting where the host gives none, and checks formats there', async () => {
    const callbacks = saving();
    const state = new SchemaEditorState(email(DRAFT_2020), [], callbacks);
    expect(state.offersFormatChecks).toBe(false);
    expect(state.checkFormats).toBe(true);
    await state.saveSchema();
    expect(callbacks.onSaveSchema.mock.calls[0][3]).toBeUndefined();
  });

  it('without a stored setting, shows what the dialect does and keeps it on save', async () => {
    const callbacks = saving();
    const draft7 = new SchemaEditorState(email(DRAFT_7), [], callbacks, { checkFormats: null });
    expect(draft7.checkFormats).toBe(true);
    const draft2020 = new SchemaEditorState(email(DRAFT_2020), [], callbacks, {
      checkFormats: null,
    });
    expect(draft2020.offersFormatChecks).toBe(true);
    expect(draft2020.checkFormats).toBe(false);
    expect(draft2020.isSchemaDirty).toBe(false);
    await draft2020.saveSchema();
    expect(callbacks.onSaveSchema.mock.calls[0][3]).toBeUndefined();
  });

  it('a new contract checks formats, and its first save says so', async () => {
    const callbacks = saving();
    const state = new SchemaEditorState(null, [], callbacks, { checkFormats: null });
    expect(state.checkFormats).toBe(true);
    expect(state.isSchemaDirty).toBe(false);
    state.setDraftSchema(email(DRAFT_2020));
    expect(state.checkFormats).toBe(true);
    await state.saveSchema();
    expect(callbacks.onSaveSchema.mock.calls[0][3]).toBe(true);
  });

  it('a changed setting makes the schema unsaved, is sent, and is discarded with the draft', async () => {
    const callbacks = saving();
    const state = new SchemaEditorState(email(DRAFT_7), [], callbacks, { checkFormats: true });
    state.setCheckFormats(false);
    expect(state.checkFormats).toBe(false);
    expect(state.isSchemaDirty).toBe(true);
    await state.checkBreakingChanges();
    expect(callbacks.checkCompatibility).toHaveBeenLastCalledWith(email(DRAFT_7), {
      checkFormats: false,
    });
    state.discardDraft();
    expect(state.checkFormats).toBe(true);
    expect(state.isSchemaDirty).toBe(false);

    state.setCheckFormats(false);
    await state.saveSchema();
    expect(callbacks.onSaveSchema.mock.calls[0][3]).toBe(false);
    expect(state.isSchemaDirty).toBe(false);
  });

  it('a raw JSON schema counts as unsaved when only the setting changed', () => {
    const state = new SchemaEditorState(null, [], saving(), { checkFormats: false });
    state.setRawJsonSchema(email(DRAFT_2020), 'json-only', true);
    expect(state.isSchemaDirty).toBe(false);
    state.setCheckFormats(true);
    expect(state.isSchemaDirty).toBe(true);
  });

  it('a contract that includes a data type always checks its formats', () => {
    const based = {
      $schema: DRAFT_2020,
      $ref: 'epistola:dataType/address',
    } as unknown as JsonSchema;
    const state = new SchemaEditorState(based, [], saving(), { checkFormats: false });
    expect(state.formatChecksLocked).toBe(true);
    expect(state.checkFormats).toBe(true);
  });
});

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { JsonObject, JsonSchema } from './types.js';

afterEach(() => document.body.replaceChildren());

/** Shaped like the demo catalog's objection decision, which used to open read-only. */
const objectionDecision = {
  type: 'object',
  properties: {
    caseReference: {
      type: 'string',
      title: 'Case reference',
      description: 'The reference the applicant quotes',
      maxLength: 40,
      examples: ['Z-2026-001'],
    },
    applicant: {
      type: 'object',
      title: 'Applicant',
      properties: {
        name: { type: 'string', title: 'Full name', maxLength: 120 },
      },
      required: ['name'],
    },
    decision: {
      type: 'string',
      title: 'Decision',
      enum: ['upheld', 'partly upheld', 'rejected'],
    },
    grounds: {
      type: 'array',
      title: 'Grounds considered',
      items: { type: 'string', title: 'ground', maxLength: 200 },
    },
  },
  required: ['caseReference', 'decision'],
} as unknown as JsonSchema;

async function mount(schema: JsonSchema, data: JsonObject = {}) {
  const editor = new EpistolaSchemaEditor();
  editor.init(schema, [{ id: 'example-1', name: 'Example 1', data }], {});
  document.body.append(editor);
  await editor.updateComplete;
  return editor;
}

describe('keywords the visual editor keeps without editing them', () => {
  it('opens a contract with title, maxLength and enum in the visual editor', async () => {
    const editor = await mount(objectionDecision);

    expect(editor.contractState?.schemaEditMode).toBe('visual');
    expect(editor.textContent).not.toContain('Visual editor is disabled');
  });

  it('keeps every such keyword when another part of the field is edited', async () => {
    const editor = await mount(objectionDecision);

    // The first field is selected on open.
    const description = editor.querySelector<HTMLTextAreaElement>('.dc-detail-textarea')!;
    description.value = 'The reference on every letter';
    description.dispatchEvent(new Event('change'));
    await editor.updateComplete;

    const expected = structuredClone(objectionDecision) as unknown as {
      properties: { caseReference: { description: string } };
    };
    expected.properties.caseReference.description = 'The reference on every letter';
    expect(editor.contractState?.schema).toEqual(expected);
  });

  it('removes the description when it is emptied', async () => {
    const editor = await mount(objectionDecision);

    const description = editor.querySelector<HTMLTextAreaElement>('.dc-detail-textarea')!;
    description.value = '';
    description.dispatchEvent(new Event('change'));
    await editor.updateComplete;

    expect(editor.contractState?.schema?.properties?.caseReference).not.toHaveProperty(
      'description',
    );
    expect(editor.querySelector<HTMLTextAreaElement>('.dc-detail-textarea')!.value).toBe('');
  });

  it('lists the kept keywords of the selected field, and not the ones the panel edits', async () => {
    const editor = await mount(objectionDecision);

    const kept = editor.querySelector<HTMLElement>('[data-testid="dc-kept-keywords"]');
    expect(kept?.textContent).toContain('examples');
    expect(kept?.textContent).toContain('"Z-2026-001"');
    expect(kept?.textContent).not.toContain('title');
    expect(kept?.textContent).not.toContain('maxLength');
  });

  it('says that a type change removes the kept keywords that depend on the type', async () => {
    const editor = await mount(objectionDecision);

    expect(editor.querySelector('[data-testid="dc-kept-keywords"]')?.textContent).toContain(
      'Changing the type removes',
    );
  });

  it('opens a stored schema with references in the visual editor without rewriting it', async () => {
    const stored = {
      type: 'object',
      $defs: {
        address: {
          type: 'object',
          properties: { street: { type: 'string' } },
          required: ['street'],
        },
      },
      properties: { home: { $ref: '#/$defs/address' } },
    } as unknown as JsonSchema;
    const editor = await mount(stored, { home: { street: 'Main street 1' } });

    expect(editor.contractState?.schemaEditMode).toBe('visual');
    expect(editor.contractState?.schema).toEqual(stored);
    expect(editor.contractState?.isSchemaDirty).toBe(false);
    expect(editor.textContent).toContain('A saved change stores them inlined');
  });

  it('stores a stored schema inlined once it is edited', async () => {
    const stored = {
      type: 'object',
      $defs: { street: { type: 'string', maxLength: 80 } },
      properties: { street: { $ref: '#/$defs/street' } },
    } as unknown as JsonSchema;
    const editor = await mount(stored);

    const description = editor.querySelector<HTMLTextAreaElement>('.dc-detail-textarea')!;
    description.value = 'Street and number';
    description.dispatchEvent(new Event('change'));
    await editor.updateComplete;

    expect(editor.contractState?.schema).toEqual({
      type: 'object',
      properties: {
        street: { type: 'string', description: 'Street and number', maxLength: 80 },
      },
    });
  });

  it('keeps a stored schema with several branches read-only, with editable examples', async () => {
    const stored = {
      type: 'object',
      properties: {
        subject: { oneOf: [{ type: 'string' }, { type: 'integer' }] },
        note: { type: 'string' },
      },
    } as unknown as JsonSchema;
    const editor = await mount(stored, { note: 'Hello' });

    expect(editor.contractState?.schemaEditMode).toBe('json-only');
    expect(editor.contractState?.rawJsonSchema).toEqual(stored);
    expect(editor.textContent).toContain('Visual editor is disabled');
  });
});

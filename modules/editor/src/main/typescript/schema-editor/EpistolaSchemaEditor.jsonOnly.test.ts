// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it, vi } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { JsonSchema } from './types.js';

afterEach(() => document.body.replaceChildren());

describe('a contract shown read-only', () => {
  it('saves its examples, whatever its schema would mean as fields', async () => {
    // A default the field tree would judge as text, which is why the schema is read-only.
    const schema = {
      type: 'object',
      properties: {
        id: { type: ['string', 'integer'], default: 5 },
        name: { type: 'string' },
      },
    } as unknown as JsonSchema;
    const onSaveDataExamples = vi.fn().mockResolvedValue({ success: true });
    const saveControls = document.createElement('div');
    const editor = new EpistolaSchemaEditor();
    editor.init(schema, [{ id: 'example-1', name: 'Example 1', data: {} }], {
      onSaveDataExamples,
    });
    document.body.append(editor, saveControls);
    editor.setSaveControlsContainer(saveControls);
    await editor.updateComplete;
    expect(editor.contractState?.schemaEditMode).toBe('json-only');

    const name = editor.querySelector<HTMLInputElement>('#dc-field-name')!;
    name.value = 'Ada';
    name.dispatchEvent(new Event('change'));
    await editor.updateComplete;

    expect(editor.textContent).not.toContain('validation issue');
    const save = saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!;
    expect(save.disabled).toBe(false);
    save.click();
    await vi.waitFor(() => expect(onSaveDataExamples).toHaveBeenCalledOnce());
  });
});

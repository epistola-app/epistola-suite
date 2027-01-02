// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it, vi } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { JsonSchema } from './types.js';

afterEach(() => document.body.replaceChildren());

describe('saving an imported contract whose fields are not all named', () => {
  it('does not offer to delete example values that it accepts', async () => {
    const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
    const saveControls = document.createElement('div');
    const editor = new EpistolaSchemaEditor();
    editor.init(
      { type: 'object', properties: { id: { type: 'string' } } } as JsonSchema,
      [{ id: 'example-1', name: 'Example 1', data: { id: 'a', nl: 'Beste', en: 'Dear' } }],
      { onSaveSchema },
    );
    document.body.append(editor, saveControls);
    editor.setSaveControlsContainer(saveControls);
    await editor.updateComplete;

    editor.querySelector<HTMLButtonElement>('button[title="Import a JSON Schema"]')!.click();
    await editor.updateComplete;
    editor.querySelector<HTMLTextAreaElement>('#dc-import-textarea')!.value = JSON.stringify({
      type: 'object',
      properties: { id: { type: 'string' } },
      additionalProperties: { type: 'string' },
    });
    editor.querySelector<HTMLButtonElement>('.dc-import-dialog .ep-btn-primary')!.click();
    await editor.updateComplete;
    saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!.click();
    await new Promise((resolve) => setTimeout(resolve, 20));
    await editor.updateComplete;

    expect(editor.querySelector('.dc-migration-dialog')?.textContent ?? '').toBe('');
    expect(onSaveSchema).toHaveBeenCalledOnce();
  });
});

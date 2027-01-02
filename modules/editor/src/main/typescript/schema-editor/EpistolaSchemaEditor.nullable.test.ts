// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it, vi } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { JsonSchema } from './types.js';

afterEach(() => document.body.replaceChildren());

const schema = {
  type: 'object',
  properties: { unrelated: { type: 'string' }, note: { type: ['string', 'null'] } },
  required: ['note'],
} as unknown as JsonSchema;

describe('saving a contract with a required field that may be null', () => {
  it.each([[null], ['a text']])('saves with %s in an example', async (note) => {
    const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
    const saveControls = document.createElement('div');
    const editor = new EpistolaSchemaEditor();
    editor.init(schema, [{ id: 'example-1', name: 'Example 1', data: { note } }], { onSaveSchema });
    document.body.append(editor, saveControls);
    editor.setSaveControlsContainer(saveControls);
    await editor.updateComplete;

    const description = editor.querySelector<HTMLTextAreaElement>('.dc-detail-textarea')!;
    description.value = 'Changed';
    description.dispatchEvent(new Event('change'));
    await editor.updateComplete;

    const save = saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!;
    expect(save.disabled).toBe(false);
    save.click();
    await new Promise((resolve) => setTimeout(resolve, 0));
    await editor.updateComplete;
    expect(editor.querySelector('dialog.dc-dialog')).toBeNull();
    expect(onSaveSchema).toHaveBeenCalledOnce();
  });
});

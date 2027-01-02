// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it, vi } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { SchemaRules } from './SchemaEditorState.js';
import type { JsonSchema } from './types.js';

afterEach(() => document.body.replaceChildren());

const schema: JsonSchema = { type: 'object', properties: { street: { type: 'string' } } };

/** An editor without examples, whose one field was given a description. */
async function mountChanged(rules: SchemaRules) {
  const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
  const saveControls = document.createElement('div');
  const editor = new EpistolaSchemaEditor();
  editor.init(schema, [], { onSaveSchema }, false, rules);
  document.body.append(editor, saveControls);
  editor.setSaveControlsContainer(saveControls);
  await editor.updateComplete;

  const description = editor.querySelector<HTMLTextAreaElement>('.dc-detail-textarea')!;
  description.value = 'Without the number';
  description.dispatchEvent(new Event('change'));
  await editor.updateComplete;
  const saveButton = saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!;
  return { editor, saveButton, onSaveSchema };
}

function pressSave() {
  window.dispatchEvent(new KeyboardEvent('keydown', { key: 's', ctrlKey: true }));
}

describe('saving without an example', () => {
  it('saves a schema whose rules require none, from the button', async () => {
    const { editor, saveButton, onSaveSchema } = await mountChanged({ examplesRequired: false });

    expect(editor.textContent).not.toContain('Add at least one test data example');
    expect(saveButton.disabled).toBe(false);
    saveButton.click();
    await vi.waitFor(() => expect(onSaveSchema).toHaveBeenCalledOnce());
    expect(editor.contractState?.isDirty).toBe(false);
  });

  it('saves a schema whose rules require none, from the keyboard', async () => {
    const { onSaveSchema } = await mountChanged({ examplesRequired: false });

    pressSave();
    await vi.waitFor(() => expect(onSaveSchema).toHaveBeenCalledOnce());
  });

  it('keeps a data contract without one from being saved, and says why', async () => {
    const { editor, saveButton, onSaveSchema } = await mountChanged({});

    expect(editor.textContent).toContain('Add at least one test data example');
    expect(saveButton.disabled).toBe(true);
    pressSave();
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(onSaveSchema).not.toHaveBeenCalled();
  });
});

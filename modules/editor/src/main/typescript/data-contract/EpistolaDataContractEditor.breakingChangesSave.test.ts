// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  BREAKING_CHANGES_CHECK_DELAY_MS,
  EpistolaDataContractEditor,
} from './EpistolaDataContractEditor.js';
import type { JsonSchema, SaveCallbacks } from './types.js';

const schema: JsonSchema = {
  type: 'object',
  properties: {
    customer: { type: 'object', properties: {} },
    note: { type: 'string' },
  },
};

async function mountEditor(callbacks: SaveCallbacks): Promise<{
  editor: EpistolaDataContractEditor;
  saveControls: HTMLElement;
}> {
  const editor = new EpistolaDataContractEditor();
  editor.init(schema, [{ id: 'example-1', name: 'Example 1', data: { customer: {} } }], callbacks);
  document.body.append(editor);

  const saveControls = document.createElement('div');
  document.body.append(saveControls);
  editor.setSaveControlsContainer(saveControls);

  await editor.updateComplete;
  return { editor, saveControls };
}

async function settle(editor: EpistolaDataContractEditor, ms = 0): Promise<void> {
  await editor.updateComplete;
  // Saving is async; run the timers due and flush the microtask queue.
  await vi.advanceTimersByTimeAsync(ms);
  await editor.updateComplete;
}

beforeEach(() => vi.useFakeTimers());

afterEach(() => {
  vi.useRealTimers();
  document.body.replaceChildren();
});

describe('breaking changes after a confirmed save', () => {
  it('does not ask again on the next save once the breaking change is committed', async () => {
    const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
    const onSaveDataExamples = vi.fn().mockResolvedValue({ success: true });
    // The host answers that removing a field breaks the contract.
    const checkCompatibility = vi.fn().mockResolvedValue({
      breakingChanges: [{ type: 'FIELD_REMOVED', path: 'note', description: '"note" removed' }],
    });
    const { editor, saveControls } = await mountEditor({
      onSaveSchema,
      onSaveDataExamples,
      checkCompatibility,
    });

    editor.querySelector<HTMLElement>('[data-field-id="field:note"]')!.click();
    await editor.updateComplete;
    editor.querySelector<HTMLButtonElement>('.dc-detail-delete-btn')!.click();
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS);
    expect(editor.querySelector('.dc-breaking-changes-banner')).not.toBeNull();

    saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!.click();
    await settle(editor);
    expect(editor.querySelector('dialog.dc-dialog')?.textContent).toContain('Breaking Changes');

    editor.querySelector<HTMLButtonElement>('.dc-dialog-actions .ep-btn-primary')!.click();
    await settle(editor);
    expect(onSaveSchema).toHaveBeenCalledOnce();
    expect(editor.querySelector('.dc-breaking-changes-banner')).toBeNull();

    // An examples-only save right after must go straight through.
    editor.querySelector<HTMLButtonElement>('.dc-example-chip-add')!.click();
    await editor.updateComplete;
    saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!.click();
    await settle(editor);

    expect(editor.querySelector('dialog.dc-dialog')).toBeNull();
    expect(onSaveDataExamples).toHaveBeenCalledOnce();
    // Once on the pause after the edit, once on the first save; the examples-only save asks nothing.
    expect(checkCompatibility).toHaveBeenCalledTimes(2);
  });
});

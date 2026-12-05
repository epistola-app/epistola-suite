// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

/**
 * The breaking-change warning shows what the host's check answers: the editor asks, once schema
 * edits pause, what saving would break, and keeps no rules of its own. How the check decides is
 * the host's business (the suite's is tested with SchemaCompatibilityChecker).
 */

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  BREAKING_CHANGES_CHECK_DELAY_MS,
  EpistolaDataContractEditor,
} from './EpistolaDataContractEditor.js';
import type { BreakingChange, CompatibilityResult, JsonSchema, SaveCallbacks } from './types.js';

const schema: JsonSchema = {
  type: 'object',
  properties: {
    customer: { type: 'object', properties: {} },
    note: { type: 'string' },
  },
};

const removed: BreakingChange = {
  type: 'FIELD_REMOVED',
  path: 'note',
  description: '"note" removed',
};

const breaking = (...breakingChanges: BreakingChange[]): CompatibilityResult => ({
  breakingChanges,
});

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
  await vi.advanceTimersByTimeAsync(ms);
  await editor.updateComplete;
}

async function selectField(editor: EpistolaDataContractEditor, name: string): Promise<void> {
  editor.querySelector<HTMLElement>(`[data-field-id="field:${name}"]`)!.click();
  await editor.updateComplete;
}

async function deleteSelectedField(editor: EpistolaDataContractEditor): Promise<void> {
  editor.querySelector<HTMLButtonElement>('.dc-detail-delete-btn')!.click();
  await editor.updateComplete;
}

function banner(editor: EpistolaDataContractEditor): string | undefined {
  return editor.querySelector('.dc-breaking-changes-banner')?.textContent?.replace(/\s+/g, ' ');
}

function deferred<T>(): { promise: Promise<T>; resolve: (value: T) => void } {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((r) => (resolve = r));
  return { promise, resolve };
}

beforeEach(() => vi.useFakeTimers());

afterEach(() => {
  vi.useRealTimers();
  document.body.replaceChildren();
});

describe('the breaking-change banner', () => {
  it('asks once edits pause, with the stored schema and the one a save would store', async () => {
    const checkCompatibility = vi.fn().mockResolvedValue(breaking(removed));
    const { editor } = await mountEditor({ checkCompatibility });

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS - 1);
    expect(checkCompatibility).not.toHaveBeenCalled();

    await settle(editor, 1);
    expect(checkCompatibility).toHaveBeenCalledOnce();
    const [previous, next] = checkCompatibility.mock.calls[0];
    expect(previous).toEqual(schema);
    expect(next).toEqual(editor.contractState!.schemaToSave);
    expect(Object.keys(next.properties)).toEqual(['customer']);
    expect(banner(editor)).toContain('1 breaking change');
    expect(banner(editor)).toContain('"note" removed');
    expect(editor.querySelector('.dc-breaking-change-chip-field_removed')).not.toBeNull();
    expect(banner(editor)).not.toContain('counted to be safe');
  });

  it('marks a change the check is not certain of', async () => {
    const checkCompatibility = vi.fn().mockResolvedValue(
      breaking({
        type: 'CONSTRAINT_NARROWED',
        path: 'note',
        description: '"note" must now match ^[A-Z]+$',
        certain: false,
      }),
    );
    const { editor } = await mountEditor({ checkCompatibility });

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS);

    expect(banner(editor)).toContain('"note" must now match ^[A-Z]+$ (counted to be safe)');
  });

  it('keeps the answer for the latest schema when an earlier answer arrives late', async () => {
    const first = deferred<CompatibilityResult>();
    const checkCompatibility = vi
      .fn()
      .mockReturnValueOnce(first.promise)
      .mockResolvedValueOnce(breaking());
    const { editor } = await mountEditor({ checkCompatibility });

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS);
    editor
      .querySelector<HTMLButtonElement>('button[aria-label="Add field to data contract"]')!
      .click();
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS);
    first.resolve(breaking(removed));
    await settle(editor);

    expect(checkCompatibility).toHaveBeenCalledTimes(2);
    expect(banner(editor)).toBeUndefined();
  });

  it('asks nothing while the schema is as stored', async () => {
    const checkCompatibility = vi.fn().mockResolvedValue(breaking(removed));
    const { editor } = await mountEditor({ checkCompatibility });

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    editor.querySelector<HTMLButtonElement>('button[aria-label="Undo"]')!.click();
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS);

    expect(checkCompatibility).not.toHaveBeenCalled();
    expect(banner(editor)).toBeUndefined();
  });
});

describe('saving with breaking changes', () => {
  it('asks again on save, so a save right after an edit is still confirmed', async () => {
    const checkCompatibility = vi.fn().mockResolvedValue(breaking(removed));
    const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
    const { editor, saveControls } = await mountEditor({ checkCompatibility, onSaveSchema });

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!.click();
    await settle(editor);

    const dialog = editor.querySelector('dialog.dc-dialog');
    expect(dialog?.textContent).toContain('"note" removed');
    expect(dialog?.querySelector('.dc-breaking-change-badge')?.textContent?.trim()).toBe(
      'field removed',
    );
    expect(onSaveSchema).not.toHaveBeenCalled();
  });

  it('measures the next change against the schema the last save stored', async () => {
    const checkCompatibility = vi.fn().mockResolvedValue(breaking(removed));
    const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
    const { editor, saveControls } = await mountEditor({ checkCompatibility, onSaveSchema });

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!.click();
    await settle(editor);
    editor.querySelector<HTMLButtonElement>('.dc-dialog-actions .ep-btn-primary')!.click();
    await settle(editor);
    expect(onSaveSchema).toHaveBeenCalledOnce();

    await selectField(editor, 'customer');
    await deleteSelectedField(editor);
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS);

    const [previous, next] = checkCompatibility.mock.calls.at(-1)!;
    expect(previous).toEqual(onSaveSchema.mock.calls[0][0]);
    expect(Object.keys(previous.properties)).toEqual(['customer']);
    // No fields left is no schema at all.
    expect(next).toBeNull();
  });

  it('saves without asking when the check fails', async () => {
    const checkCompatibility = vi.fn().mockRejectedValue(new Error('offline'));
    const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
    const { editor, saveControls } = await mountEditor({ checkCompatibility, onSaveSchema });

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS);
    expect(banner(editor)).toBeUndefined();

    saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!.click();
    await settle(editor);

    expect(editor.querySelector('dialog.dc-dialog')).toBeNull();
    expect(onSaveSchema).toHaveBeenCalledOnce();
  });
});

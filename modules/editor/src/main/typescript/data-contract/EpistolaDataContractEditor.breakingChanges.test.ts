// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

/**
 * The breaking-change warning shows what the host's check answers: the editor asks, as it opens and
 * once schema edits pause, what the schema a save would store breaks. It keeps no rules and no
 * baseline of its own (the suite measures against the last release, tested with
 * CheckDataContractChange), and asks to confirm a save only for what the save adds.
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
  it('shows what the stored schema already breaks as the editor opens, and against what', async () => {
    const checkCompatibility = vi
      .fn()
      .mockResolvedValue({
        ...breaking({ ...removed, alreadySaved: true }),
        baseline: 'release 1.0.0',
      });
    const { editor } = await mountEditor({ checkCompatibility });
    await settle(editor);

    expect(checkCompatibility).toHaveBeenCalledOnce();
    expect(checkCompatibility).toHaveBeenCalledWith(schema);
    expect(banner(editor)).toContain('1 breaking change compared with release 1.0.0');
    expect(banner(editor)).toContain('"note" removed');
  });

  it('asks again once edits pause, with the schema a save would store', async () => {
    const checkCompatibility = vi
      .fn()
      .mockResolvedValueOnce(breaking())
      .mockResolvedValue(breaking(removed));
    const { editor } = await mountEditor({ checkCompatibility });
    await settle(editor);
    expect(banner(editor)).toBeUndefined();

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS - 1);
    expect(checkCompatibility).toHaveBeenCalledOnce();

    await settle(editor, 1);
    expect(checkCompatibility).toHaveBeenCalledTimes(2);
    const [next] = checkCompatibility.mock.calls[1];
    expect(next).toEqual(editor.contractState!.schemaToSave);
    expect(Object.keys(next.properties)).toEqual(['customer']);
    expect(banner(editor)).toContain('1 breaking change');
    expect(banner(editor)).not.toContain('compared with');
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
    await settle(editor);

    expect(banner(editor)).toContain('"note" must now match ^[A-Z]+$ (counted to be safe)');
  });

  it('keeps the answer for the latest schema when an earlier answer arrives late', async () => {
    const first = deferred<CompatibilityResult>();
    const checkCompatibility = vi
      .fn()
      .mockResolvedValueOnce(breaking())
      .mockReturnValueOnce(first.promise)
      .mockResolvedValueOnce(breaking());
    const { editor } = await mountEditor({ checkCompatibility });
    await settle(editor);

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS);
    editor
      .querySelector<HTMLButtonElement>('button[aria-label="Add field to data contract"]')!
      .click();
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS);
    first.resolve(breaking(removed));
    await settle(editor);

    expect(checkCompatibility).toHaveBeenCalledTimes(3);
    expect(banner(editor)).toBeUndefined();
  });

  it('shows nothing when the host offers no check', async () => {
    const { editor } = await mountEditor({});

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    await settle(editor, BREAKING_CHANGES_CHECK_DELAY_MS);

    expect(banner(editor)).toBeUndefined();
  });
});

describe('saving with breaking changes', () => {
  it('asks again on save, so a save right after an edit is still confirmed', async () => {
    const checkCompatibility = vi
      .fn()
      .mockResolvedValueOnce(breaking())
      .mockResolvedValue({ ...breaking(removed), baseline: 'release 1.0.0' });
    const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
    const { editor, saveControls } = await mountEditor({ checkCompatibility, onSaveSchema });
    await settle(editor);

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!.click();
    await settle(editor);

    const dialog = editor.querySelector('dialog.dc-dialog');
    expect(dialog?.textContent).toContain('"note" removed');
    expect(dialog?.textContent?.replace(/\s+/g, ' ')).toContain(
      'reject data release 1.0.0 accepts',
    );
    expect(dialog?.querySelector('.dc-breaking-change-badge')?.textContent?.trim()).toBe(
      'field removed',
    );
    expect(onSaveSchema).not.toHaveBeenCalled();
  });

  it('saves without asking when the stored schema already makes every change', async () => {
    const checkCompatibility = vi
      .fn()
      .mockResolvedValue(breaking({ ...removed, alreadySaved: true }));
    const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
    const { editor, saveControls } = await mountEditor({ checkCompatibility, onSaveSchema });
    await settle(editor);

    await selectField(editor, 'customer');
    await deleteSelectedField(editor);
    saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!.click();
    await settle(editor);

    expect(editor.querySelector('dialog.dc-dialog')).toBeNull();
    expect(onSaveSchema).toHaveBeenCalledOnce();
    expect(banner(editor)).toContain('"note" removed');
  });

  it('lists only what the save adds', async () => {
    const narrowed: BreakingChange = {
      type: 'CONSTRAINT_NARROWED',
      path: 'customer',
      description: '"customer" must now hold at least 1 property',
    };
    const checkCompatibility = vi
      .fn()
      .mockResolvedValue(breaking({ ...removed, alreadySaved: true }, narrowed));
    const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
    const { editor, saveControls } = await mountEditor({ checkCompatibility, onSaveSchema });
    await settle(editor);

    await selectField(editor, 'customer');
    await deleteSelectedField(editor);
    saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!.click();
    await settle(editor);

    const listed = editor.querySelectorAll('dialog.dc-dialog .dc-breaking-change');
    expect([...listed].map((item) => item.textContent?.replace(/\s+/g, ' ').trim())).toEqual([
      'constraint narrowed "customer" must now hold at least 1 property',
    ]);
    expect(banner(editor)).toContain('2 breaking changes');
  });

  it('asks again after a save, with the schema it stored', async () => {
    const checkCompatibility = vi
      .fn()
      .mockResolvedValueOnce(breaking())
      .mockResolvedValue(breaking(removed));
    const onSaveSchema = vi.fn().mockResolvedValue({ success: true });
    const { editor, saveControls } = await mountEditor({ checkCompatibility, onSaveSchema });
    await settle(editor);

    await selectField(editor, 'note');
    await deleteSelectedField(editor);
    saveControls.querySelector<HTMLButtonElement>('.dc-save-btn')!.click();
    await settle(editor);
    editor.querySelector<HTMLButtonElement>('.dc-dialog-actions .ep-btn-primary')!.click();
    await settle(editor);
    expect(onSaveSchema).toHaveBeenCalledOnce();
    const calls = checkCompatibility.mock.calls.length;

    await settle(editor);
    expect(checkCompatibility.mock.calls.length).toBeGreaterThanOrEqual(calls);
    expect(checkCompatibility.mock.calls.at(-1)![0]).toEqual(onSaveSchema.mock.calls[0][0]);
    expect(banner(editor)).toContain('"note" removed');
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

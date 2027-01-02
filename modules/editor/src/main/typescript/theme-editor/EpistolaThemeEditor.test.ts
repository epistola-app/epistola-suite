// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import './EpistolaThemeEditor.js';
import type { EpistolaThemeEditor, SaveTheme } from './EpistolaThemeEditor.js';

const AUTOSAVE = 2000;

/** An editor whose saves are answered by the test, one by one. */
function editorWithSaves() {
  const sent: object[] = [];
  const answers: { resolve: () => void; reject: (error: Error) => void }[] = [];
  const save: SaveTheme = (payload) => {
    sent.push(structuredClone(payload));
    return new Promise((resolve, reject) =>
      answers.push({ resolve: () => resolve(undefined), reject }),
    );
  };
  const editor = document.createElement('epistola-theme-editor') as EpistolaThemeEditor;
  editor.init({ id: 'house', name: 'House', documentStyles: {}, blockStylePresets: {} }, save);
  document.body.append(editor);
  return { editor, state: editor.themeState!, sent, answers };
}

describe('EpistolaThemeEditor saving', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });
  afterEach(() => {
    document.body.replaceChildren();
    vi.useRealTimers();
  });

  it('saves a change made while a save is running after it', async () => {
    const { state, sent, answers } = editorWithSaves();
    state.updateName('House style');
    await vi.advanceTimersByTimeAsync(AUTOSAVE);
    state.addBase({ key: 'corporate' });
    answers[0]!.resolve();
    await vi.advanceTimersByTimeAsync(0);
    expect(state.isDirty).toBe(true);

    await vi.advanceTimersByTimeAsync(AUTOSAVE);
    expect(sent).toEqual([{ name: 'House style' }, { inheritsFrom: [{ key: 'corporate' }] }]);
    answers[1]!.resolve();
    await vi.advanceTimersByTimeAsync(AUTOSAVE);
    expect(state.isDirty).toBe(false);
    expect(sent).toHaveLength(2);
  });

  it('waits for a slow save before it sends the next, which holds only what is new', async () => {
    const { state, sent, answers } = editorWithSaves();
    state.updateName('House style');
    await vi.advanceTimersByTimeAsync(AUTOSAVE);
    state.updateDescription('For letters');
    await vi.advanceTimersByTimeAsync(2 * AUTOSAVE);
    expect(sent).toEqual([{ name: 'House style' }]);

    answers[0]!.resolve();
    await vi.advanceTimersByTimeAsync(AUTOSAVE);
    expect(sent).toEqual([{ name: 'House style' }, { description: 'For letters' }]);
  });

  it('keeps a change that could not be saved', async () => {
    const { editor, state, sent, answers } = editorWithSaves();
    state.updateName('House style');
    await vi.advanceTimersByTimeAsync(AUTOSAVE);
    answers[0]!.reject(new Error('No connection'));
    await vi.advanceTimersByTimeAsync(0);
    expect(state.isDirty).toBe(true);
    expect(editor.textContent).toContain('No connection');
    state.updateDescription('For letters');
    await vi.advanceTimersByTimeAsync(AUTOSAVE);
    expect(sent[1]).toEqual({ name: 'House style', description: 'For letters' });
  });

  it('sends the same change again when the host repeats a save, whatever changed since', async () => {
    const payloads: { documentStyles: object }[] = [];
    const editor = document.createElement('epistola-theme-editor') as EpistolaThemeEditor;
    editor.init(
      { id: 'house', name: 'House', documentStyles: { color: 'black' }, blockStylePresets: {} },
      (payload) => {
        payloads.push(payload as { documentStyles: object });
        return new Promise(() => {});
      },
    );
    document.body.append(editor);
    editor.themeState!.updateDocumentStyle('color', 'red');
    await vi.advanceTimersByTimeAsync(AUTOSAVE);
    editor.themeState!.updateDocumentStyle('color', 'blue');

    expect(payloads[0]!.documentStyles).toEqual({ color: 'red' });
  });

  it('saves a change made while a slow save is running, also when that save fails', async () => {
    const { state, sent, answers } = editorWithSaves();
    state.updateName('House style');
    await vi.advanceTimersByTimeAsync(AUTOSAVE);
    state.updateDescription('For letters');
    // The save takes longer than the pause after which the change would be saved.
    await vi.advanceTimersByTimeAsync(2 * AUTOSAVE);
    answers[0]!.reject(new Error('Timed out'));
    await vi.advanceTimersByTimeAsync(2 * AUTOSAVE);

    expect(sent).toEqual([
      { name: 'House style' },
      { name: 'House style', description: 'For letters' },
    ]);
  });
});

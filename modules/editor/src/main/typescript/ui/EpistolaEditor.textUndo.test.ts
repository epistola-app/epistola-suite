// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { describe, expect, it } from 'vitest';
import { EpistolaEditor } from './EpistolaEditor.js';
import { createTestDocumentWithChildren, testRegistry } from '../engine/test-helpers.js';

describe('EpistolaEditor undo while typing in a text block (#1508)', () => {
  type EditorHandle = {
    _handleKeydown: (event: KeyboardEvent) => void;
    _engine: { undo: () => boolean; redo: () => boolean };
  };

  function editorWithSpies(): { editor: EditorHandle; calls: string[] } {
    const { doc } = createTestDocumentWithChildren();
    const editor = new EpistolaEditor();
    editor.initEngine(doc, testRegistry());
    const handle = editor as unknown as EditorHandle;
    const calls: string[] = [];
    handle._engine.undo = () => {
      calls.push('undo');
      return true;
    };
    handle._engine.redo = () => {
      calls.push('redo');
      return true;
    };
    return { editor: handle, calls };
  }

  /** A paragraph inside a canvas text block's ProseMirror surface. */
  function textBlockTarget(): HTMLElement {
    const host = document.createElement('epistola-text-editor');
    const surface = document.createElement('div');
    surface.className = 'ProseMirror';
    surface.setAttribute('contenteditable', 'true');
    const paragraph = document.createElement('p');
    surface.appendChild(paragraph);
    host.appendChild(surface);
    document.body.appendChild(host);
    return paragraph;
  }

  function keyEvent(
    target: EventTarget,
    key: string,
    modifiers: Partial<Pick<KeyboardEvent, 'ctrlKey' | 'metaKey' | 'shiftKey'>>,
  ): { event: KeyboardEvent; wasPrevented: () => boolean } {
    let prevented = false;
    const event = {
      key,
      code: `Key${key.toUpperCase()}`,
      ctrlKey: false,
      metaKey: false,
      altKey: false,
      shiftKey: false,
      repeat: false,
      target,
      preventDefault: () => {
        prevented = true;
      },
      stopPropagation: () => {},
      ...modifiers,
    } as unknown as KeyboardEvent;
    return { event, wasPrevented: () => prevented };
  }

  it('Ctrl+Z inside a text block undoes through the engine', () => {
    const { editor, calls } = editorWithSpies();
    const { event, wasPrevented } = keyEvent(textBlockTarget(), 'z', { ctrlKey: true });

    editor._handleKeydown(event);

    expect(calls).toEqual(['undo']);
    expect(wasPrevented()).toBe(true);
  });

  it('Ctrl+Shift+Z and Ctrl+Y inside a text block redo through the engine', () => {
    const { editor, calls } = editorWithSpies();

    editor._handleKeydown(
      keyEvent(textBlockTarget(), 'z', { ctrlKey: true, shiftKey: true }).event,
    );
    editor._handleKeydown(keyEvent(textBlockTarget(), 'y', { ctrlKey: true }).event);

    expect(calls).toEqual(['redo', 'redo']);
  });

  it('Ctrl+Z in another field keeps that field its own undo', () => {
    const { editor, calls } = editorWithSpies();
    const input = document.createElement('input');
    document.body.appendChild(input);
    const { event, wasPrevented } = keyEvent(input, 'z', { ctrlKey: true });

    editor._handleKeydown(event);

    expect(calls).toEqual([]);
    expect(wasPrevented()).toBe(false);
  });
});

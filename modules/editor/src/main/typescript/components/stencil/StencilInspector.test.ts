// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it, vi } from 'vitest';
import type { NodeId } from '../../types/index.js';
import './StencilInspector.js';
import type { StencilInspector } from './StencilInspector.js';
import { startEditing } from './stencil-actions.js';
import {
  buildDocument,
  createMockCallbacks,
  setupEngine,
  storedInstance,
  text,
  workingCopy,
} from './stencil-test-helpers.js';

afterEach(() => {
  document.body.innerHTML = '';
});

describe('the inspector of a stencil edited in another place of the template (#1638)', () => {
  it('says so instead of offering to edit it here', async () => {
    const callbacks = createMockCallbacks([workingCopy('signature', [text('st')])]);
    const { engine, editing } = setupEngine(
      callbacks,
      buildDocument([storedInstance('A', 'signature'), storedInstance('B', 'signature')]),
    );
    const inspector = document.createElement('stencil-inspector') as StencilInspector;
    Object.assign(inspector, {
      engine,
      callbacks,
      editing,
      node: engine.doc.nodes['B' as NodeId],
    });
    document.body.appendChild(inspector);
    await new Promise((resolve) => setTimeout(resolve, 0));
    await inspector.updateComplete;
    const control = (id: string) => inspector.querySelector(`[data-testid="${id}"]`);
    expect(control('stencil-start-editing')).not.toBeNull();

    await startEditing({ engine, callbacks, editing, stencilNodeId: 'A' as NodeId });
    await inspector.updateComplete;

    expect(control('stencil-start-editing')).toBeNull();
    expect(control('stencil-edited-elsewhere')?.textContent).toContain('another place');
  });
});

describe('the inspector after saving a stencil', () => {
  it('says why another place in the template does not show it yet', async () => {
    const page = workingCopy('page', [text('pt'), storedInstance('sig', 'signature')]);
    const callbacks = createMockCallbacks([page, workingCopy('signature', [text('st')])]);
    const { engine, editing } = setupEngine(
      callbacks,
      buildDocument([storedInstance('A', 'page'), storedInstance('B', 'page')]),
    );
    await startEditing({ engine, callbacks, editing, stencilNodeId: 'A' as NodeId });
    const load = callbacks.getStencil;
    callbacks.getStencil = async (ref) => {
      if (ref.stencilKey === 'signature') throw new Error('Failed to load the stencil');
      return load(ref);
    };
    const inspector = document.createElement('stencil-inspector') as StencilInspector;
    Object.assign(inspector, {
      engine,
      callbacks,
      editing,
      node: engine.doc.nodes['A' as NodeId],
    });
    document.body.appendChild(inspector);
    await inspector.updateComplete;

    const save = await vi.waitFor(() => {
      const button = inspector.querySelector<HTMLButtonElement>('[data-testid="stencil-save"]');
      expect(button).not.toBeNull();
      return button!;
    });
    save.click();

    await vi.waitFor(() =>
      expect(inspector.querySelector('.callout')?.textContent).toContain(
        "does not show it yet: Stencil 'signature' could not be loaded.",
      ),
    );
  });
});

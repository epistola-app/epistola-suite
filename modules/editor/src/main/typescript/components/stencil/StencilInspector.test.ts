// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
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

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import {
  mountSchemaEditor,
  type SchemaEditorInstance,
  type SchemaRules,
} from './schema-editor-lib.js';
import type { EpistolaSchemaEditor } from './schema-editor/EpistolaSchemaEditor.js';

const instances: SchemaEditorInstance[] = [];

function mount(saveControlsContainer: HTMLElement | null, readonly = false, rules?: SchemaRules) {
  const container = document.createElement('div');
  document.body.append(container);

  const instance = mountSchemaEditor({
    container,
    templateId: 'example-template',
    initialSchema: null,
    initialExamples: [{ id: 'example-1', name: 'Example 1', data: {} }],
    callbacks: {},
    readonly,
    saveControlsContainer,
    validationAlertContainer: null,
    rules,
  });
  instances.push(instance);

  return {
    container,
    editor: container.querySelector<EpistolaSchemaEditor>('epistola-schema-editor')!,
    instance,
  };
}

afterEach(() => {
  for (const instance of instances.splice(0)) instance.unmount();
  document.body.innerHTML = '';
});

describe('mountSchemaEditor rules', () => {
  it('requires an example unless the host says otherwise', () => {
    expect(mount(null).editor.contractState?.canDeleteExample('example-1')).toBe(false);
    expect(
      mount(null, false, { examplesRequired: false }).editor.contractState?.canDeleteExample(
        'example-1',
      ),
    ).toBe(true);
  });
});

describe('mountSchemaEditor save controls', () => {
  it('renders save controls in the host bar rather than inside the editor', async () => {
    const saveControlsContainer = document.createElement('div');
    document.body.append(saveControlsContainer);
    const { container, editor } = mount(saveControlsContainer);

    await editor.updateComplete;

    expect(saveControlsContainer.textContent).toContain('All changes saved');
    expect(saveControlsContainer.textContent).toContain('Save');
    expect(container.querySelector('.dc-contract-save-controls')).toBeNull();
  });

  it('keeps external save state in sync with editor changes', async () => {
    const saveControlsContainer = document.createElement('div');
    document.body.append(saveControlsContainer);
    const { editor } = mount(saveControlsContainer);
    await editor.updateComplete;

    editor.contractState?.updateDraftExample('example-1', { name: 'Updated example' });
    await editor.updateComplete;

    expect(saveControlsContainer.textContent).toContain('Unsaved changes');
    expect(saveControlsContainer.textContent).toContain('Examples');
  });

  it('clears externally rendered save controls when unmounted', async () => {
    const saveControlsContainer = document.createElement('div');
    document.body.append(saveControlsContainer);
    const { editor, instance } = mount(saveControlsContainer);
    await editor.updateComplete;

    expect(saveControlsContainer.textContent).toContain('Save');

    instance.unmount();
    expect(saveControlsContainer.querySelector('.dc-contract-save-controls')).toBeNull();
  });

  it('renders no save controls when read-only', async () => {
    const externalContainer = document.createElement('div');
    document.body.append(externalContainer);
    const readOnlyMount = mount(externalContainer, true);
    await readOnlyMount.editor.updateComplete;

    expect(externalContainer.querySelector('.dc-contract-save-controls')).toBeNull();
    expect(readOnlyMount.container.querySelector('.dc-contract-save-controls')).toBeNull();
  });
});

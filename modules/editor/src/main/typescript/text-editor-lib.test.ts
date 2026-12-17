// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only
// @vitest-environment happy-dom

/**
 * The editor on a standard text's page (ADR 0059): a tab per language, a language added from a
 * choice and removed after asking, and the fields of the data type and a blank put in the wording
 * shown, the fields changed when the data type changes.
 */

import { describe, expect, it } from 'vitest';
import { NodeSelection } from 'prosemirror-state';
import type { EditorView } from 'prosemirror-view';
import { languageName, mountTextEditor } from './text-editor-lib.js';

const doc = (text: string) => ({
  type: 'doc',
  content: [{ type: 'paragraph', content: [{ type: 'text', text }] }],
});

async function settle(): Promise<void> {
  for (let i = 0; i < 3; i++) await new Promise((resolve) => setTimeout(resolve, 0));
}

function mount(readOnly = false, confirm: (message: string) => boolean = () => true) {
  const container = document.createElement('div');
  const panel = document.createElement('div');
  const root = document.createElement('div');
  root.append(container, panel);
  document.body.append(root);
  const changes: unknown[] = [];
  const editor = mountTextEditor({
    container,
    panel,
    alternatives: [
      { language: 'nl', content: doc('Beste') },
      { language: 'en', content: doc('Dear') },
    ],
    placeholders: [{ path: 'applicant.name', label: 'Name' }],
    languages: ['nl', 'en', 'de'],
    locale: 'en',
    readOnly,
    confirm,
    onChange: (alternatives) => changes.push(alternatives),
  });
  const clear = () => {
    editor.destroy();
    root.remove();
  };
  return { container, panel: root, inspector: panel, editor, changes, clear };
}

/** Selects the value in the wording of [container], as a click on it does in a browser. */
function selectValue(container: HTMLElement): void {
  const chip = container.querySelector<HTMLElement>('[data-field-kind="expression"]')!;
  const view = (chip.closest('epistola-rich-text-input') as unknown as { _view: EditorView })._view;
  let at = -1;
  view.state.doc.descendants((n, pos) => {
    if (n.type.name === 'field' && n.attrs.expression) at = pos;
  });
  view.dispatch(view.state.tr.setSelection(NodeSelection.create(view.state.doc, at)));
}

describe('the standard text editor', () => {
  it('shows a tab per language, named as a person names it, one wording at a time', async () => {
    const { container, clear } = mount();
    await settle();

    const tabs = [...container.querySelectorAll<HTMLButtonElement>('[role="tab"]')];
    expect(tabs.map((t) => t.textContent)).toEqual(['Dutch nl', 'English en']);
    const inputs = [...container.querySelectorAll<HTMLElement>('epistola-rich-text-input')];
    expect(inputs.map((i) => i.hidden)).toEqual([false, true]);

    container.querySelectorAll<HTMLButtonElement>('[role="tab"]')[1]!.click();
    expect(inputs.map((i) => i.hidden)).toEqual([true, false]);
    clear();
  });

  it('names a language by its tag when it has no name', () => {
    expect(languageName('nl', 'en')).toBe('Dutch');
    expect(languageName('nl', 'nl')).toBe('Nederlands');
    expect(languageName('qq', 'en')).toBe('qq');
  });

  it('offers the languages the text does not have yet, and adds the one chosen', async () => {
    const { container, editor, clear } = mount();
    await settle();

    const choice = container.querySelector<HTMLSelectElement>('[data-testid="text-add-language"]')!;
    expect([...choice.options].map((o) => o.value)).toEqual(['', 'de', '__other']);
    choice.value = 'de';
    choice.dispatchEvent(new Event('change'));

    expect(editor.getAlternatives().map((a) => a.language)).toEqual(['nl', 'en', 'de']);
    expect([...choice.options].map((o) => o.value)).toEqual(['', '__other']);
    expect(
      container.querySelector<HTMLButtonElement>('[role="tab"][aria-selected="true"]')!.dataset
        .language,
    ).toBe('de');
    clear();
  });

  it('takes a typed tag for a language that is not listed, and refuses one that is no tag or taken', async () => {
    const { container, editor, clear } = mount();
    await settle();

    const choice = container.querySelector<HTMLSelectElement>('[data-testid="text-add-language"]')!;
    const other = container.querySelector<HTMLElement>('.stdtext-other')!;
    expect(other.hidden).toBe(true);
    choice.value = '__other';
    choice.dispatchEvent(new Event('change'));
    expect(other.hidden).toBe(false);

    const typed = container.querySelector<HTMLInputElement>('[data-new-language]')!;
    const add = container.querySelector<HTMLButtonElement>(
      '[data-testid="text-add-other-language"]',
    )!;
    typed.value = 'Dutch';
    add.click();
    expect(container.querySelector('[role="alert"]')!.textContent).not.toBe('');
    typed.value = 'NL';
    add.click();
    expect(editor.getAlternatives()).toHaveLength(2);

    typed.value = 'nl-BE';
    add.click();
    expect(editor.getAlternatives().map((a) => a.language)).toEqual(['nl', 'en', 'nl-BE']);
    expect(container.querySelector('[role="alert"]')!.textContent).toBe('');
    expect(other.hidden).toBe(true);
    clear();
  });

  it('removes the wording shown after asking, and never the last', async () => {
    const answers = [false, true];
    const asked: string[] = [];
    const { container, editor, clear } = mount(false, (message) => {
      asked.push(message);
      return answers.shift() ?? true;
    });
    await settle();

    const remove = container.querySelector<HTMLButtonElement>(
      '[data-testid="text-remove-language"]',
    )!;
    expect(remove.textContent).toBe('Remove Dutch');
    remove.click();
    expect(editor.getAlternatives()).toHaveLength(2);
    remove.click();
    expect(asked).toHaveLength(2);
    expect(asked[0]).toContain('Dutch');
    expect(editor.getAlternatives()).toEqual([{ language: 'en', content: doc('Dear') }]);
    expect(remove.hidden).toBe(true);
    expect(editor.removeLanguage()).toBe(false);
    clear();
  });

  it('puts a value of the data type, an expression and a blank in the wording shown, each with an id', async () => {
    const { panel, editor, clear } = mount();
    await settle();

    const chips = () => [...panel.querySelectorAll<HTMLButtonElement>('.stdtext-chip')];
    expect(chips().map((c) => [c.dataset.path, c.textContent])).toEqual([
      ['applicant.name', 'Name'],
    ]);
    chips()[0]!.click();
    expect(JSON.stringify(editor.getAlternatives()[0])).toContain(
      '{"type":"field","attrs":{"id":"name","expression":"applicant.name","optional":true,"label":"Name"}}',
    );
    expect(JSON.stringify(editor.getAlternatives()[1])).not.toContain('"field"');

    panel.querySelector<HTMLInputElement>('[data-expression-label]')!.value = 'Name in capitals';
    panel.querySelector<HTMLInputElement>('[data-expression-text]')!.value =
      '$uppercase(applicant.name)';
    panel.querySelector<HTMLInputElement>('[data-expression-optional]')!.checked = true;
    panel.querySelector<HTMLButtonElement>('[data-testid="text-insert-expression"]')!.click();
    expect(JSON.stringify(editor.getAlternatives()[0])).toContain(
      '{"type":"field","attrs":{"id":"name-in-capitals","expression":"$uppercase(applicant.name)","optional":true,"label":"Name in capitals"}}',
    );

    panel.querySelector<HTMLInputElement>('[data-blank-label]')!.value = 'Reason';
    panel.querySelector<HTMLButtonElement>('[data-testid="text-insert-blank"]')!.click();
    expect(JSON.stringify(editor.getAlternatives()[0])).toContain(
      '{"type":"field","attrs":{"id":"reason","label":"Reason"}}',
    );

    editor.setPlaceholders([{ path: 'reference', label: 'Reference' }]);
    expect(chips().map((c) => c.dataset.path)).toEqual(['reference']);
    editor.setPlaceholders([]);
    expect(chips()).toHaveLength(0);
    expect(panel.querySelector('[data-testid="text-fields"]')!.textContent).not.toBe('');
    clear();
  });

  it('says which data type its values come from, and follows the data type chosen', async () => {
    const container = document.createElement('div');
    const panel = document.createElement('div');
    document.body.append(container, panel);
    const editor = mountTextEditor({
      container,
      panel,
      alternatives: [{ language: 'en', content: doc('Dear') }],
      placeholders: [{ path: 'applicant.name', label: 'Name' }],
      hasDataType: true,
      dataTypeName: 'Objection case',
      labels: { dataValue: 'Data value', dataValueFrom: 'Data value from {0}' },
    });
    await settle();
    const heading = () =>
      container.querySelector('[data-testid="text-field-search"]')!.previousElementSibling!
        .textContent;
    expect(heading()).toBe('Data value from Objection case');

    editor.setPlaceholders([{ path: 'name', label: 'Name' }], true, 'Person');
    expect(heading()).toBe('Data value from Person');
    editor.setPlaceholders([], false, null);
    expect(heading()).toBe('Data value');
    editor.destroy();
    container.remove();
    panel.remove();
  });

  it('keeps explicit expression settings when the data type picker changes', async () => {
    const { panel, editor, clear } = mount();
    await settle();
    panel.querySelector<HTMLButtonElement>('.stdtext-chip')!.click();
    const before = editor.getAlternatives();
    editor.setPlaceholders([{ path: 'reference', label: 'Reference', required: true }]);
    await settle();
    expect(editor.getAlternatives()).toEqual(before);
    clear();
  });

  it("takes Enter in its inputs as applying or inserting, never as sending the page's form", async () => {
    const form = document.createElement('form');
    const submitted: Event[] = [];
    form.addEventListener('submit', (event) => {
      event.preventDefault();
      submitted.push(event);
    });
    const { container, panel, editor, clear } = mount();
    form.append(panel);
    document.body.append(form);
    await settle();
    const enter = (input: HTMLInputElement) => {
      const event = new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true });
      input.dispatchEvent(event);
      return event.defaultPrevented;
    };

    panel.querySelector<HTMLInputElement>('[data-expression-label]')!.value = 'Shouted';
    const expression = panel.querySelector<HTMLInputElement>('[data-expression-text]')!;
    expression.value = '$uppercase(applicant.name)';
    expect(enter(expression)).toBe(true);
    expect(JSON.stringify(editor.getAlternatives()[0])).toContain('"label":"Shouted"');

    panel.querySelector<HTMLButtonElement>('.stdtext-chip')!.click();
    await settle();
    selectValue(container);
    const format = panel.querySelector<HTMLInputElement>('[data-placeholder-format]')!;
    format.value = 'uppercase';
    expect(enter(format)).toBe(true);
    expect(JSON.stringify(editor.getAlternatives()[0])).toContain('"format":{"type":"uppercase"}');
    expect(submitted).toHaveLength(0);
    form.remove();
    clear();
  });

  it('gives the value selected in the text a format', async () => {
    const { container, panel, editor, clear } = mount();
    await settle();
    const selected = panel.querySelector<HTMLElement>('[data-testid="text-selected-placeholder"]')!;
    expect(selected.hidden).toBe(true);

    panel.querySelector<HTMLButtonElement>('.stdtext-chip')!.click();
    // Inserting leaves the cursor after the value: select it, as a click on it does.
    const chip = container.querySelector<HTMLElement>('[data-field-id="name"]')!;
    const input = chip.closest('epistola-rich-text-input') as unknown as {
      _view: {
        state: {
          doc: { descendants: (f: (n: { type: { name: string } }, pos: number) => void) => void };
          tr: { setSelection: (s: unknown) => unknown };
        };
        dispatch: (tr: unknown) => void;
      };
    };
    const view = input._view;
    let at = -1;
    view.state.doc.descendants((n, pos) => {
      if (n.type.name === 'field') at = pos;
    });
    view.dispatch(view.state.tr.setSelection(NodeSelection.create(view.state.doc as never, at)));
    expect(selected.hidden).toBe(false);

    const format = panel.querySelector<HTMLInputElement>('[data-placeholder-format]')!;
    format.value = 'uppercase';
    format.dispatchEvent(new Event('change'));
    expect(JSON.stringify(editor.getAlternatives()[0])).toContain(
      '{"type":"field","attrs":{"id":"name","format":{"type":"uppercase"},"expression":"applicant.name","optional":true,"label":"Name"}}',
    );
    clear();
  });

  it('opens insertion on demand, searches field labels and closes after insertion or Escape', async () => {
    const { container, panel, editor, clear } = mount();
    await settle();
    editor.setPlaceholders([
      { path: 'applicant.name', label: 'Name' },
      { path: 'decisionDate', label: 'Decision date', format: 'date', required: true },
    ]);
    const menu = container.querySelector<HTMLDetailsElement>('[data-testid="text-insert-menu"]')!;
    expect(menu.open).toBe(false);
    menu.open = true;
    await settle();
    const search = panel.querySelector<HTMLInputElement>('[data-testid="text-field-search"]')!;
    search.value = 'DATE';
    search.dispatchEvent(new Event('input'));
    expect([...panel.querySelectorAll('.stdtext-chip')].map((e) => e.textContent)).toEqual([
      'Decision date',
    ]);
    search.dispatchEvent(
      new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true }),
    );
    expect(menu.open).toBe(false);
    expect(JSON.stringify(editor.getAlternatives()[0])).toContain(
      '"format":{"type":"date"},"expression":"decisionDate","label":"Decision date"',
    );
    menu.open = true;
    await settle();
    expect(search.value).toBe('');
    document.dispatchEvent(
      new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }),
    );
    expect(menu.open).toBe(false);
    clear();
  });

  it('edits the selected placeholder, keeps expressions under Advanced and clears the inspector on language changes', async () => {
    const { container, panel, inspector, editor, clear } = mount();
    await settle();
    expect(inspector.hidden).toBe(true);
    panel.querySelector<HTMLButtonElement>('.stdtext-chip')!.click();
    await settle();
    selectValue(container);
    expect(inspector.hidden).toBe(false);
    expect(inspector.querySelector<HTMLDetailsElement>('details')!.open).toBe(false);
    const label = inspector.querySelector<HTMLInputElement>('[data-selected-label]')!;
    label.focus();
    label.value = 'Applicant';
    label.dispatchEvent(new Event('change'));
    expect(JSON.stringify(editor.getAlternatives()[0])).toContain('"label":"Applicant"');
    // Native selection and inspector persistence are checked by TextPageUiTest in a real browser.
    const before = editor.getAlternatives()[0];
    container.querySelectorAll<HTMLButtonElement>('[role="tab"]')[1]!.click();
    expect(inspector.hidden).toBe(true);
    label.value = 'Stale';
    label.dispatchEvent(new Event('change'));
    expect(editor.getAlternatives()[0]).toEqual(before);
    expect(JSON.stringify(editor.getAlternatives()[1])).not.toContain('Stale');
    clear();
  });

  it('can rename a blank while preserving its id and keeping calculation settings hidden', async () => {
    const { container, panel, inspector, editor, clear } = mount();
    await settle();
    panel.querySelector<HTMLInputElement>('[data-blank-label]')!.value = 'Reason';
    panel.querySelector<HTMLButtonElement>('[data-testid="text-insert-blank"]')!.click();
    const input = container.querySelector('epistola-rich-text-input') as unknown as {
      _view: EditorView;
    };
    let at = -1;
    input._view.state.doc.descendants((node, pos) => {
      if (node.type.name === 'field') at = pos;
    });
    input._view.dispatch(
      input._view.state.tr.setSelection(NodeSelection.create(input._view.state.doc, at)),
    );
    const label = inspector.querySelector<HTMLInputElement>('[data-selected-label]')!;
    label.value = 'What was checked';
    label.dispatchEvent(new Event('change'));
    expect(JSON.stringify(editor.getAlternatives()[0])).toContain(
      '"id":"reason","label":"What was checked"',
    );
    expect(inspector.querySelector<HTMLElement>('.stdtext-computed-settings')!.hidden).toBe(true);
    clear();
  });

  it('offers no language choice and nothing to insert when read-only', async () => {
    const { container, panel, inspector, clear } = mount(true);
    await settle();

    expect(container.querySelector('[data-testid="text-add-language"]')).toBeNull();
    expect(container.querySelector('[data-testid="text-remove-language"]')).toBeNull();
    expect(container.querySelector('[data-testid="rich-text-toolbar"]')).toBeNull();
    expect(inspector.children).toHaveLength(0);
    expect(panel.querySelector('[data-testid="text-insert-menu"]')).toBeNull();
    clear();
  });
});

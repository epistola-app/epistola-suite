// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only
// @vitest-environment happy-dom

/**
 * The editor on a standard text's page (ADR 0059): a tab per language, a language added from a
 * choice and removed after asking, the fields of each role's data type and a blank put in the
 * wording shown, each placeholder defined once for every wording, and the roles of the text.
 */

import { describe, expect, it } from 'vitest';
import { NodeSelection } from 'prosemirror-state';
import type { EditorView } from 'prosemirror-view';
import { DOMSerializer, Node as ProsemirrorNode } from 'prosemirror-model';
import { textContentSchema } from './prosemirror/textContentSchema.js';
import {
  languageName,
  mountRoleList,
  mountTextEditor,
  withDefinitions,
  withIdsOnly,
  type TextRole,
} from './text-editor-lib.js';

const doc = (text: string) => ({
  type: 'doc',
  content: [{ type: 'paragraph', content: [{ type: 'text', text }] }],
});

async function settle(): Promise<void> {
  for (let i = 0; i < 3; i++) await new Promise((resolve) => setTimeout(resolve, 0));
}

const CASE: Record<string, TextRole> = {
  case: { label: 'The case', type: { $ref: 'epistola:dataType/case' } },
};
const FIELDS: Record<
  string,
  Array<{ path: string; label: string; format?: string; required?: boolean }>
> = {
  'epistola:dataType/case': [
    { path: 'applicant.name', label: 'Name' },
    { path: 'decisionDate', label: 'Decision date', format: 'date', required: true },
  ],
  'epistola:dataType/person': [{ path: 'name', label: 'Name' }],
};
const nl = (content: unknown) => ({
  attributes: { 'system.locale': 'nl' },
  content: content as never,
});
const en = (content: unknown) => ({
  attributes: { 'system.locale': 'en' },
  content: content as never,
});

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
    alternatives: [nl(doc('Beste')), en(doc('Dear'))],
    roles: CASE,
    fieldsOf: (type) => FIELDS[type] ?? [],
    languages: ['nl', 'en', 'de'],
    locale: 'en',
    readOnly,
    confirm,
    onChange: (wording) => changes.push(wording),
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

    expect(editor.getAlternatives().map((a) => a.attributes['system.locale'])).toEqual([
      'nl',
      'en',
      'de',
    ]);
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
    expect(editor.getAlternatives().map((a) => a.attributes['system.locale'])).toEqual([
      'nl',
      'en',
      'nl-BE',
    ]);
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
    expect(editor.getAlternatives()).toEqual([en(doc('Dear'))]);
    expect(remove.hidden).toBe(true);
    expect(editor.removeLanguage()).toBe(false);
    clear();
  });

  it('puts a value of a role, an expression and a blank in the wording shown, each defined once on the text', async () => {
    const { panel, editor, clear } = mount();
    await settle();

    const chips = () => [...panel.querySelectorAll<HTMLButtonElement>('.stdtext-chip')];
    expect(chips().map((c) => [c.dataset.role, c.dataset.path, c.textContent])).toEqual([
      ['case', 'applicant.name', 'Name'],
      ['case', 'decisionDate', 'Decision date'],
    ]);
    chips()[0]!.click();
    expect(JSON.stringify(editor.getAlternatives()[0])).toContain(
      '{"type":"field","attrs":{"id":"applicant-name"}}',
    );
    expect(JSON.stringify(editor.getAlternatives()[1])).not.toContain('"field"');
    expect(editor.getPlaceholders()).toEqual([
      {
        id: 'applicant-name',
        label: 'Name',
        expression: 'applicant.name',
        role: 'case',
        optional: true,
      },
    ]);

    panel.querySelector<HTMLInputElement>('[data-expression-label]')!.value = 'Name in capitals';
    panel.querySelector<HTMLInputElement>('[data-expression-text]')!.value =
      '$uppercase(applicant.name)';
    panel.querySelector<HTMLInputElement>('[data-expression-optional]')!.checked = true;
    panel.querySelector<HTMLButtonElement>('[data-testid="text-insert-expression"]')!.click();
    expect(editor.getPlaceholders()[1]).toEqual({
      id: 'name-in-capitals',
      label: 'Name in capitals',
      expression: '$uppercase(applicant.name)',
      role: 'case',
      optional: true,
    });

    panel.querySelector<HTMLInputElement>('[data-blank-label]')!.value = 'Reason';
    panel.querySelector<HTMLButtonElement>('[data-testid="text-insert-blank"]')!.click();
    expect(editor.getPlaceholders()[2]).toEqual({ id: 'reason', label: 'Reason' });
    expect(JSON.stringify(editor.getAlternatives()[0])).toContain(
      '{"type":"field","attrs":{"id":"reason"}}',
    );
    clear();
  });

  it('heads the values of each role by its label, and follows the roles', async () => {
    const { panel, editor, clear } = mount();
    await settle();
    const headings = () =>
      [...panel.querySelectorAll('.stdtext-role-fields > .ep-label')].map((e) => e.textContent);
    expect(headings()).toEqual(['From The case']);

    editor.setRoles({
      ...CASE,
      party: { label: 'The party', type: { $ref: 'epistola:dataType/person' } },
    });
    expect(headings()).toEqual(['From The case', 'From The party']);
    panel.querySelector<HTMLButtonElement>('.stdtext-chip[data-role="party"]')!.click();
    expect(editor.getPlaceholders().map((p) => [p.id, p.role])).toEqual([['party-name', 'party']]);
    expect(editor.rolesInUse()).toEqual(new Set(['party']));

    editor.setRoles({});
    expect(panel.querySelectorAll('.stdtext-chip')).toHaveLength(0);
    expect(panel.querySelector('[data-testid="text-fields"]')!.textContent).not.toBe('');
    clear();
  });

  it('shows each placeholder as the text defines it in every wording, and saves the wording by id', async () => {
    const container = document.createElement('div');
    const panel = document.createElement('div');
    document.body.append(container, panel);
    const field = { type: 'field', attrs: { id: 'name' } };
    const wording = {
      type: 'doc',
      content: [{ type: 'paragraph', content: [{ type: 'text', text: 'Beste ' }, field] }],
    };
    const editor = mountTextEditor({
      container,
      panel,
      alternatives: [nl(wording), en(wording)],
      placeholders: [
        { id: 'name', label: 'Applicant', expression: 'applicant.name', role: 'case' },
      ],
      roles: CASE,
      fieldsOf: (type) => FIELDS[type] ?? [],
    });
    await settle();
    expect(
      [...container.querySelectorAll('[data-field-id="name"]')].map((c) => c.textContent),
    ).toEqual(['Applicant', 'Applicant']);
    expect(editor.getAlternatives()).toEqual([nl(wording), en(wording)]);
    expect(editor.getPlaceholders()).toEqual([
      { id: 'name', label: 'Applicant', expression: 'applicant.name', role: 'case' },
    ]);

    // Renamed in one wording, it is renamed in both: the text defines it once.
    selectValue(container);
    const label = panel.querySelector<HTMLInputElement>('[data-selected-label]')!;
    label.value = 'Name';
    label.dispatchEvent(new Event('change'));
    await settle();
    expect(
      [...container.querySelectorAll('[data-field-id="name"]')].map((c) => c.textContent),
    ).toEqual(['Name', 'Name']);
    expect(editor.getPlaceholders()[0]!.label).toBe('Name');
    editor.destroy();
    container.remove();
    panel.remove();
  });

  it('takes a placeholder pasted from another text with its definition, under a new id when its id means something else here', async () => {
    const container = document.createElement('div');
    const panel = document.createElement('div');
    document.body.append(container, panel);
    const name = { id: 'name', label: 'Applicant', expression: 'applicant.name', role: 'case' };
    const wording = {
      type: 'doc',
      content: [{ type: 'paragraph', content: [{ type: 'field', attrs: { id: 'name' } }] }],
    };
    const editor = mountTextEditor({
      container,
      panel,
      alternatives: [nl(wording)],
      placeholders: [name],
      roles: CASE,
      fieldsOf: (type) => FIELDS[type] ?? [],
    });
    await settle();
    // Copied from another text: a computed total, and a "name" that there means the case's party.
    const other = ProsemirrorNode.fromJSON(textContentSchema, {
      type: 'doc',
      content: [
        {
          type: 'paragraph',
          content: [
            {
              type: 'field',
              attrs: { id: 'total', label: 'Total', expression: 'sum(items.price)', role: 'case' },
            },
            { type: 'text', text: ' ' },
            {
              type: 'field',
              attrs: { id: 'name', label: 'Party', expression: 'party.name', role: 'case' },
            },
            {
              type: 'field',
              attrs: { id: 'name', label: 'Party', expression: 'party.name', role: 'case' },
            },
          ],
        },
      ],
    });
    const page = document.createElement('div');
    page.appendChild(DOMSerializer.fromSchema(textContentSchema).serializeFragment(other.content));
    const view = (
      container.querySelector('epistola-rich-text-input') as unknown as { _view: EditorView }
    )._view;

    view.pasteHTML(page.innerHTML);
    await settle();

    const placeholders = editor.getPlaceholders();
    expect(placeholders.find((p) => p.id === 'name')).toEqual(name);
    expect(placeholders.find((p) => p.id === 'total')).toEqual({
      id: 'total',
      label: 'Total',
      expression: 'sum(items.price)',
      role: 'case',
    });
    const party = placeholders.filter((p) => p.label === 'Party');
    expect(party).toHaveLength(1);
    expect(party[0]).toMatchObject({ expression: 'party.name', role: 'case' });
    expect(party[0]!.id).not.toBe('name');
    editor.destroy();
    container.remove();
    panel.remove();
  });

  it('puts definitions on the chips and takes them off again', () => {
    const content = {
      type: 'doc',
      content: [{ type: 'paragraph', content: [{ type: 'field', attrs: { id: 'x' } }] }],
    };
    const shown = withDefinitions(
      content,
      new Map([['x', { id: 'x', label: 'X', expression: 'a', role: 'case' }]]),
    );
    expect(JSON.stringify(shown)).toContain(
      '"attrs":{"id":"x","label":"X","expression":"a","role":"case"}',
    );
    expect(withIdsOnly(shown)).toEqual(content);
    expect(JSON.stringify(withDefinitions(content, new Map()))).toContain(
      '"attrs":{"id":"x","label":"x"}',
    );
  });

  it('names a wording picked by more than its language by its attributes too', async () => {
    const container = document.createElement('div');
    document.body.append(container);
    const editor = mountTextEditor({
      container,
      alternatives: [
        nl(doc('Beste')),
        { attributes: { 'system.locale': 'nl', tone: 'formal' }, content: doc('Geachte') as never },
      ],
      locale: 'en',
    });
    await settle();
    expect([...container.querySelectorAll('[role="tab"]')].map((t) => t.textContent)).toEqual([
      'Dutch nl',
      'Dutch nl tone=formal',
    ]);
    expect(editor.getAlternatives()[1]!.attributes).toEqual({
      'system.locale': 'nl',
      tone: 'formal',
    });
    editor.destroy();
    container.remove();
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
    expect(JSON.stringify(editor.getPlaceholders())).toContain('"label":"Shouted"');

    panel.querySelector<HTMLButtonElement>('.stdtext-chip')!.click();
    await settle();
    selectValue(container);
    const format = panel.querySelector<HTMLInputElement>('[data-placeholder-format]')!;
    format.value = 'uppercase';
    expect(enter(format)).toBe(true);
    expect(JSON.stringify(editor.getPlaceholders())).toContain('"format":{"type":"uppercase"}');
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
    const chip = container.querySelector<HTMLElement>('[data-field-id="applicant-name"]')!;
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
    expect(editor.getPlaceholders()).toEqual([
      {
        id: 'applicant-name',
        label: 'Name',
        expression: 'applicant.name',
        role: 'case',
        format: { type: 'uppercase' },
        optional: true,
      },
    ]);
    clear();
  });

  it('opens insertion on demand, searches field labels and closes after insertion or Escape', async () => {
    const { container, panel, editor, clear } = mount();
    await settle();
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
    expect(editor.getPlaceholders()).toEqual([
      {
        id: 'decision-date',
        label: 'Decision date',
        expression: 'decisionDate',
        role: 'case',
        format: { type: 'date' },
      },
    ]);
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
    expect(editor.getPlaceholders()[0]!.label).toBe('Applicant');
    // Native selection and inspector persistence are checked by TextPageUiTest in a real browser.
    const before = editor.getPlaceholders();
    container.querySelectorAll<HTMLButtonElement>('[role="tab"]')[1]!.click();
    expect(inspector.hidden).toBe(true);
    label.value = 'Stale';
    label.dispatchEvent(new Event('change'));
    expect(editor.getPlaceholders()).toEqual(before);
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
    expect(editor.getPlaceholders()).toEqual([{ id: 'reason', label: 'What was checked' }]);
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

describe('the roles of a text', () => {
  const types = [
    { reference: 'epistola:dataType/case', name: 'Case' },
    { reference: 'epistola:dataType/person', name: 'Person', alias: 'shared' },
  ];

  it('adds a role of the first data type, renames and retypes it, and removes one no placeholder reads', () => {
    const container = document.createElement('div');
    document.body.append(container);
    const seen: Array<Record<string, TextRole>> = [];
    let used = new Set<string>(['case']);
    const list = mountRoleList({
      container,
      roles: CASE,
      dataTypes: types,
      inUse: () => used,
      onChange: (roles) => seen.push(roles),
    });

    const remove = () => [
      ...container.querySelectorAll<HTMLButtonElement>('[data-testid="text-remove-role"]'),
    ];
    expect(remove()[0]!.disabled).toBe(true);
    expect(container.querySelector<HTMLInputElement>('[data-role-name]')!.readOnly).toBe(true);

    container.querySelector<HTMLButtonElement>('[data-testid="text-add-role"]')!.click();
    expect(Object.keys(list.getRoles())).toEqual(['case', 'case-2']);
    const row = container.querySelectorAll('.stdtext-role-row')[1]!;
    const name = row.querySelector<HTMLInputElement>('[data-role-name]')!;
    name.value = 'Not A Name';
    name.dispatchEvent(new Event('change'));
    expect(name.value).toBe('case-2');
    name.value = 'party';
    name.dispatchEvent(new Event('change'));
    const label = row.querySelector<HTMLInputElement>('[data-role-label]')!;
    label.value = 'The party';
    label.dispatchEvent(new Event('input'));
    const type = row.querySelector<HTMLSelectElement>('[data-role-type]')!;
    type.value = 'epistola:dataType/person';
    type.dispatchEvent(new Event('change'));
    expect(seen.at(-1)).toEqual({
      ...CASE,
      party: { label: 'The party', type: { $ref: 'epistola:dataType/person' } },
    });

    used = new Set();
    list.refresh();
    remove()[0]!.click();
    expect(Object.keys(list.getRoles())).toEqual(['party']);
    container.remove();
  });

  it('keeps a role whose data type is not listed, and offers nothing to change when read-only', () => {
    const container = document.createElement('div');
    mountRoleList({
      container,
      roles: { gone: { label: 'Gone', type: { $ref: 'epistola:dataType/old/x' } } },
      dataTypes: types,
      readOnly: true,
    });
    expect(container.querySelector<HTMLSelectElement>('[data-role-type]')!.value).toBe(
      'epistola:dataType/old/x',
    );
    expect(container.querySelector('[data-testid="text-add-role"]')).toBeNull();
    expect(container.querySelector('[data-testid="text-remove-role"]')).toBeNull();
  });
});

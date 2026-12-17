// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * @module @epistola/editor/text-editor
 *
 * The wording of a standard text, with language tabs, an on-demand insertion picker and settings
 * for the selected placeholder. The picker copies initial settings from a data-type field once.
 * Every computed placeholder stores a JSONata expression; authors can edit it under Advanced.
 * A blank is filled by the letter writer. Each placeholder has an id unique in its wording.
 *
 * Public API:
 *   mountTextEditor(options) → TextEditorInstance
 */

import './schema-editor/sections/EpistolaRichTextInput.js';
import type {
  EpistolaRichTextInput,
  PlaceholderAttrs,
  PlaceholderField,
} from './schema-editor/sections/EpistolaRichTextInput.js';
import { upgradeLegacyContent } from './prosemirror/textContentSchema.js';
import type { PlaceholderFormat } from './prosemirror/textContentSchema.js';
import type { JsonValue } from './schema-editor/types.js';

/** One wording of a text: its language (BCP 47) and its content, a text-content-v1 document. */
export interface TextAlternative {
  language: string;
  content: JsonValue | null;
}

/** The words the editor shows, in the viewer's language. */
export interface TextEditorLabels {
  /** The tab list. */
  languages?: string;
  /** The choice that adds a language, before one is chosen. */
  addLanguage?: string;
  /** The choice's last option, for a language that is not listed. */
  otherLanguage?: string;
  /** The field for a language that is not listed. */
  newLanguage?: string;
  /** The button beside that field. */
  add?: string;
  /** The button that removes the wording shown; `{0}` is its language. */
  removeLanguage?: string;
  /** Asked before a wording with text is removed; `{0}` is its language. */
  removeConfirm?: string;
  languageInvalid?: string;
  /** Above the fields of the data type. */
  fieldsHint?: string;
  /** In their place when the text has no data type, or the data type no simple field. */
  noFields?: string;
  blank?: string;
  blankHint?: string;
  blankLabel?: string;
  insertBlank?: string;
  expression?: string;
  expressionHint?: string;
  /** The field for what the expression is called. */
  expressionLabel?: string;
  /** The field for the expression itself. */
  expressionText?: string;
  /** The choice that lets the expression give nothing. */
  expressionOptional?: string;
  /** Above what can be changed of the placeholder selected. */
  selected?: string;
  /** The field for a value's format. */
  format?: string;
  formatHint?: string;
  asReturned?: string;
  date?: string;
  dateTime?: string;
  number?: string;
  boolean?: string;
  uppercase?: string;
  lowercase?: string;
  capitalized?: string;
  insertPlaceholder?: string;
  dataValue?: string;
  /** The heading of the data values, naming the data type they come from: `{0}` is its name. */
  dataValueFrom?: string;
  searchFields?: string;
  noMatches?: string;
  configureData?: string;
  advanced?: string;
  languageOptions?: string;
  label?: string;
  close?: string;
}

export interface TextEditorOptions {
  container: HTMLElement;
  /** Where settings for the selected placeholder are shown; none disables author controls. */
  panel?: HTMLElement | null;
  /** Its wording per language, as stored. */
  alternatives: TextAlternative[];
  /** The fields of its data type a placeholder may name. */
  placeholders?: PlaceholderField[];
  /** Whether there is a subject for computed expressions, even when it has no simple fields. */
  hasDataType?: boolean;
  /** The name of the text's data type, said above its values. */
  dataTypeName?: string | null;
  /** The languages offered to add, as tags (`nl`, `en`); any other is typed. */
  languages?: string[];
  /** The viewer's language, in which languages are named. */
  locale?: string;
  readOnly?: boolean;
  labels?: TextEditorLabels;
  /** Asks before a wording with text is removed; the browser's own question by default. */
  confirm?: (message: string) => boolean;
  onChange?: (alternatives: TextAlternative[]) => void;
  /** Opens the page settings when a text has no fields to pick. */
  onConfigureData?: () => void;
}

export interface TextEditorInstance {
  /** Its wording per language as it is now, in tab order. */
  getAlternatives(): TextAlternative[];
  /** The fields a placeholder may name, when the data type changes. */
  setPlaceholders(
    placeholders: PlaceholderField[],
    hasDataType?: boolean,
    dataTypeName?: string | null,
  ): void;
  /** Adds a wording in [language], empty, and shows it; false when the tag is not valid or taken. */
  addLanguage(language: string): boolean;
  /** Removes the wording shown; false when it is the last. */
  removeLanguage(): boolean;
  destroy(): void;
}

/** A BCP 47 tag as the contract takes one (`nl`, `nl-NL`, `zh-Hant-TW`): `TextResource.LANGUAGE_PATTERN`. */
export const LANGUAGE_PATTERN = /^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*$/;

const EMPTY_DOC = { type: 'doc', content: [{ type: 'paragraph' }] } as unknown as JsonValue;
const OTHER = '__other';

/** [tag] as a person names the language in [locale] (`nl` is "Dutch"); the tag itself when it has no name. */
export function languageName(tag: string, locale?: string): string {
  try {
    const name = new Intl.DisplayNames(locale ? [locale] : undefined, { type: 'language' }).of(tag);
    if (!name || name.toLowerCase() === tag.toLowerCase()) return tag;
    return name.charAt(0).toLocaleUpperCase(locale) + name.slice(1);
  } catch {
    return tag;
  }
}

/** Whether [content] holds anything: text, or a placeholder. */
function hasContent(content: JsonValue | null): boolean {
  if (!content || typeof content !== 'object') return false;
  if (Array.isArray(content)) return content.some(hasContent);
  const node = content as Record<string, JsonValue>;
  if (node.type === 'field') return true;
  if (typeof node.text === 'string' && node.text.trim().length > 0) return true;
  return hasContent(node.content ?? null);
}

function element<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  className: string,
  text?: string,
): HTMLElementTagNameMap[K] {
  const el = document.createElement(tag);
  if (className) el.className = className;
  if (text !== undefined) el.textContent = text;
  return el;
}

export function mountTextEditor(options: TextEditorOptions): TextEditorInstance {
  const { container, panel = null, readOnly = false, labels = {}, locale } = options;
  const ask = options.confirm ?? ((message: string) => window.confirm(message));
  const nameOf = (tag: string) => languageName(tag, locale);
  let placeholders = options.placeholders ?? [];
  let hasDataType = options.hasDataType ?? placeholders.length > 0;
  let dataTypeName = options.dataTypeName ?? null;
  // Says where the values come from, so a person sees which data type they write against.
  const valuesHeading = element('span', 'ep-label');
  const renderValuesHeading = () => {
    valuesHeading.textContent = dataTypeName
      ? (labels.dataValueFrom ?? 'Data value from {0}').replace('{0}', dataTypeName)
      : (labels.dataValue ?? 'Data value');
  };
  renderValuesHeading();
  let expressionChoice: HTMLDetailsElement | null = null;
  const wordings: Array<{
    language: string;
    content: JsonValue | null;
    input: EpistolaRichTextInput;
  }> = [];
  let shown = 0;
  let clearSelection = () => {};
  const prefix = `stdtext-${Math.random().toString(36).slice(2, 9)}`;
  const insertion = element('details', 'stdtext-insert');
  const insertionTrigger = element(
    'summary',
    'ep-btn ep-btn-outline',
    labels.insertPlaceholder ?? 'Insert placeholder',
  );
  insertion.dataset.testid = 'text-insert-menu';
  insertion.append(insertionTrigger);
  if (panel) panel.hidden = true;

  container.classList.add('ep-rich-text-fields', 'stdtext-editor');
  const bar = element('div', 'stdtext-languages');
  const tabs = element('div', 'tab-nav');
  tabs.setAttribute('role', 'tablist');
  tabs.setAttribute('aria-label', labels.languages ?? 'Languages');
  bar.append(tabs);
  const editors = element('div', 'stdtext-wordings');
  container.replaceChildren(bar, editors);

  const changed = () => {
    options.onChange?.(getAlternatives());
  };

  function getAlternatives(): TextAlternative[] {
    return wordings.map(({ language, content }) => ({ language, content }));
  }

  // --- Languages: a tab for each, a choice to add one, a button to remove the one shown ---

  let addChoice: HTMLSelectElement | null = null;
  let removeButton: HTMLButtonElement | null = null;
  const languageMenu = element('details', 'stdtext-language-menu');

  function render(): void {
    clearSelection();
    insertion.open = false;
    languageMenu.open = false;
    languageMenu.hidden = wordings.length <= 1;
    tabs.replaceChildren(
      ...wordings.map((wording, index) => {
        const tab = element('button', index === shown ? 'tab-nav-item active' : 'tab-nav-item');
        tab.type = 'button';
        tab.setAttribute('role', 'tab');
        tab.setAttribute('aria-selected', String(index === shown));
        tab.dataset.language = wording.language;
        tab.tabIndex = index === shown ? 0 : -1;
        tab.id = `${prefix}-tab-${index}`;
        tab.setAttribute('aria-controls', `${prefix}-wording-${index}`);
        const name = nameOf(wording.language);
        tab.append(name);
        if (name !== wording.language) {
          tab.append(' ', element('span', 'stdtext-tag', wording.language));
        }
        tab.addEventListener('keydown', (event) => {
          const next =
            event.key === 'ArrowRight'
              ? (index + 1) % wordings.length
              : event.key === 'ArrowLeft'
                ? (index + wordings.length - 1) % wordings.length
                : event.key === 'Home'
                  ? 0
                  : event.key === 'End'
                    ? wordings.length - 1
                    : null;
          if (next === null) return;
          event.preventDefault();
          shown = next;
          render();
          tabs.querySelector<HTMLButtonElement>('[aria-selected="true"]')?.focus();
        });
        tab.addEventListener('click', () => {
          shown = index;
          render();
        });
        return tab;
      }),
    );
    wordings.forEach((wording, index) => {
      wording.input.hidden = index !== shown;
      wording.input.id = `${prefix}-wording-${index}`;
      wording.input.setAttribute('role', 'tabpanel');
      wording.input.setAttribute('aria-labelledby', `${prefix}-tab-${index}`);
    });
    if (removeButton) {
      const current = wordings[shown];
      removeButton.hidden = wordings.length <= 1;
      removeButton.textContent = (labels.removeLanguage ?? 'Remove {0}').replace(
        '{0}',
        current ? nameOf(current.language) : '',
      );
    }
    if (addChoice) {
      const taken = new Set(wordings.map((w) => w.language.toLowerCase()));
      const offered = (options.languages ?? []).filter((tag) => !taken.has(tag.toLowerCase()));
      const option = (text: string, value: string) => {
        const el = element('option', '', text);
        el.value = value;
        return el;
      };
      addChoice.replaceChildren(
        option(`+ ${labels.addLanguage ?? 'Add a language'}`, ''),
        ...offered.map((tag) => {
          const name = nameOf(tag);
          return option(name === tag ? tag : `${name} (${tag})`, tag);
        }),
        option(labels.otherLanguage ?? 'Another language…', OTHER),
      );
      addChoice.value = '';
    }
  }

  function add(language: string, content: JsonValue | null): void {
    const input = document.createElement('epistola-rich-text-input') as EpistolaRichTextInput;
    input.mode = 'text-content';
    content = upgradeLegacyContent(content, placeholders) as JsonValue | null;
    input.value = content;
    input.readOnly = readOnly;
    input.dataset.language = language;
    input.lang = language;
    const wording = { language, content, input };
    input.addEventListener('rich-text-change', (event) => {
      wording.content = (event as CustomEvent<{ value: JsonValue }>).detail.value;
      changed();
    });
    wordings.push(wording);
    editors.append(input);
  }

  function addLanguage(language: string): boolean {
    const tag = language.trim();
    const taken = wordings.some((w) => w.language.toLowerCase() === tag.toLowerCase());
    if (!LANGUAGE_PATTERN.test(tag) || tag.length > 35 || taken) return false;
    add(tag, EMPTY_DOC);
    shown = wordings.length - 1;
    render();
    changed();
    // The new wording is drawn first; then the cursor goes there.
    const added = wordings[shown]?.input;
    void added?.updateComplete.then(() => added.focus());
    return true;
  }

  function removeLanguage(): boolean {
    if (wordings.length <= 1) return false;
    const [removed] = wordings.splice(shown, 1);
    removed?.input.remove();
    shown = Math.min(shown, wordings.length - 1);
    render();
    changed();
    return true;
  }

  if (!readOnly) {
    addChoice = element('select', 'ep-select ep-select-sm stdtext-add');
    addChoice.dataset.testid = 'text-add-language';
    addChoice.setAttribute('aria-label', labels.addLanguage ?? 'Add a language');

    const other = element('span', 'stdtext-other');
    other.hidden = true;
    const otherInput = element('input', 'ep-input ep-input-sm');
    otherInput.type = 'text';
    otherInput.maxLength = 35;
    otherInput.placeholder = labels.newLanguage ?? 'Language tag, such as nl-BE';
    otherInput.setAttribute('aria-label', labels.newLanguage ?? 'Language tag, such as nl-BE');
    otherInput.dataset.newLanguage = '';
    const otherAdd = element('button', 'ep-btn ep-btn-sm ep-btn-outline', labels.add ?? 'Add');
    otherAdd.type = 'button';
    otherAdd.dataset.testid = 'text-add-other-language';
    other.append(otherInput, otherAdd);

    const problem = element('span', 'form-error');
    problem.setAttribute('role', 'alert');

    const addTyped = () => {
      if (!addLanguage(otherInput.value)) {
        problem.textContent =
          labels.languageInvalid ??
          'A language tag such as nl or nl-BE that this text does not have yet.';
        return;
      }
      problem.textContent = '';
      otherInput.value = '';
      other.hidden = true;
    };
    addChoice.addEventListener('change', () => {
      const chosen = addChoice?.value ?? '';
      problem.textContent = '';
      if (chosen === OTHER) {
        other.hidden = false;
        otherInput.focus();
      } else if (chosen) {
        other.hidden = true;
        addLanguage(chosen);
      }
      if (addChoice) addChoice.value = '';
    });
    otherAdd.addEventListener('click', addTyped);
    otherInput.addEventListener('keydown', (event) => {
      if (event.key === 'Enter') {
        event.preventDefault();
        addTyped();
      } else if (event.key === 'Escape') {
        other.hidden = true;
        problem.textContent = '';
      }
    });

    removeButton = element('button', 'ep-btn ep-btn-sm ep-btn-outline stdtext-remove');
    removeButton.type = 'button';
    removeButton.dataset.testid = 'text-remove-language';
    removeButton.addEventListener('click', () => {
      const current = wordings[shown];
      if (!current) return;
      const question = (
        labels.removeConfirm ?? 'Remove the {0} wording? What is written in it is lost.'
      ).replace('{0}', nameOf(current.language));
      if (hasContent(current.content) && !ask(question)) return;
      removeLanguage();
    });

    languageMenu.append(
      element(
        'summary',
        'ep-btn ep-btn-sm ep-btn-outline',
        labels.languageOptions ?? 'Language options',
      ),
      removeButton,
    );
    bar.append(addChoice, other, languageMenu);
    container.append(problem);
  }

  // The insertion picker preserves ProseMirror's selection while its controls have focus.
  const fields = element('div', 'stdtext-fields');
  fields.dataset.testid = 'text-fields';
  const search = element('input', 'ep-input');
  search.type = 'search';
  search.maxLength = 200;
  search.placeholder = labels.searchFields ?? 'Search data values';
  search.setAttribute('aria-label', search.placeholder);
  search.dataset.testid = 'text-field-search';
  search.addEventListener('input', renderFields);
  search.addEventListener('keydown', (event) => {
    if (event.key !== 'Enter') return;
    event.preventDefault();
    fields.querySelector<HTMLButtonElement>('.stdtext-chip')?.click();
  });
  const closeInsertion = () => {
    insertion.open = false;
    search.value = '';
    renderFields();
  };
  function insert(attrs: PlaceholderAttrs): void {
    if (wordings[shown]?.input.insertPlaceholder(attrs)) closeInsertion();
  }
  const dismissInsertion = (event: PointerEvent) => {
    if (event.target instanceof Node && !insertion.contains(event.target)) closeInsertion();
  };
  const insertionKeys = (event: KeyboardEvent) => {
    if (event.key !== 'Escape' || !insertion.open) return;
    event.preventDefault();
    closeInsertion();
    insertionTrigger.focus();
  };
  insertionTrigger.addEventListener('click', () => {
    search.value = '';
    renderFields();
  });
  insertion.addEventListener('keydown', insertionKeys);
  insertion.addEventListener('toggle', () => {
    document.removeEventListener('pointerdown', dismissInsertion);
    document.removeEventListener('keydown', insertionKeys);
    if (!insertion.open) return;
    document.addEventListener('pointerdown', dismissInsertion);
    document.addEventListener('keydown', insertionKeys);
    if (placeholders.length) search.focus();
  });

  function renderFields(): void {
    if (placeholders.length === 0) {
      search.hidden = true;
      fields.replaceChildren(
        element(
          'p',
          'form-hint',
          labels.noFields ?? 'Choose a data type to put its fields in the text.',
        ),
      );
      if (options.onConfigureData) {
        const configure = element(
          'button',
          'ep-btn ep-btn-sm ep-btn-outline',
          labels.configureData ?? 'Choose data in Text settings',
        );
        configure.type = 'button';
        configure.addEventListener('click', () => {
          closeInsertion();
          options.onConfigureData?.();
        });
        fields.append(configure);
      }
      return;
    }
    search.hidden = false;
    const chips = element('div', 'stdtext-chips');
    const query = search.value.trim().toLocaleLowerCase(locale);
    for (const field of placeholders.filter((field) =>
      `${field.label} ${field.path}`.toLocaleLowerCase(locale).includes(query),
    )) {
      const chip = element('button', 'ep-field-chip stdtext-chip', field.label || field.path);
      chip.type = 'button';
      chip.title = field.path;
      chip.dataset.path = field.path;
      // Keeps the cursor where it is in the text.
      chip.addEventListener('mousedown', (event) => event.preventDefault());
      chip.addEventListener('click', () => {
        const type =
          field.format === 'date' || field.format === 'date-time'
            ? field.format
            : field.type === 'number' || field.type === 'integer'
              ? 'number'
              : field.type === 'boolean'
                ? 'boolean'
                : null;
        insert({
          expression: field.path,
          label: field.label,
          optional: field.required !== true,
          format: type ? { type } : null,
        });
      });
      chips.append(chip);
    }
    fields.replaceChildren(
      element(
        'p',
        'form-hint',
        labels.fieldsHint ?? 'Click one to put it where the cursor is in the text.',
      ),
      ...(chips.childElementCount
        ? [chips]
        : [element('p', 'form-hint', labels.noMatches ?? 'No matching data values.')]),
    );
  }

  if (panel && !readOnly) {
    const blank = element('div', 'stdtext-blank');
    const blankId = `stdtext-blank-${Math.random().toString(36).slice(2, 8)}`;
    const blankLabel = element('label', 'ep-label', labels.blank ?? 'A blank');
    blankLabel.htmlFor = blankId;
    const blankHint = element(
      'span',
      'form-hint',
      labels.blankHint ??
        'A gap the person writing the letter fills in. Say what goes there, such as “Reason”.',
    );
    const row = element('div', 'stdtext-blank-row');
    const blankInput = element('input', 'ep-input ep-input-sm');
    blankInput.type = 'text';
    blankInput.id = blankId;
    blankInput.maxLength = 200;
    blankInput.placeholder = labels.blankLabel ?? 'What goes there';
    blankInput.dataset.blankLabel = '';
    const blankButton = element(
      'button',
      'ep-btn ep-btn-sm ep-btn-outline',
      labels.insertBlank ?? 'Insert',
    );
    blankButton.type = 'button';
    blankButton.dataset.testid = 'text-insert-blank';
    const insertBlank = () => {
      const label = blankInput.value.trim();
      if (!label) {
        blankInput.focus();
        return;
      }
      insert({ label });
      blankInput.value = '';
    };
    blankButton.addEventListener('click', insertBlank);
    blankInput.addEventListener('keydown', (event) => {
      if (event.key === 'Enter') {
        event.preventDefault();
        insertBlank();
      }
    });
    row.append(blankInput, blankButton);
    blank.append(blankLabel, blankHint, row);
    const choices = element('div', 'stdtext-insert-content');
    choices.append(valuesHeading, search, fields, blank);
    const advanced = element('details', 'stdtext-advanced');
    expressionChoice = advanced;
    advanced.hidden = !hasDataType;
    advanced.append(element('summary', '', labels.advanced ?? 'Advanced'), expressionPanel());
    choices.append(advanced);
    insertion.append(choices);
    container.insertBefore(insertion, editors);
    panel.replaceChildren(selectedPanel());
    renderFields();
  }

  /** An expression to insert: what it is called, the expression, and whether it may give nothing. */
  function expressionPanel(): HTMLElement {
    const box = element('div', 'stdtext-blank stdtext-expression');
    box.append(
      element('span', 'ep-label', labels.expression ?? 'An expression'),
      element(
        'span',
        'form-hint',
        labels.expressionHint ??
          'Worked out from the data when the letter is written, such as $uppercase(applicant.name).',
      ),
    );
    const label = element('input', 'ep-input ep-input-sm');
    label.type = 'text';
    label.maxLength = 200;
    label.placeholder = labels.expressionLabel ?? 'What it is called';
    label.setAttribute('aria-label', label.placeholder);
    label.dataset.expressionLabel = '';
    const text = element('input', 'ep-input ep-input-sm');
    text.type = 'text';
    text.maxLength = 2000;
    text.placeholder = labels.expressionText ?? 'Expression';
    text.setAttribute('aria-label', text.placeholder);
    text.dataset.expressionText = '';
    const optionalLabel = element('label', 'ep-checkbox-label');
    const optional = element('input', 'ep-checkbox');
    optional.type = 'checkbox';
    optional.dataset.expressionOptional = '';
    optionalLabel.append(optional, ' ', labels.expressionOptional ?? 'May give nothing');
    const button = element(
      'button',
      'ep-btn ep-btn-sm ep-btn-outline',
      labels.insertBlank ?? 'Insert',
    );
    button.type = 'button';
    button.dataset.testid = 'text-insert-expression';
    button.addEventListener('click', () => {
      if (!label.value.trim()) return label.focus();
      if (!text.value.trim()) return text.focus();
      insert({
        label: label.value.trim(),
        expression: text.value.trim(),
        optional: optional.checked || null,
      });
      label.value = '';
      text.value = '';
      optional.checked = false;
    });
    // Enter inserts it, and does not send the page's form, which would save the text.
    for (const input of [label, text]) {
      input.addEventListener('keydown', (event) => {
        if (event.key !== 'Enter') return;
        event.preventDefault();
        button.click();
      });
    }
    box.append(label, text, optionalLabel, button);
    return box;
  }

  /** The selected placeholder's settings. A blank has a label; computed values have explicit settings. */
  function selectedPanel(): HTMLElement {
    const box = element('div', 'stdtext-selected');
    box.dataset.testid = 'text-selected-placeholder';
    box.hidden = true;
    const heading = element('div', 'stdtext-inspector-heading');
    const title = element('h2', 'stdtext-card-title', labels.selected ?? 'Placeholder');
    const close = element('button', 'ep-btn ep-btn-sm ep-btn-outline', labels.close ?? 'Close');
    close.type = 'button';
    close.dataset.testid = 'text-close-placeholder';
    heading.append(title, close);
    const control = (name: string, input: HTMLElement) => {
      const wrapper = element('label', 'stdtext-control');
      wrapper.append(element('span', 'ep-label', name), input);
      return wrapper;
    };
    const label = element('input', 'ep-input');
    label.type = 'text';
    label.maxLength = 200;
    label.dataset.selectedLabel = '';
    const expression = element('textarea', 'ep-textarea');
    expression.maxLength = 2000;
    expression.rows = 3;
    expression.dataset.selectedExpression = '';
    const advanced = element('details', 'stdtext-advanced');
    const id = element('code', 'stdtext-tag');
    advanced.append(
      element('summary', '', labels.advanced ?? 'Advanced'),
      control(labels.expressionText ?? 'Expression', expression),
      id,
    );
    const format = element('select', 'ep-select');
    format.dataset.placeholderFormat = '';
    const names: Record<string, string> = {
      '': labels.asReturned ?? 'As returned',
      date: labels.date ?? 'Date',
      'date-time': labels.dateTime ?? 'Date and time',
      number: labels.number ?? 'Number',
      boolean: labels.boolean ?? 'Yes/no',
      uppercase: labels.uppercase ?? 'Capitals',
      lowercase: labels.lowercase ?? 'Lower case',
      capitalized: labels.capitalized ?? 'First letter capital',
    };
    for (const [value, name] of Object.entries(names)) {
      const option = element('option', '', name);
      option.value = value;
      format.append(option);
    }
    const pattern = element('input', 'ep-input');
    pattern.type = 'text';
    pattern.maxLength = 50;
    pattern.dataset.placeholderPattern = '';
    const patternLabel = control(labels.formatHint ?? 'Date or number pattern (optional)', pattern);
    const optional = element('input', 'ep-checkbox');
    optional.type = 'checkbox';
    optional.dataset.selectedOptional = '';
    const optionalLabel = element('label', 'ep-checkbox-label');
    optionalLabel.append(optional, ' ', labels.expressionOptional ?? 'May be empty');
    const computedSettings = element('div', 'stdtext-computed-settings');
    computedSettings.append(
      control(labels.format ?? 'Format', format),
      patternLabel,
      optionalLabel,
      advanced,
    );
    const blankHint = element(
      'p',
      'form-hint',
      labels.blankHint ?? 'The letter writer fills this in.',
    );
    let selectedId: string | null = null;
    let computed = false;
    clearSelection = () => {
      selectedId = null;
      box.hidden = true;
      advanced.open = false;
      if (panel) panel.hidden = true;
    };
    close.addEventListener('click', () => {
      clearSelection();
      wordings[shown]?.input.focus();
    });
    const apply = () => {
      if (selectedId === null || !label.value.trim() || (computed && !expression.value.trim()))
        return;
      const type = format.value as PlaceholderFormat['type'];
      patternLabel.hidden = !['date', 'date-time', 'number'].includes(type);
      wordings[shown]?.input.updatePlaceholder(selectedId, {
        label: label.value.trim(),
        ...(computed
          ? {
              expression: expression.value.trim(),
              optional: optional.checked,
              format: type
                ? {
                    type,
                    ...(!patternLabel.hidden && pattern.value.trim()
                      ? { pattern: pattern.value.trim() }
                      : {}),
                  }
                : null,
            }
          : {}),
      });
    };
    for (const input of [format, pattern, label, expression, optional]) {
      input.addEventListener('change', apply);
      input.addEventListener('keydown', (event) => {
        if (
          event instanceof KeyboardEvent &&
          event.key === 'Enter' &&
          !(event.target instanceof HTMLTextAreaElement)
        ) {
          event.preventDefault();
          apply();
        }
      });
    }
    box.append(heading, control(labels.label ?? 'Label', label), blankHint, computedSettings);
    editors.addEventListener('placeholder-select', (event) => {
      if (event.target !== wordings[shown]?.input) return;
      const attrs = (event as CustomEvent<{ attrs: PlaceholderAttrs | null }>).detail.attrs;
      if (!attrs) {
        clearSelection();
        return;
      }
      if (attrs.id !== selectedId) advanced.open = false;
      selectedId = attrs.id ?? null;
      box.hidden = false;
      if (panel) panel.hidden = false;
      computed = Boolean(attrs.expression);
      computedSettings.hidden = !computed;
      blankHint.hidden = computed;
      id.textContent = selectedId;
      label.value = attrs.label ?? '';
      expression.value = attrs.expression ?? '';
      optional.checked = attrs.optional === true;
      format.value = attrs.format?.type ?? '';
      pattern.value = attrs.format?.pattern ?? '';
      patternLabel.hidden = !['date', 'date-time', 'number'].includes(format.value);
    });
    return box;
  }

  for (const alternative of options.alternatives) add(alternative.language, alternative.content);
  if (wordings.length === 0) add('nl', EMPTY_DOC);
  render();

  return {
    getAlternatives,
    setPlaceholders: (next, typed = next.length > 0, name = null) => {
      placeholders = next;
      hasDataType = typed;
      dataTypeName = typed ? name : null;
      renderValuesHeading();
      if (expressionChoice) expressionChoice.hidden = !hasDataType;
      renderFields();
    },
    addLanguage,
    removeLanguage,
    destroy: () => {
      document.removeEventListener('pointerdown', dismissInsertion);
      document.removeEventListener('keydown', insertionKeys);
      container.replaceChildren();
      panel?.replaceChildren();
      if (panel) panel.hidden = true;
    },
  };
}

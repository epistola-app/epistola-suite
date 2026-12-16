// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * @module @epistola/editor/text-editor
 *
 * The editor on a standard text's page (ADR 0059, docs/standard-texts.md): its wording per language,
 * a tab for each, named as a person names the language, with a choice to add one and a button to
 * remove the one shown; each wording a text-content-v1 document with placeholders. Beside it, a panel
 * of what can be put in the text: the fields of the text's data type, each a chip inserted as a value
 * where the cursor is; an expression, which Epistola works out, named by a label; and a blank, which
 * the person writing the letter fills in. Each placeholder gets an id unique in its wording, which a
 * letter's marks refer to. A value selected in the text can be given a format.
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
import { kindOf, upgradeLegacyContent } from './prosemirror/textContentSchema.js';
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
  /** Above the fields when the text holds values that are no field of its data type; `{0}` lists them. */
  unknownValues?: string;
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
}

export interface TextEditorOptions {
  container: HTMLElement;
  /** Where the fields and the blank to insert are shown; none shows neither. */
  panel?: HTMLElement | null;
  /** Its wording per language, as stored. */
  alternatives: TextAlternative[];
  /** The fields of its data type a placeholder may name. */
  placeholders?: PlaceholderField[];
  /** The languages offered to add, as tags (`nl`, `en`); any other is typed. */
  languages?: string[];
  /** The viewer's language, in which languages are named. */
  locale?: string;
  readOnly?: boolean;
  labels?: TextEditorLabels;
  /** Asks before a wording with text is removed; the browser's own question by default. */
  confirm?: (message: string) => boolean;
  onChange?: (alternatives: TextAlternative[]) => void;
}

export interface TextEditorInstance {
  /** Its wording per language as it is now, in tab order. */
  getAlternatives(): TextAlternative[];
  /** The fields a placeholder may name, when the data type changes. */
  setPlaceholders(placeholders: PlaceholderField[]): void;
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
  const wordings: Array<{
    language: string;
    content: JsonValue | null;
    input: EpistolaRichTextInput;
  }> = [];
  let shown = 0;

  container.classList.add('ep-rich-text-fields', 'stdtext-editor');
  const bar = element('div', 'stdtext-languages');
  const tabs = element('div', 'tab-nav');
  tabs.setAttribute('role', 'tablist');
  tabs.setAttribute('aria-label', labels.languages ?? 'Languages');
  bar.append(tabs);
  const editors = element('div', 'stdtext-wordings');
  container.replaceChildren(bar, editors);

  const changed = () => {
    renderUnknown();
    options.onChange?.(getAlternatives());
  };

  function getAlternatives(): TextAlternative[] {
    return wordings.map(({ language, content }) => ({ language, content }));
  }

  // --- Languages: a tab for each, a choice to add one, a button to remove the one shown ---

  let addChoice: HTMLSelectElement | null = null;
  let removeButton: HTMLButtonElement | null = null;

  function render(): void {
    tabs.replaceChildren(
      ...wordings.map((wording, index) => {
        const tab = element('button', index === shown ? 'tab-nav-item active' : 'tab-nav-item');
        tab.type = 'button';
        tab.setAttribute('role', 'tab');
        tab.setAttribute('aria-selected', String(index === shown));
        tab.dataset.language = wording.language;
        const name = nameOf(wording.language);
        tab.append(name);
        if (name !== wording.language) {
          tab.append(' ', element('span', 'stdtext-tag', wording.language));
        }
        tab.addEventListener('click', () => {
          shown = index;
          render();
        });
        return tab;
      }),
    );
    wordings.forEach((wording, index) => {
      wording.input.hidden = index !== shown;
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

    removeButton = element('button', 'ep-btn ep-btn-sm ep-btn-ghost stdtext-remove');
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

    bar.append(addChoice, other, removeButton);
    container.append(problem);
  }

  // --- What can be put in the text: the data type's fields, and a blank ---

  const fields = element('div', 'stdtext-fields');
  fields.dataset.testid = 'text-fields';
  // The values the text holds that are no field of its data type, as switching it leaves them.
  const unknown = element('p', 'form-error');
  unknown.dataset.testid = 'text-unknown-values';
  unknown.hidden = true;

  function renderUnknown(): void {
    unknown.hidden = true;
  }

  function insert(attrs: PlaceholderAttrs): void {
    wordings[shown]?.input.insertPlaceholder(attrs);
  }

  function renderFields(): void {
    if (placeholders.length === 0) {
      fields.replaceChildren(
        element(
          'p',
          'form-hint',
          labels.noFields ?? 'Choose a data type to put its fields in the text.',
        ),
      );
      return;
    }
    const chips = element('div', 'stdtext-chips');
    for (const field of placeholders) {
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
      chips,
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
    panel.replaceChildren(unknown, fields, expressionPanel(), blank, selectedPanel());
    renderFields();
    renderUnknown();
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

  /** What can be changed of the value selected in the text: its format. Hidden while none is selected. */
  function selectedPanel(): HTMLElement {
    const box = element('div', 'stdtext-blank stdtext-selected');
    box.dataset.testid = 'text-selected-placeholder';
    box.hidden = true;
    const title = element('span', 'ep-label', labels.selected ?? 'Selected value');
    const id = element('code', 'stdtext-tag');
    const formatId = `stdtext-format-${Math.random().toString(36).slice(2, 8)}`;
    const formatLabel = element(
      'label',
      'form-hint',
      labels.formatHint ?? labels.format ?? 'Format',
    );
    formatLabel.htmlFor = formatId;
    const format = element('select', 'ep-select ep-select-sm');
    format.id = formatId;
    format.dataset.placeholderFormat = '';
    for (const value of [
      '',
      'date',
      'date-time',
      'number',
      'boolean',
      'uppercase',
      'lowercase',
      'capitalized',
    ]) {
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
      const option = element('option', '', names[value]);
      option.value = value;
      format.append(option);
    }
    const pattern = element('input', 'ep-input ep-input-sm');
    pattern.type = 'text';
    pattern.maxLength = 50;
    pattern.dataset.placeholderPattern = '';
    pattern.setAttribute('aria-label', labels.formatHint ?? 'Date pattern or number picture');
    const label = element('input', 'ep-input ep-input-sm');
    label.type = 'text';
    label.maxLength = 200;
    label.setAttribute('aria-label', labels.expressionLabel ?? 'What it is called');
    label.dataset.selectedLabel = '';
    const expression = element('input', 'ep-input ep-input-sm');
    expression.type = 'text';
    expression.maxLength = 2000;
    expression.setAttribute('aria-label', labels.expressionText ?? 'Expression');
    expression.dataset.selectedExpression = '';
    const optional = element('input', 'ep-checkbox');
    optional.type = 'checkbox';
    optional.dataset.selectedOptional = '';
    const optionalLabel = element('label', 'ep-checkbox-label');
    optionalLabel.append(optional, ' ', labels.expressionOptional ?? 'May give nothing');
    let selectedId: string | null = null;
    const apply = () => {
      if (selectedId === null || !label.value.trim() || !expression.value.trim()) return;
      const type =
        format.value as import('./prosemirror/textContentSchema.js').PlaceholderFormat['type'];
      pattern.hidden = !['date', 'date-time', 'number'].includes(type);
      wordings[shown]?.input.updatePlaceholder(selectedId, {
        label: label.value.trim(),
        expression: expression.value.trim(),
        optional: optional.checked,
        format: type
          ? {
              type,
              ...(!pattern.hidden && pattern.value.trim() ? { pattern: pattern.value.trim() } : {}),
            }
          : null,
      });
    };
    for (const input of [format, pattern, label, expression, optional]) {
      input.addEventListener('change', apply);
      input.addEventListener('keydown', (event) => {
        if ((event as KeyboardEvent).key === 'Enter') {
          event.preventDefault();
          apply();
        }
      });
    }
    box.append(title, id, label, expression, optionalLabel, formatLabel, format, pattern);
    editors.addEventListener('placeholder-select', (event) => {
      const attrs = (event as CustomEvent<{ attrs: Record<string, any> | null }>).detail.attrs;
      box.hidden = !attrs || kindOf(attrs) !== 'expression';
      selectedId = attrs && !box.hidden ? String(attrs.id ?? '') : null;
      if (!attrs || selectedId === null) return;
      id.textContent = selectedId;
      label.value = attrs.label ?? '';
      expression.value = attrs.expression ?? '';
      optional.checked = attrs.optional === true;
      format.value = attrs.format?.type ?? '';
      pattern.value = attrs.format?.pattern ?? '';
      pattern.hidden = !['date', 'date-time', 'number'].includes(format.value);
    });
    return box;
  }

  for (const alternative of options.alternatives) add(alternative.language, alternative.content);
  if (wordings.length === 0) add('nl', EMPTY_DOC);
  render();

  return {
    getAlternatives,
    setPlaceholders: (next) => {
      placeholders = next;
      renderFields();
      renderUnknown();
    },
    addLanguage,
    removeLanguage,
    destroy: () => {
      container.replaceChildren();
      panel?.replaceChildren();
    },
  };
}

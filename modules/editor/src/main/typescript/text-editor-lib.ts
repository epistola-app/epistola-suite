// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * @module @epistola/editor/text-editor
 *
 * The wording of a standard text, with language tabs, an on-demand insertion picker and settings
 * for the selected placeholder (ADR 0059). A text defines each placeholder once, for every wording:
 * a value reads one of the text's roles with a JSONata expression, which the picker writes from a
 * field of that role's data type and authors can edit under Advanced; a blank is filled in by the
 * letter writer. Inside the editor each chip carries its placeholder's definition, so it can show
 * it; on the way out the wording keeps only each placeholder's id.
 *
 * Public API:
 *   mountTextEditor(options) → TextEditorInstance
 *   mountRoleList(options) → RoleListInstance
 */

import './schema-editor/sections/EpistolaRichTextInput.js';
import type {
  EpistolaRichTextInput,
  PlaceholderAttrs,
  PlaceholderField,
} from './schema-editor/sections/EpistolaRichTextInput.js';
import { placeholderId, type PlaceholderFormat } from './prosemirror/textContentSchema.js';
import type { JsonValue } from './schema-editor/types.js';

/** The attribute that names a wording's language (`TextFields.LOCALE`). */
export const LOCALE = 'system.locale';

/**
 * One wording of a text: the attributes that pick it (its language as `system.locale`, BCP 47) and
 * its content, a text-content-v1 document.
 */
export interface TextAlternative {
  attributes: Record<string, string>;
  content: JsonValue | null;
}

/** One placeholder of a text: a value (a role and an expression over it) or a blank (neither). */
export interface TextPlaceholder {
  id: string;
  label: string;
  expression?: string | null;
  format?: PlaceholderFormat | null;
  optional?: boolean | null;
  role?: string | null;
}

/** An object a text's values are read from: what a person calls it, and its data type. */
export interface TextRole {
  label: string;
  type: { $ref: string };
}

/** What a text says, as the editor gives it to be saved. */
export interface TextWording {
  alternatives: TextAlternative[];
  placeholders: TextPlaceholder[];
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
  /** Above the fields of the roles' data types. */
  fieldsHint?: string;
  /** In their place when the text has no role, or its roles' data types no simple field. */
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
  /** The heading of a role's data values: `{0}` is the role's label. */
  dataValueFrom?: string;
  /** The choice of role an expression reads. */
  role?: string;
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
  /** Its wording, as stored. */
  alternatives: TextAlternative[];
  /** Its placeholders, as stored. */
  placeholders?: TextPlaceholder[];
  /** Its roles, by name. */
  roles?: Record<string, TextRole>;
  /** The fields of a data type (by reference) a value may name. */
  fieldsOf?: (type: string) => PlaceholderField[];
  /** The languages offered to add, as tags (`nl`, `en`); any other is typed. */
  languages?: string[];
  /** The viewer's language, in which languages are named. */
  locale?: string;
  readOnly?: boolean;
  labels?: TextEditorLabels;
  /** Asks before a wording with text is removed; the browser's own question by default. */
  confirm?: (message: string) => boolean;
  onChange?: (wording: TextWording) => void;
  /** Opens the page settings when a text has no fields to pick. */
  onConfigureData?: () => void;
}

export interface TextEditorInstance {
  /** Its wording as it is now, in tab order, each placeholder by id only. */
  getAlternatives(): TextAlternative[];
  /** The placeholders its wording names, in the order they first appear. */
  getPlaceholders(): TextPlaceholder[];
  /** The roles a value may read, when they change. */
  setRoles(roles: Record<string, TextRole>): void;
  /** The roles a placeholder reads: these cannot be removed. */
  rolesInUse(): Set<string>;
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

/** The language that picks [alternative]. */
export function languageOf(alternative: Pick<TextAlternative, 'attributes'>): string {
  return alternative.attributes[LOCALE] ?? '';
}

/** [alternative]'s attributes other than its language, as `key=value`, for its tab. */
function otherAttributes(alternative: Pick<TextAlternative, 'attributes'>): string {
  return Object.entries(alternative.attributes)
    .filter(([key]) => key !== LOCALE)
    .map(([key, value]) => `${key}=${value}`)
    .join(', ');
}

type Json = Record<string, unknown>;

/** [content] with each placeholder's definition from [defined] on its chip, for the editor. */
export function withDefinitions(
  content: unknown,
  defined: ReadonlyMap<string, TextPlaceholder>,
): unknown {
  if (Array.isArray(content)) return content.map((node) => withDefinitions(node, defined));
  if (!content || typeof content !== 'object') return content;
  const node = content as Json;
  if (node.type === 'field') {
    const id = String((node.attrs as Json | undefined)?.id ?? '');
    const placeholder = defined.get(id);
    return { ...node, attrs: { ...placeholder, id, label: placeholder?.label ?? id } };
  }
  return Object.fromEntries(
    Object.entries(node).map(([key, value]) => [
      key,
      key === 'content' ? withDefinitions(value, defined) : value,
    ]),
  );
}

/** [content] as it is saved: each placeholder by its id only. */
export function withIdsOnly(content: unknown): unknown {
  if (Array.isArray(content)) return content.map(withIdsOnly);
  if (!content || typeof content !== 'object') return content;
  const node = content as Json;
  if (node.type === 'field')
    return { ...node, attrs: { id: (node.attrs as Json | undefined)?.id ?? null } };
  return Object.fromEntries(
    Object.entries(node).map(([key, value]) => [
      key,
      key === 'content' ? withIdsOnly(value) : value,
    ]),
  );
}

/** Each placeholder chip of [content], with what it carries, in document order. */
function chipsIn(content: unknown, out: Json[] = []): Json[] {
  if (Array.isArray(content)) content.forEach((node) => chipsIn(node, out));
  else if (content && typeof content === 'object') {
    const node = content as Json;
    if (node.type === 'field' && node.attrs) out.push(node.attrs as Json);
    chipsIn(node.content, out);
  }
  return out;
}

/** What [attrs], a chip's attributes, define, with nothing empty in it. */
function definitionOf(attrs: Json): TextPlaceholder {
  const placeholder: TextPlaceholder = {
    id: String(attrs.id),
    label: String(attrs.label ?? attrs.id),
  };
  if (typeof attrs.expression === 'string' && attrs.expression)
    placeholder.expression = attrs.expression;
  if (typeof attrs.role === 'string' && attrs.role) placeholder.role = attrs.role;
  if (attrs.format && typeof attrs.format === 'object')
    placeholder.format = attrs.format as PlaceholderFormat;
  if (attrs.optional === true) placeholder.optional = true;
  return placeholder;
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
  let roles: Record<string, TextRole> = options.roles ?? {};
  const fieldsOf = options.fieldsOf ?? (() => []);
  // Each placeholder once, for every wording: what its chips show and what is saved.
  const defined = new Map<string, TextPlaceholder>(
    (options.placeholders ?? []).map((p) => [p.id, p]),
  );
  let expressionChoice: HTMLDetailsElement | null = null;
  let renderRoleChoices = () => {};
  const wordings: Array<{
    attributes: Record<string, string>;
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
    options.onChange?.({ alternatives: getAlternatives(), placeholders: getPlaceholders() });
  };

  function getAlternatives(): TextAlternative[] {
    return wordings.map(({ attributes, content }) => ({
      attributes,
      content: withIdsOnly(content) as JsonValue | null,
    }));
  }

  function getPlaceholders(): TextPlaceholder[] {
    const ids = new Set(
      wordings.flatMap(({ content }) => chipsIn(content).map((attrs) => String(attrs.id))),
    );
    return [...ids]
      .map((id) => defined.get(id))
      .filter((p): p is TextPlaceholder => p !== undefined);
  }

  /** Changes placeholder [id] in every wording: the text defines it once. */
  function redefine(id: string, attrs: PlaceholderAttrs): void {
    const before = defined.get(id);
    if (!before) return;
    defined.set(id, definitionOf({ ...before, ...attrs, id } as Json));
    for (const wording of wordings) wording.input.updatePlaceholder(id, attrs);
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
        const language = languageOf(wording);
        tab.dataset.language = language;
        tab.tabIndex = index === shown ? 0 : -1;
        tab.id = `${prefix}-tab-${index}`;
        tab.setAttribute('aria-controls', `${prefix}-wording-${index}`);
        const name = nameOf(language);
        tab.append(name);
        if (name !== language) {
          tab.append(' ', element('span', 'stdtext-tag', language));
        }
        const others = otherAttributes(wording);
        if (others) tab.append(' ', element('span', 'stdtext-tag', others));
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
        current ? nameOf(languageOf(current)) : '',
      );
    }
    if (addChoice) {
      const taken = new Set(
        wordings.filter((w) => !otherAttributes(w)).map((w) => languageOf(w).toLowerCase()),
      );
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

  function add(attributes: Record<string, string>, content: JsonValue | null): void {
    const input = document.createElement('epistola-rich-text-input') as EpistolaRichTextInput;
    const language = attributes[LOCALE] ?? '';
    const shownContent = withDefinitions(content, defined) as JsonValue | null;
    input.mode = 'text-content';
    input.value = shownContent;
    input.readOnly = readOnly;
    input.dataset.language = language;
    input.lang = language;
    const wording = { attributes, content: shownContent, input };
    input.addEventListener('rich-text-change', (event) => {
      wording.content = (event as CustomEvent<{ value: JsonValue }>).detail.value;
      // A chip inserted, or pasted from another text, defines its placeholder; one already defined keeps its definition.
      for (const attrs of chipsIn(wording.content)) {
        const id = String(attrs.id);
        if (!defined.has(id)) defined.set(id, definitionOf(attrs));
      }
      changed();
    });
    wordings.push(wording);
    editors.append(input);
  }

  function addLanguage(language: string): boolean {
    const tag = language.trim();
    const taken = wordings.some(
      (w) => !otherAttributes(w) && languageOf(w).toLowerCase() === tag.toLowerCase(),
    );
    if (!LANGUAGE_PATTERN.test(tag) || tag.length > 35 || taken) return false;
    add({ [LOCALE]: tag }, EMPTY_DOC);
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
      ).replace('{0}', nameOf(languageOf(current)));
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
    // Unique across the text: every wording shares its placeholders.
    const id = attrs.id ?? placeholderId(attrs.label ?? '', new Set(defined.keys()));
    if (wordings[shown]?.input.insertPlaceholder({ ...attrs, id })) closeInsertion();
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
    if (Object.keys(roles).length) search.focus();
  });

  function renderFields(): void {
    const named = Object.entries(roles);
    if (named.length === 0) {
      search.hidden = true;
      fields.replaceChildren(
        element(
          'p',
          'form-hint',
          labels.noFields ?? 'Add a role in Text settings to put its data in the text.',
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
    const query = search.value.trim().toLocaleLowerCase(locale);
    const groups: HTMLElement[] = [];
    for (const [name, role] of named) {
      const chips = element('div', 'stdtext-chips');
      for (const field of fieldsOf(role.type.$ref).filter((field) =>
        `${field.label} ${field.path}`.toLocaleLowerCase(locale).includes(query),
      )) {
        const chip = element('button', 'ep-field-chip stdtext-chip', field.label || field.path);
        chip.type = 'button';
        chip.title = field.path;
        chip.dataset.path = field.path;
        chip.dataset.role = name;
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
            id: placeholderId(
              named.length > 1 ? `${name} ${field.path}` : field.path,
              new Set(defined.keys()),
            ),
            role: name,
            expression: field.path,
            label: field.label,
            optional: field.required !== true,
            format: type ? { type } : null,
          });
        });
        chips.append(chip);
      }
      if (!chips.childElementCount) continue;
      const group = element('div', 'stdtext-role-fields');
      group.dataset.role = name;
      group.append(
        element(
          'span',
          'ep-label',
          (labels.dataValueFrom ?? 'From {0}').replace('{0}', role.label),
        ),
        chips,
      );
      groups.push(group);
    }
    fields.replaceChildren(
      element(
        'p',
        'form-hint',
        labels.fieldsHint ?? 'Click one to put it where the cursor is in the text.',
      ),
      ...(groups.length
        ? groups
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
    choices.append(
      element('span', 'ep-label', labels.dataValue ?? 'Data value'),
      search,
      fields,
      blank,
    );
    const advanced = element('details', 'stdtext-advanced');
    expressionChoice = advanced;
    advanced.hidden = Object.keys(roles).length === 0;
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
    const role = element('select', 'ep-select ep-select-sm');
    role.setAttribute('aria-label', labels.role ?? 'Read from');
    role.dataset.expressionRole = '';
    const renderExpressionRoles = () => {
      const kept = role.value;
      role.replaceChildren(
        ...Object.entries(roles).map(([name, r]) => {
          const option = element('option', '', r.label);
          option.value = name;
          return option;
        }),
      );
      if (kept && kept in roles) role.value = kept;
      // One role needs no choice.
      role.hidden = Object.keys(roles).length <= 1;
    };
    renderExpressionRoles();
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
      if (!role.value) return;
      insert({
        label: label.value.trim(),
        role: role.value,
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
    box.append(label, role, text, optionalLabel, button);
    const before = renderRoleChoices;
    renderRoleChoices = () => {
      before();
      renderExpressionRoles();
    };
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
    const role = element('select', 'ep-select');
    role.dataset.selectedRole = '';
    const renderSelectedRoles = (current: string | null) => {
      role.replaceChildren(
        ...Object.entries(roles).map(([name, r]) => {
          const option = element('option', '', r.label);
          option.value = name;
          return option;
        }),
      );
      // A role since removed stays shown, so the choice says what it reads now.
      if (current && !(current in roles)) {
        const gone = element('option', '', current);
        gone.value = current;
        role.append(gone);
      }
      if (current) role.value = current;
    };
    const patternLabel = control(labels.formatHint ?? 'Date or number pattern (optional)', pattern);
    const optional = element('input', 'ep-checkbox');
    optional.type = 'checkbox';
    optional.dataset.selectedOptional = '';
    const optionalLabel = element('label', 'ep-checkbox-label');
    optionalLabel.append(optional, ' ', labels.expressionOptional ?? 'May be empty');
    const computedSettings = element('div', 'stdtext-computed-settings');
    computedSettings.append(
      control(labels.role ?? 'Read from', role),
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
      redefine(selectedId, {
        label: label.value.trim(),
        ...(computed
          ? {
              role: role.value || null,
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
    for (const input of [format, pattern, label, expression, optional, role]) {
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
      let attrs = (event as CustomEvent<{ attrs: PlaceholderAttrs | null }>).detail.attrs;
      if (!attrs) {
        clearSelection();
        return;
      }
      if (attrs.id !== selectedId) advanced.open = false;
      selectedId = attrs.id ?? null;
      // What the text defines, not what the chip happened to carry.
      if (selectedId && defined.has(selectedId)) attrs = { ...attrs, ...defined.get(selectedId) };
      renderSelectedRoles(attrs.role ?? null);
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

  for (const alternative of options.alternatives) add(alternative.attributes, alternative.content);
  if (wordings.length === 0) add({ [LOCALE]: 'nl' }, EMPTY_DOC);
  render();

  return {
    getAlternatives,
    getPlaceholders,
    setRoles: (next) => {
      roles = next;
      if (expressionChoice) expressionChoice.hidden = Object.keys(roles).length === 0;
      renderRoleChoices();
      renderFields();
    },
    rolesInUse: () =>
      new Set(
        getPlaceholders()
          .map((p) => p.role)
          .filter((r): r is string => Boolean(r)),
      ),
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

/** A data type a role may name, as the page lists them. */
export interface RoleDataType {
  reference: string;
  name: string;
  /** The alias of the catalog it is in; null for the text's own. */
  alias?: string | null;
}

export interface RoleListLabels {
  /** The field for what a person calls the role. */
  label?: string;
  /** The field for its name, which a template's binding uses. */
  name?: string;
  /** The choice of its data type. */
  type?: string;
  add?: string;
  /** The button that removes a role: `{0}` is its label. */
  remove?: string;
  /** Why a role cannot be removed. */
  inUse?: string;
  /** When there is none yet. */
  empty?: string;
  /** What a new role is called until it is named. */
  newRole?: string;
}

export interface RoleListOptions {
  container: HTMLElement;
  roles: Record<string, TextRole>;
  dataTypes: RoleDataType[];
  readOnly?: boolean;
  labels?: RoleListLabels;
  /** The roles a placeholder reads, which cannot be removed. */
  inUse?: () => Set<string>;
  onChange?: (roles: Record<string, TextRole>) => void;
}

export interface RoleListInstance {
  getRoles(): Record<string, TextRole>;
  /** Redraws, as what is in use changed. */
  refresh(): void;
}

/** A role's name as a template binds it: `TextFields` ids, at most 50 characters. */
export const ROLE_NAME_PATTERN = /^[a-z0-9]+(-[a-z0-9]+)*$/;

/**
 * The roles of a text (ADR 0059): each a label, a name a template's field binds, and a data type.
 * A role a placeholder reads cannot be removed; its name is fixed once a placeholder reads it, so
 * templates that bind it keep working.
 */
export function mountRoleList(options: RoleListOptions): RoleListInstance {
  const { container, dataTypes, readOnly = false, labels = {} } = options;
  const rows: Array<{ name: string; label: string; type: string }> = Object.entries(
    options.roles,
  ).map(([name, role]) => ({
    name,
    label: role.label,
    type: role.type.$ref,
  }));
  const inUse = options.inUse ?? (() => new Set<string>());
  container.classList.add('stdtext-roles');

  const getRoles = (): Record<string, TextRole> =>
    Object.fromEntries(
      rows
        .filter((row) => row.name && row.type)
        .map((row) => [
          row.name,
          { label: row.label.trim() || row.name, type: { $ref: row.type } },
        ]),
    );
  const changed = () => options.onChange?.(getRoles());

  function render(): void {
    const used = inUse();
    const list = element('div', 'stdtext-role-rows');
    if (rows.length === 0)
      list.append(element('p', 'form-hint', labels.empty ?? 'No roles: the text has only blanks.'));
    rows.forEach((row, index) => {
      const line = element('div', 'stdtext-role-row');
      line.dataset.role = row.name;
      const label = element('input', 'ep-input ep-input-sm');
      label.type = 'text';
      label.maxLength = 200;
      label.value = row.label;
      label.readOnly = readOnly;
      label.setAttribute('aria-label', labels.label ?? 'Role');
      label.dataset.roleLabel = '';
      const name = element('input', 'ep-input ep-input-sm');
      name.type = 'text';
      name.maxLength = 50;
      name.value = row.name;
      name.pattern = ROLE_NAME_PATTERN.source;
      // Templates bind it by this name: fixed once a placeholder reads it.
      name.readOnly = readOnly || used.has(row.name);
      name.setAttribute('aria-label', labels.name ?? 'Name in templates');
      name.dataset.roleName = '';
      const type = element('select', 'ep-select ep-select-sm');
      type.disabled = readOnly;
      type.setAttribute('aria-label', labels.type ?? 'Data type');
      type.dataset.roleType = '';
      for (const dataType of dataTypes) {
        const option = element(
          'option',
          '',
          dataType.alias ? `${dataType.name} (${dataType.alias})` : dataType.name,
        );
        option.value = dataType.reference;
        type.append(option);
      }
      if (row.type && !dataTypes.some((d) => d.reference === row.type)) {
        const unlisted = element('option', '', row.type);
        unlisted.value = row.type;
        type.append(unlisted);
      }
      type.value = row.type;
      label.addEventListener('input', () => {
        row.label = label.value;
        changed();
      });
      name.addEventListener('change', () => {
        const next = name.value.trim();
        if (
          !ROLE_NAME_PATTERN.test(next) ||
          rows.some((other, i) => i !== index && other.name === next)
        ) {
          name.value = row.name;
          return;
        }
        row.name = next;
        line.dataset.role = next;
        changed();
      });
      type.addEventListener('change', () => {
        row.type = type.value;
        changed();
      });
      line.append(label, name, type);
      if (!readOnly) {
        const remove = element(
          'button',
          'ep-btn ep-btn-sm ep-btn-outline',
          (labels.remove ?? 'Remove {0}').replace('{0}', row.label || row.name),
        );
        remove.type = 'button';
        remove.dataset.testid = 'text-remove-role';
        if (used.has(row.name)) {
          remove.disabled = true;
          remove.title = labels.inUse ?? 'A placeholder reads this role: remove those first.';
        }
        remove.addEventListener('click', () => {
          rows.splice(index, 1);
          render();
          changed();
        });
        line.append(remove);
      }
      list.append(line);
    });
    const parts: HTMLElement[] = [list];
    if (!readOnly && dataTypes.length > 0) {
      const add = element('button', 'ep-btn ep-btn-sm ep-btn-outline', labels.add ?? 'Add a role');
      add.type = 'button';
      add.dataset.testid = 'text-add-role';
      add.addEventListener('click', () => {
        const label = labels.newRole ?? 'Role';
        const name = placeholderId(dataTypes[0]?.name ?? label, new Set(rows.map((r) => r.name)));
        rows.push({
          name,
          label: dataTypes[0]?.name ?? label,
          type: dataTypes[0]?.reference ?? '',
        });
        render();
        changed();
        container
          .querySelector<HTMLInputElement>('.stdtext-role-row:last-child [data-role-label]')
          ?.focus();
      });
      parts.push(add);
    }
    container.replaceChildren(...parts);
  }
  render();
  return { getRoles, refresh: render };
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

/**
 * The detail panel's controls for the keywords the visual model edits: what
 * each shows for the selected field and the update it sends.
 */

import { render } from 'lit';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { OfferableText, SchemaField, SchemaFieldUpdate, TextSource } from '../types.js';
import { offerTakes } from './FieldConstraints.js';
import {
  renderSchemaSection,
  type SchemaSectionCallbacks,
  type SchemaUiState,
} from './SchemaSection.js';

const onCommand = vi.fn();
const callbacks: SchemaSectionCallbacks = {
  onCommand,
  onToggleFieldExpand: vi.fn(),
  onSelectField: vi.fn(),
  onUndo: vi.fn(),
  onRedo: vi.fn(),
  onAddField: vi.fn(),
  onRequestFieldNameFocus: vi.fn(),
  onImport: vi.fn(),
  onToggleJson: vi.fn(),
};

function renderField(
  field: SchemaField,
  readOnly = false,
  more: Partial<SchemaUiState> = {},
): HTMLElement {
  const uiState: SchemaUiState = {
    fieldErrors: new Map(),
    canUndo: false,
    canRedo: false,
    selectedFieldId: field.id,
    readOnly,
    jsonPanelOpen: false,
    ...more,
  };
  const container = document.createElement('div');
  render(renderSchemaSection({ fields: [field] }, uiState, callbacks, new Set()), container);
  document.body.append(container);
  return container;
}

function control<T extends HTMLElement>(container: HTMLElement, testId: string): T {
  const element = container.querySelector<T>(`[data-testid="${testId}"]`);
  if (!element) throw new Error(`No control ${testId}`);
  return element;
}

function enter(element: HTMLInputElement | HTMLTextAreaElement, value: string): void {
  element.value = value;
  element.dispatchEvent(new Event('change', { bubbles: true }));
}

function tick(checkbox: HTMLInputElement, checked: boolean): void {
  checkbox.checked = checked;
  checkbox.dispatchEvent(new Event('change', { bubbles: true }));
}

function lastUpdate(): SchemaFieldUpdate {
  const command = onCommand.mock.calls.at(-1)?.[0] as { updates: SchemaFieldUpdate } | undefined;
  if (!command) throw new Error('No command sent');
  return command.updates;
}

const text: SchemaField = { id: 'code', name: 'code', type: 'string', required: false };

beforeEach(() => {
  vi.clearAllMocks();
  document.body.replaceChildren();
});

describe('title', () => {
  it('shows and edits the title of any field', () => {
    const container = renderField({ ...text, title: 'Case code' });
    const title = control<HTMLInputElement>(container, 'dc-title-input');

    expect(title.value).toBe('Case code');
    enter(title, 'Code');
    expect(lastUpdate()).toEqual({ title: 'Code' });
    enter(title, '');
    expect(lastUpdate()).toEqual({ title: undefined });
  });
});

describe('null', () => {
  it('lets a scalar field allow null', () => {
    const container = renderField({ ...text, type: 'date' });
    tick(control(container, 'dc-nullable-checkbox'), true);

    expect(lastUpdate()).toEqual({ nullable: true });
  });

  it('shows that a field allows null', () => {
    const container = renderField({ ...text, nullable: true });

    expect(control<HTMLInputElement>(container, 'dc-nullable-checkbox').checked).toBe(true);
  });

  it('is not offered on lists, objects and rich text', () => {
    for (const field of [
      { ...text, type: 'array', arrayItemType: 'string' },
      { ...text, type: 'object' },
      { ...text, type: 'richTextBlock' },
    ] as SchemaField[]) {
      const container = renderField(field);
      expect(
        container.querySelector('[data-testid="dc-nullable-checkbox"]'),
        field.type,
      ).toBeNull();
      document.body.replaceChildren();
    }
  });
});

describe('text rules', () => {
  it('edits the allowed values, one per line, without blanks or repeats', () => {
    const container = renderField({ ...text, enum: ['a', 'b'] });
    const allowed = control<HTMLTextAreaElement>(container, 'dc-enum-input');

    expect(allowed.value).toBe('a\nb');
    enter(allowed, 'upheld\n\n  partly upheld \nrejected\nupheld\n');
    expect(lastUpdate()).toEqual({ enum: ['upheld', 'partly upheld', 'rejected'] });
    enter(allowed, '  \n');
    expect(lastUpdate()).toEqual({ enum: undefined });
  });

  it('edits the pattern', () => {
    const container = renderField({ ...text, pattern: '^\\d+$' });
    const pattern = control<HTMLInputElement>(container, 'dc-pattern-input');

    expect(pattern.value).toBe('^\\d+$');
    enter(pattern, '^[A-Z]+$');
    expect(lastUpdate()).toEqual({ pattern: '^[A-Z]+$' });
    enter(pattern, '');
    expect(lastUpdate()).toEqual({ pattern: undefined });
  });

  it('marks a pattern that is not a regular expression, and keeps it', () => {
    const container = renderField({ ...text, pattern: '([' });
    const pattern = control<HTMLInputElement>(container, 'dc-pattern-input');
    const message = control<HTMLElement>(container, 'dc-pattern-error');

    expect(pattern.value).toBe('([');
    expect(pattern.classList.contains('dc-input-error')).toBe(true);
    expect(pattern.getAttribute('aria-describedby')).toBe(message.id);
    expect(message.textContent).toMatch(/^Not a valid regular expression: .+/);
  });

  it('marks Java-only syntax too, which other JSON Schema validators cannot read', () => {
    for (const javaOnly of ['(?i)abc', '(?>a)b', 'a++']) {
      const container = renderField({ ...text, pattern: javaOnly });

      expect(control(container, 'dc-pattern-error').textContent, javaOnly).toMatch(
        /^Not a valid regular expression: /,
      );
      container.remove();
    }
  });

  it('marks no pattern the server reads, Java-only escapes included', () => {
    for (const valid of ['^\\d{4}\\-\\d{2}$', '^\\p{Lu}+$', 'end\\Z', '(?<year>\\d{4})', '']) {
      const container = renderField({ ...text, pattern: valid || undefined });
      const pattern = control<HTMLInputElement>(container, 'dc-pattern-input');

      expect(pattern.classList.contains('dc-input-error'), valid).toBe(false);
      expect(container.querySelector('[data-testid="dc-pattern-error"]'), valid).toBeNull();
      container.remove();
    }
  });

  it('edits the minimum and maximum length', () => {
    const container = renderField({ ...text, minLength: 2 });
    const min = control<HTMLInputElement>(container, 'dc-min-length-input');

    expect(min.value).toBe('2');
    enter(control(container, 'dc-max-length-input'), '40');
    expect(lastUpdate()).toEqual({ maxLength: 40 });
    enter(min, '');
    expect(lastUpdate()).toEqual({ minLength: undefined });
  });

  it('offers UUID among the formats', () => {
    const container = renderField(text);
    const labels = [...control<HTMLSelectElement>(container, 'dc-format-select').options].map(
      (option) => option.textContent?.trim(),
    );

    expect(labels).toContain('UUID');
  });

  it('offers the allowed values as the default', () => {
    const container = renderField({ ...text, enum: ['upheld', 'rejected'], default: 'rejected' });
    const select = control<HTMLSelectElement>(container, 'dc-default-value-input');

    expect(select.tagName).toBe('SELECT');
    expect([...select.options].map((option) => option.textContent?.trim())).toEqual([
      'None',
      'upheld',
      'rejected',
    ]);
    expect(select.options[select.selectedIndex].textContent?.trim()).toBe('rejected');
    select.value = select.options[1].value;
    select.dispatchEvent(new Event('change', { bubbles: true }));
    expect(lastUpdate()).toEqual({ default: 'upheld' });
  });

  it('is not offered on other types', () => {
    const container = renderField({ ...text, type: 'integer' });

    expect(container.querySelector('[data-testid="dc-enum-input"]')).toBeNull();
    expect(container.querySelector('[data-testid="dc-pattern-input"]')).toBeNull();
  });
});

describe('lists and objects', () => {
  it('makes the items of a list unique', () => {
    const container = renderField({ ...text, type: 'array', arrayItemType: 'string' });
    tick(control(container, 'dc-unique-items-checkbox'), true);

    expect(lastUpdate()).toEqual({ uniqueItems: true });
    tick(control(container, 'dc-unique-items-checkbox'), false);
    expect(lastUpdate()).toEqual({ uniqueItems: undefined });
  });

  it('makes an object reject fields the contract does not name', () => {
    const container = renderField({ ...text, type: 'object', rejectUnknownFields: true });
    const checkbox = control<HTMLInputElement>(container, 'dc-reject-unknown-checkbox');

    expect(checkbox.checked).toBe(true);
    tick(checkbox, false);
    expect(lastUpdate()).toEqual({ rejectUnknownFields: undefined });
  });
});

describe('read-only', () => {
  it('disables every keyword control', () => {
    const container = renderField({ ...text, enum: ['a'] }, true);
    for (const testId of [
      'dc-title-input',
      'dc-nullable-checkbox',
      'dc-enum-input',
      'dc-pattern-input',
      'dc-min-length-input',
      'dc-max-length-input',
    ]) {
      expect(control<HTMLInputElement>(container, testId).disabled, testId).toBe(true);
    }
  });
});

describe("a rich-text field's offer, typed when the texts are not at hand", () => {
  const decision: SchemaField = {
    id: 'decision',
    name: 'decision',
    type: 'richTextFields',
    required: false,
    extraKeywords: { 'x-epistola-texts': { sources: [{ catalog: 'shared', tags: ['decision'] }] } },
  };

  it("edits a source's catalog, texts and tags, not as kept keywords", () => {
    const container = renderField(decision);

    expect(container.querySelector('[data-testid="dc-kept-keywords"]')).toBeNull();
    expect(control<HTMLInputElement>(container, 'dc-offers-texts').checked).toBe(true);

    const catalog = control<HTMLInputElement>(container, 'dc-offer-catalog');
    expect(catalog.value).toBe('shared');
    enter(catalog, '');
    expect(lastUpdate()).toEqual({ textOffer: { sources: [{ tags: ['decision'] }] } });

    const tags = control<HTMLInputElement>(container, 'dc-offered-tags');
    expect(tags.value).toBe('decision');
    enter(tags, 'decision, appeal ,decision');
    expect(lastUpdate()).toEqual({
      textOffer: { sources: [{ catalog: 'shared', tags: ['decision', 'appeal'] }] },
    });

    enter(control<HTMLInputElement>(container, 'dc-offered-texts'), 'upheld, rejected');
    expect(lastUpdate()).toEqual({
      textOffer: {
        sources: [{ catalog: 'shared', tags: ['decision'], texts: ['upheld', 'rejected'] }],
      },
    });
  });

  it('offers every text of this catalog when turned on, and none when turned off', () => {
    const plain: SchemaField = { ...decision, extraKeywords: {} };
    const container = renderField(plain);
    const offers = control<HTMLInputElement>(container, 'dc-offers-texts');
    expect(offers.checked).toBe(false);
    expect(container.querySelector('[data-testid="dc-offer-source"]')).toBeNull();
    tick(offers, true);
    expect(lastUpdate()).toEqual({ textOffer: { sources: [{}] } });

    tick(control<HTMLInputElement>(renderField(decision), 'dc-offers-texts'), false);
    expect(lastUpdate()).toEqual({ textOffer: null });
  });

  it('adds a source, and removes one while another is left', () => {
    const container = renderField(decision);
    expect(container.querySelector('[data-testid="dc-offer-remove-source"]')).toBeNull();

    control<HTMLButtonElement>(container, 'dc-offer-add-source').click();
    expect(lastUpdate()).toEqual({
      textOffer: { sources: [{ catalog: 'shared', tags: ['decision'] }, {}] },
    });

    const two: SchemaField = {
      ...decision,
      extraKeywords: { 'x-epistola-texts': { sources: [{ catalog: 'shared' }, { tags: ['t'] }] } },
    };
    const removes = renderField(two).querySelectorAll<HTMLButtonElement>(
      '[data-testid="dc-offer-remove-source"]',
    );
    expect(removes).toHaveLength(2);
    removes[0]!.click();
    expect(lastUpdate()).toEqual({ textOffer: { sources: [{ tags: ['t'] }] } });
  });

  it('only shows them when read-only', () => {
    const container = renderField(decision, true);

    for (const testId of [
      'dc-offers-texts',
      'dc-offer-catalog',
      'dc-offered-tags',
      'dc-offered-texts',
    ]) {
      expect(control<HTMLInputElement>(container, testId).disabled, testId).toBe(true);
    }
    expect(container.querySelector('[data-testid="dc-offer-add-source"]')).toBeNull();
  });
});

describe('which texts an offer takes', () => {
  const offer = {
    sources: [
      { catalog: 'legal', tags: ['appeal'] },
      { texts: ['own-one'] },
      { catalog: '*', texts: ['anywhere'] },
    ],
  };

  it('takes a text of a source of its catalog, by key or tag, and of a source for every catalog', () => {
    expect(offerTakes(offer, 'legal', 'x', ['appeal'])).toBe(true);
    expect(offerTakes(offer, 'legal', 'x', ['closing'])).toBe(false);
    expect(offerTakes(offer, null, 'own-one', [])).toBe(true);
    expect(offerTakes(offer, null, 'own-two', ['appeal'])).toBe(false);
    expect(offerTakes(offer, 'other', 'anywhere', [])).toBe(true);
  });

  it('takes every text of a source that names neither keys nor tags, and only of its catalog', () => {
    expect(offerTakes({ sources: [{}] }, null, 'any', [])).toBe(true);
    expect(offerTakes({ sources: [{}] }, 'legal', 'any', [])).toBe(false);
  });
});

describe("a rich-text field's offer, chosen from the texts of this catalog and those it depends on", () => {
  const texts: OfferableText[] = [
    {
      key: 'granted',
      catalog: null,
      name: 'Granted',
      tags: ['decision'],
      roles: [
        { name: 'case', label: 'The case', type: 'epistola:dataType/case', typeName: 'Case' },
      ],
      languages: ['en', 'nl'],
    },
    {
      key: 'refused',
      catalog: null,
      name: 'Refused',
      tags: ['decision', 'appeal'],
      roles: [
        { name: 'case', label: 'The case', type: 'epistola:dataType/case', typeName: 'Case' },
        {
          name: 'permit',
          label: 'The permit',
          type: 'epistola:dataType/permit',
          typeName: 'Permit',
        },
      ],
      languages: ['nl'],
    },
    {
      key: 'hearing',
      catalog: null,
      name: 'About the hearing',
      tags: [],
      roles: [],
      languages: ['en'],
    },
    {
      key: 'shared-note',
      catalog: 'shared',
      name: 'Shared note',
      tags: ['decision', 'shared-only'],
      roles: [],
      languages: ['nl'],
    },
  ];
  const textCatalogs = [
    { alias: null, name: 'Letters' },
    { alias: 'shared', name: 'Shared' },
  ];
  const field = (sources: TextSource[], roles?: Record<string, string>): SchemaField => ({
    id: 'decision',
    name: 'decision',
    type: 'richTextFields',
    required: false,
    extraKeywords: { 'x-epistola-texts': { sources, ...(roles ? { roles } : {}) } },
  });
  const state = {
    texts,
    textCatalogs,
    bindingCandidates: (fieldId: string) =>
      fieldId === 'decision'
        ? [
            { ref: 'epistola:dataType/case', binding: 'case' },
            { ref: 'epistola:dataType/case', binding: '$$.appeal.case' },
            { ref: 'epistola:dataType/person', binding: 'applicant' },
          ]
        : [],
  };
  const choose = (container: HTMLElement, testId: string, value: string) => {
    const select = control<HTMLSelectElement>(container, testId);
    select.value = value;
    select.dispatchEvent(new Event('change'));
  };
  const optionsOf = (container: HTMLElement, testId: string) =>
    [...control<HTMLSelectElement>(container, testId).options].map((o) => o.value);
  const listed = (container: HTMLElement) =>
    [...control<HTMLElement>(container, 'dc-offer-result').querySelectorAll<HTMLElement>('li')].map(
      (r) => r.dataset.text,
    );

  it('names this catalog, one it depends on, or every one, as its source', () => {
    const container = renderField(field([{ tags: ['decision'] }]), false, state);

    expect(optionsOf(container, 'dc-offer-catalog')).toEqual(['', 'shared', '*']);
    choose(container, 'dc-offer-catalog', 'shared');
    expect(lastUpdate()).toEqual({
      textOffer: { sources: [{ catalog: 'shared', tags: ['decision'] }] },
    });
  });

  it("offers the tags of the source's catalog not chosen yet, and adds the one chosen", () => {
    const container = renderField(field([{ tags: ['decision'] }]), false, state);

    expect(optionsOf(container, 'dc-offer-add-tag')).toEqual(['', 'appeal']);
    choose(container, 'dc-offer-add-tag', 'appeal');
    expect(lastUpdate()).toEqual({ textOffer: { sources: [{ tags: ['decision', 'appeal'] }] } });
  });

  it("adds a text of the source's catalog by its key", () => {
    const container = renderField(field([{ tags: ['decision'] }]), false, state);

    expect(optionsOf(container, 'dc-offer-add-text')).toEqual([
      '',
      'hearing',
      'granted',
      'refused',
    ]);
    choose(container, 'dc-offer-add-text', 'hearing');
    expect(lastUpdate()).toEqual({
      textOffer: { sources: [{ tags: ['decision'], texts: ['hearing'] }] },
    });
  });

  it('takes a chosen tag out again, and says a source with neither offers every text', () => {
    const container = renderField(field([{ tags: ['decision'] }]), false, state);

    container
      .querySelector<HTMLButtonElement>('[data-testid="dc-offered-tags"] .dc-offer-chip-remove')!
      .click();
    expect(lastUpdate()).toEqual({ textOffer: { sources: [{ tags: [] }] } });
    const every = renderField(field([{}]), false, state);
    expect(every.querySelector('[data-testid="dc-offer-every-text"]')).not.toBeNull();
    expect(listed(every)).toEqual(['hearing', 'granted', 'refused']);
  });

  it('lists what its sources take together, this catalog only when one names it', () => {
    expect(listed(renderField(field([{ catalog: 'shared' }]), false, state))).toEqual([
      'shared/shared-note',
    ]);
    expect(
      listed(renderField(field([{ catalog: '*', tags: ['decision'] }]), false, state)),
    ).toEqual(['granted', 'refused', 'shared/shared-note']);
    expect(
      listed(renderField(field([{ texts: ['hearing'] }, { catalog: 'shared' }]), false, state)),
    ).toEqual(['hearing', 'shared/shared-note']);
  });

  it('says which offered text reads a role the field does not bind', () => {
    const container = renderField(field([{ tags: ['decision'] }], { case: 'case' }), false, state);

    expect(listed(container)).toEqual(['granted', 'refused']);
    const unfit = (key: string) =>
      control<HTMLElement>(container, 'dc-offer-result')
        .querySelector(`li[data-text="${key}"]`)!
        .querySelector('[data-testid="dc-offer-unfit"]');
    // It reads the case, which the field binds.
    expect(unfit('granted')).toBeNull();
    expect(unfit('refused')!.textContent).toContain('The permit');
  });

  it('binds each role the offered texts read, suggesting the objects of its data type the field reaches', () => {
    const container = renderField(field([{ tags: ['decision'] }]), false, state);
    const rows = [...container.querySelectorAll<HTMLElement>('[data-testid="dc-offer-role-row"]')];
    expect(rows.map((r) => r.dataset.role)).toEqual(['case', 'permit']);
    expect(rows[0]!.textContent).toContain('The case');
    expect(
      [...rows[0]!.querySelectorAll('datalist option')].map((o) => o.getAttribute('value')),
    ).toEqual(['case', '$$.appeal.case']);
    // No object of the permit's data type: nothing to suggest.
    expect(rows[1]!.querySelector('[data-testid="dc-offer-role-suggestion"]')).toBeNull();

    rows[0]!.querySelector<HTMLButtonElement>('[data-testid="dc-offer-role-suggestion"]')!.click();
    expect(lastUpdate()).toEqual({
      textOffer: { sources: [{ tags: ['decision'] }], roles: { case: 'case' } },
    });
    enter(
      rows[1]!.querySelector<HTMLInputElement>('[data-testid="dc-offer-role"]')!,
      ' $$.permit ',
    );
    expect(lastUpdate()).toEqual({
      textOffer: { sources: [{ tags: ['decision'] }], roles: { permit: '$$.permit' } },
    });
  });

  it('keeps a binding when the sources change, and drops one emptied', () => {
    const container = renderField(
      field([{ tags: ['decision'] }], { case: 'case', gone: 'x' }),
      false,
      state,
    );
    // A binding no offered text reads stays listed, so it can be removed.
    const roles = [
      ...container.querySelectorAll<HTMLElement>('[data-testid="dc-offer-role-row"]'),
    ].map((r) => r.dataset.role);
    expect(roles).toEqual(['case', 'permit', 'gone']);

    choose(container, 'dc-offer-add-tag', 'appeal');
    expect(lastUpdate()).toEqual({
      textOffer: {
        sources: [{ tags: ['decision', 'appeal'] }],
        roles: { case: 'case', gone: 'x' },
      },
    });
    enter(
      container.querySelector<HTMLInputElement>('[data-testid="dc-offer-role"][data-role="gone"]')!,
      '',
    );
    expect(lastUpdate()).toEqual({
      textOffer: { sources: [{ tags: ['decision'] }], roles: { case: 'case' } },
    });
  });

  it('offers nothing to change when read-only', () => {
    const container = renderField(field([{ tags: ['decision'] }]), true, state);

    expect(container.querySelector('[data-testid="dc-offer-add-tag"]')).toBeNull();
    expect(container.querySelector('[data-testid="dc-offer-add-text"]')).toBeNull();
    expect(container.querySelector('.dc-offer-chip-remove')).toBeNull();
    expect(control<HTMLSelectElement>(container, 'dc-offer-catalog').disabled).toBe(true);
    expect(control<HTMLElement>(container, 'dc-offer-result').children).toHaveLength(2);
  });

  it('says where standard texts are on a plain rich-text field, while they are offered', () => {
    const plain: SchemaField = { id: 'b', name: 'b', type: 'richTextBlock', required: false };

    expect(
      renderField(plain, false, { textFields: true }).querySelector(
        '[data-testid="dc-texts-elsewhere"]',
      ),
    ).not.toBeNull();
    expect(renderField(plain).querySelector('[data-testid="dc-texts-elsewhere"]')).toBeNull();
  });
});

describe('the rich text with standard texts type', () => {
  function typeOptions(field: SchemaField, textFields: boolean): string[] {
    const uiState: SchemaUiState = {
      fieldErrors: new Map(),
      canUndo: false,
      canRedo: false,
      selectedFieldId: field.id,
      readOnly: false,
      jsonPanelOpen: false,
      textFields,
    };
    const container = document.createElement('div');
    render(renderSchemaSection({ fields: [field] }, uiState, callbacks, new Set()), container);
    return [...control<HTMLSelectElement>(container, 'dc-field-type-select').options].map(
      (o) => o.value,
    );
  }

  it('is offered only while standard texts are, or to a field already of that type', () => {
    expect(typeOptions(text, false)).not.toContain('richTextFields');
    expect(typeOptions(text, true)).toContain('richTextFields');
    expect(
      typeOptions({ id: 'd', name: 'd', type: 'richTextFields', required: false }, false),
    ).toContain('richTextFields');
  });
});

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
import type { OfferableText, SchemaField, SchemaFieldUpdate } from '../types.js';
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

describe("a rich-text field's offer, typed when the catalog's texts are not at hand", () => {
  const decision: SchemaField = {
    id: 'decision',
    name: 'decision',
    type: 'richTextFields',
    required: false,
    extraKeywords: { 'x-epistola-texts': { tags: ['decision'], from: ['shared'] } },
  };

  it('edits the tags and catalogs of the texts it offers, not as kept keywords', () => {
    const container = renderField(decision);

    expect(container.querySelector('[data-testid="dc-kept-keywords"]')).toBeNull();
    expect(container.querySelector('[data-testid="dc-text-values"]')).toBeNull();
    expect(control<HTMLInputElement>(container, 'dc-offers-texts').checked).toBe(true);

    const tags = control<HTMLInputElement>(container, 'dc-offered-tags');
    expect(tags.value).toBe('decision');
    enter(tags, 'decision, appeal ,decision');
    expect(lastUpdate()).toEqual({
      textOffer: { tags: ['decision', 'appeal'], from: ['shared'] },
    });

    const from = control<HTMLInputElement>(container, 'dc-offer-from');
    expect(from.value).toBe('shared');
    enter(from, 'shared, other');
    expect(lastUpdate()).toEqual({
      textOffer: { tags: ['decision'], from: ['shared', 'other'] },
    });
  });

  it('offers texts, every one for no tags, or none, by its checkbox', () => {
    const plain: SchemaField = { ...decision, extraKeywords: {} };
    const container = renderField(plain);
    const offers = control<HTMLInputElement>(container, 'dc-offers-texts');
    expect(offers.checked).toBe(false);
    expect(container.querySelector('[data-testid="dc-offered-tags"]')).toBeNull();
    tick(offers, true);
    expect(lastUpdate()).toEqual({ textOffer: { tags: [], from: [] } });

    tick(control<HTMLInputElement>(renderField(decision), 'dc-offers-texts'), false);
    expect(lastUpdate()).toEqual({ textOffer: null });
  });

  it('only shows them when read-only', () => {
    const container = renderField(decision, true);

    expect(control<HTMLInputElement>(container, 'dc-offers-texts').disabled).toBe(true);
    expect(control<HTMLInputElement>(container, 'dc-offered-tags').disabled).toBe(true);
    expect(control<HTMLInputElement>(container, 'dc-offer-from').disabled).toBe(true);
  });
});

describe("a rich-text field's offer, chosen from the catalog's texts", () => {
  const texts: OfferableText[] = [
    {
      key: 'granted',
      name: 'Granted',
      tags: ['decision'],
      dataType: 'epistola:dataType/case',
      dataTypeName: 'Case',
      languages: ['en', 'nl'],
    },
    {
      key: 'refused',
      name: 'Refused',
      tags: ['decision', 'appeal'],
      dataType: 'epistola:dataType/permit',
      dataTypeName: 'Permit',
      languages: ['nl'],
    },
    {
      key: 'hearing',
      name: 'About the hearing',
      tags: [],
      dataType: null,
      dataTypeName: null,
      languages: ['en'],
    },
  ];
  const field = (offer: { tags?: string[]; from?: string[] }): SchemaField => ({
    id: 'decision',
    name: 'decision',
    type: 'richTextFields',
    required: false,
    extraKeywords: { 'x-epistola-texts': offer },
  });
  const state = { texts, dataTypeRefs: ['epistola:dataType/case'] };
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

  it('offers the tags not chosen yet, and adds the one chosen', () => {
    const container = renderField(field({ tags: ['decision'] }), false, state);

    expect(optionsOf(container, 'dc-offer-add-tag')).toEqual(['', 'appeal']);
    choose(container, 'dc-offer-add-tag', 'appeal');
    expect(lastUpdate()).toEqual({ textOffer: { tags: ['decision', 'appeal'], from: [] } });
  });

  it('takes a chosen tag out again, which offers every text', () => {
    const container = renderField(field({ tags: ['decision'], from: ['shared'] }), false, state);

    container
      .querySelector<HTMLButtonElement>('[data-testid="dc-offered-tags"] .dc-offer-chip-remove')!
      .click();
    expect(lastUpdate()).toEqual({ textOffer: { tags: [], from: ['shared'] } });
    expect(listed(renderField(field({}), false, state))).toEqual(['hearing', 'granted', 'refused']);
  });

  it('lists what the field then offers of this catalog, and says which text the contract has no field for', () => {
    const container = renderField(field({ tags: ['decision'] }), false, state);

    expect(listed(container)).toEqual(['granted', 'refused']);
    const unfit = (key: string) =>
      control<HTMLElement>(container, 'dc-offer-result')
        .querySelector(`li[data-text="${key}"]`)!
        .querySelector('[data-testid="dc-offer-unfit"]');
    // Written against Case, which the contract has a field of.
    expect(unfit('granted')).toBeNull();
    expect(unfit('refused')!.textContent).toContain('Permit');
  });

  it('offers nothing to change when read-only', () => {
    const container = renderField(field({ tags: ['decision'] }), true, state);

    expect(container.querySelector('[data-testid="dc-offer-add-tag"]')).toBeNull();
    expect(container.querySelector('.dc-offer-chip-remove')).toBeNull();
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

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
import type { SchemaField, SchemaFieldUpdate } from '../types.js';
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

function renderField(field: SchemaField, readOnly = false): HTMLElement {
  const uiState: SchemaUiState = {
    fieldErrors: new Map(),
    canUndo: false,
    canRedo: false,
    selectedFieldId: field.id,
    readOnly,
    jsonPanelOpen: false,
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

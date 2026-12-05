// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

/**
 * The example editor offers what a field's keywords allow: a choice for
 * allowed values, null where the type allows it, and the rules a value must
 * meet that the browser does not check itself.
 */

import { describe, expect, it } from 'vitest';
import { render } from 'lit';
import { renderExampleForm } from './ExampleForm.js';
import type { JsonObject, JsonSchema, JsonValue } from '../types.js';

type Change = [string, JsonValue | undefined];

function renderForm(properties: Record<string, unknown>, data: JsonObject, extra = {}) {
  const changes: Change[] = [];
  const schema = { type: 'object', properties, ...extra } as unknown as JsonSchema;
  const container = document.createElement('div');
  render(
    renderExampleForm(schema, data, (path, value) => changes.push([path, value])),
    container,
  );
  return { container, changes };
}

function choose(select: HTMLSelectElement, label: string): void {
  const option = [...select.options].find((o) => o.textContent?.trim() === label);
  if (!option) throw new Error(`No option "${label}"`);
  select.value = option.value;
  select.dispatchEvent(new Event('change'));
}

/** Read through `selectedIndex`: happy-dom serves a stale `selectedOptions` after a change. */
function selectedLabel(select: HTMLSelectElement): string | undefined {
  return select.options[select.selectedIndex]?.textContent?.trim();
}

function optionLabels(select: HTMLSelectElement): string[] {
  return [...select.options].map((o) => o.textContent?.trim() ?? '');
}

describe('allowed values', () => {
  const decision = { type: 'string', enum: ['upheld', 'partly upheld', 'rejected'] };

  it('offers the allowed values as a choice', () => {
    const { container } = renderForm({ decision }, {});
    const select = container.querySelector<HTMLSelectElement>('select#dc-field-decision')!;

    expect(optionLabels(select)).toEqual(['—', 'upheld', 'partly upheld', 'rejected']);
    expect(selectedLabel(select)).toBe('—');
  });

  it('stores the chosen value', () => {
    const { container, changes } = renderForm({ decision }, {});
    choose(container.querySelector<HTMLSelectElement>('#dc-field-decision')!, 'partly upheld');

    expect(changes).toEqual([['decision', 'partly upheld']]);
  });

  it('stores numbers as numbers', () => {
    const level = { type: 'integer', enum: [1, 2, 3] };
    const { container, changes } = renderForm({ level }, { level: 1 });
    choose(container.querySelector<HTMLSelectElement>('#dc-field-level')!, '3');

    expect(changes).toEqual([['level', 3]]);
  });

  it('shows a stored value that is not allowed, instead of hiding it', () => {
    const { container } = renderForm({ decision }, { decision: 'denied' });
    const select = container.querySelector<HTMLSelectElement>('#dc-field-decision')!;

    expect(selectedLabel(select)).toBe('denied (not allowed)');
  });

  it('leaves an optional field out when no value is chosen', () => {
    const { container, changes } = renderForm({ decision }, { decision: 'upheld' });
    choose(container.querySelector<HTMLSelectElement>('#dc-field-decision')!, '—');

    expect(changes).toEqual([['decision', undefined]]);
  });

  it('stores no value for a required field when no value is chosen, so it shows as missing', () => {
    const level = { type: 'integer', enum: [1, 2, 3] };
    const { container, changes } = renderForm({ level }, { level: 2 }, { required: ['level'] });
    choose(container.querySelector<HTMLSelectElement>('#dc-field-level')!, '—');

    expect(changes).toEqual([['level', null]]);
  });

  it('follows the data when it changes after the author has chosen', () => {
    const container = document.createElement('div');
    const schema = { type: 'object', properties: { decision } } as unknown as JsonSchema;
    const draw = (data: JsonObject) =>
      render(
        renderExampleForm(schema, data, () => {}),
        container,
      );

    draw({ decision: 'upheld' });
    choose(container.querySelector<HTMLSelectElement>('#dc-field-decision')!, 'rejected');
    draw({ decision: 'partly upheld' });
    const select = container.querySelector<HTMLSelectElement>('#dc-field-decision')!;
    expect(selectedLabel(select)).toBe('partly upheld');

    draw({});
    expect(selectedLabel(select)).toBe('—');
  });

  it('offers a fixed value as the only choice', () => {
    const { container } = renderForm({ version: { type: 'string', const: 'v2' } }, {});

    expect(optionLabels(container.querySelector<HTMLSelectElement>('#dc-field-version')!)).toEqual([
      '—',
      'v2',
    ]);
  });

  it('offers the allowed values for every item of a list, and starts a new item on the first', () => {
    const tags = { type: 'array', items: { type: 'string', enum: ['red', 'green'] } };
    const { container, changes } = renderForm({ tags }, { tags: ['green'] });

    const item = container.querySelector<HTMLSelectElement>('select[aria-label="tags[0]"]')!;
    expect(selectedLabel(item)).toBe('green');
    choose(item, 'red');
    container.querySelector<HTMLButtonElement>('.dc-array-add-btn')!.click();

    expect(changes).toEqual([
      ['tags', ['red']],
      ['tags', ['green', 'red']],
    ]);
  });
});

describe('null', () => {
  const note = { type: ['string', 'null'] };

  it('offers null where the type allows it', () => {
    const { container, changes } = renderForm({ note }, { note: 'Hello' });
    const toggle = container.querySelector<HTMLInputElement>('[data-null-toggle="note"]')!;

    toggle.checked = true;
    toggle.dispatchEvent(new Event('change'));

    expect(changes).toEqual([['note', null]]);
  });

  it('shows a null value as null, with the input disabled', () => {
    const { container } = renderForm({ note }, { note: null });

    expect(container.querySelector<HTMLInputElement>('[data-null-toggle="note"]')!.checked).toBe(
      true,
    );
    expect(container.querySelector<HTMLInputElement>('#dc-field-note')!.disabled).toBe(true);
  });

  it('leaves the field out when null is switched off', () => {
    const { container, changes } = renderForm({ note }, { note: null });
    const toggle = container.querySelector<HTMLInputElement>('[data-null-toggle="note"]')!;

    toggle.checked = false;
    toggle.dispatchEvent(new Event('change'));

    expect(changes).toEqual([['note', undefined]]);
  });

  it('offers null for allowed values that list it', () => {
    const answer = { type: ['string', 'null'], enum: ['yes', 'no', null] };
    const { container } = renderForm({ answer }, {});

    expect(optionLabels(container.querySelector<HTMLSelectElement>('#dc-field-answer')!)).toEqual([
      '—',
      'yes',
      'no',
    ]);
    expect(container.querySelector('[data-null-toggle="answer"]')).not.toBeNull();
  });

  it('does not offer null where the type does not allow it', () => {
    const { container } = renderForm({ note: { type: 'string' } }, {});

    expect(container.querySelector('[data-null-toggle="note"]')).toBeNull();
  });
});

describe('rules shown with the field', () => {
  it('shows the pattern a value must match, which the backend checks on save', () => {
    const { container } = renderForm({ code: { type: 'string', pattern: '^[A-Z]{2}-\\d+$' } }, {});

    expect(container.querySelector('[data-field-rules="code"]')?.textContent).toContain(
      'Must match ^[A-Z]{2}-\\d+$',
    );
  });

  it('shows the title and description as the label hint', () => {
    const { container } = renderForm(
      { caseReference: { type: 'string', title: 'Case reference', description: 'As quoted' } },
      {},
    );

    expect(
      container.querySelector('label[for="dc-field-caseReference"]')?.getAttribute('title'),
    ).toBe('Case reference — As quoted');
  });
});

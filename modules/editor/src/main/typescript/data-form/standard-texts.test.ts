// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only
// @vitest-environment happy-dom

/**
 * A rich-text field on the interactive form (ADR 0059, docs/standard-texts.md): edited as rich text,
 * what it offers asked once through the page, by the field's place in the data, and a chosen text
 * put in the field's value as its wording, each value showing what the data gives; no choice when
 * the page offers none or the answer has no texts.
 */

import { describe, expect, it, vi } from 'vitest';
import { mountDataForm, type TextOptionsAnswer } from '../data-form-lib.js';
import { dataPathOf } from './standard-texts.js';
import { RICH_TEXT_FIELDS_SCHEMA_REF, type JsonObject } from '../schema-editor/types.js';

const granted = {
  key: 'granted',
  name: 'Granted',
  content: [
    {
      type: 'paragraph',
      content: [
        { type: 'text', text: 'Dear ' },
        { type: 'value', attrs: { text: 'granted', id: 'applicant', label: 'Applicant' } },
      ],
    },
  ],
  placeholders: [{ id: 'applicant', label: 'Applicant', status: 'found' as const, value: 'Ann' }],
  summary: { found: 1, missing: 0, blanks: 0 },
};

const answer: TextOptionsAnswer = { total: 1, texts: [granted] };

function schema() {
  return {
    type: 'object' as const,
    properties: {
      applicant: { type: 'string' },
      decisions: {
        type: 'array',
        items: {
          type: 'object',
          properties: {
            note: {
              $ref: RICH_TEXT_FIELDS_SCHEMA_REF,
              'x-epistola-texts': { sources: [{ tags: ['decision'] }] },
            },
          },
        },
      },
    },
  };
}

async function settle(): Promise<void> {
  for (let i = 0; i < 5; i++) await new Promise((resolve) => setTimeout(resolve, 0));
}

function mount(
  textOptions?: (field: string, data: JsonObject) => Promise<TextOptionsAnswer | null>,
) {
  const container = document.createElement('div');
  document.body.append(container);
  let latest: JsonObject = {};
  mountDataForm({
    container,
    definition: { kind: 'generated', schema: schema() as never },
    data: { decisions: [{}] },
    problems: [],
    onChange: (data) => (latest = data),
    ...(textOptions ? { textOptions } : {}),
  });
  return { container, latest: () => latest };
}

describe('a rich-text field on the form', () => {
  it('asks its texts once, by its place in the data, and takes the chosen one as its value', async () => {
    const textOptions = vi.fn(async () => answer);
    const { container, latest } = mount(textOptions);
    await settle();

    expect(textOptions).toHaveBeenCalledTimes(1);
    expect(textOptions).toHaveBeenCalledWith('decisions[0].note', { decisions: [{}] });
    expect(container.querySelector('epistola-rich-text-input')?.getAttribute('mode')).toBe(
      'block-v2',
    );

    const choice = container.querySelector<HTMLSelectElement>(
      '[data-testid="rich-text-insert-text"]',
    )!;
    expect([...choice.options].map((o) => o.textContent?.trim())).toEqual([
      'Add a standard text…',
      'Granted',
    ]);
    choice.value = '0';
    choice.dispatchEvent(new Event('change'));

    expect(latest()).toEqual({
      decisions: [
        {
          note: {
            type: 'doc',
            attrs: { texts: [{ text: 'granted' }] },
            content: [
              {
                type: 'paragraph',
                content: [
                  { type: 'text', text: 'Dear ' },
                  {
                    type: 'value',
                    attrs: { text: 'granted', id: 'applicant', label: 'Applicant' },
                  },
                ],
              },
            ],
          },
        },
      ],
    });
    expect(container.querySelector('.ProseMirror')?.textContent).toBe('Dear Ann');
  });

  it('asks again when another field changes, and shows the values the data has then', async () => {
    let name = 'Ann';
    const textOptions = vi.fn(async () => ({
      total: 1,
      texts: [
        {
          ...granted,
          placeholders: [
            { id: 'applicant', label: 'Applicant', status: 'found' as const, value: name },
          ],
        },
      ],
    }));
    const { container } = mount(textOptions);
    await settle();
    const choice = container.querySelector<HTMLSelectElement>(
      '[data-testid="rich-text-insert-text"]',
    )!;
    choice.value = '0';
    choice.dispatchEvent(new Event('change'));
    expect(textOptions).toHaveBeenCalledTimes(1);

    name = 'Bob';
    const applicant = container.querySelector<HTMLInputElement>(
      'input[type="text"], input:not([type])',
    )!;
    applicant.value = 'Bob';
    applicant.dispatchEvent(new Event('input', { bubbles: true }));
    applicant.dispatchEvent(new Event('change', { bubbles: true }));
    await new Promise((resolve) => setTimeout(resolve, 700));
    await settle();

    expect(textOptions).toHaveBeenCalledTimes(2);
    expect(container.querySelector('.ProseMirror')?.textContent).toBe('Dear Bob');
  });

  it('offers no choice when the page offers none, the answer has no texts, or the answer is none', async () => {
    const noTexts = async () => ({ total: 0, texts: [] });
    for (const { container } of [mount(), mount(noTexts), mount(async () => null)]) {
      await settle();
      expect(container.querySelector('epistola-rich-text-input')).not.toBeNull();
      expect(container.querySelector('[data-testid="rich-text-insert-text"]')).toBeNull();
    }
  });
});

describe('dataPathOf', () => {
  it('names a field as the route does', () => {
    expect(dataPathOf('/decisions/1/note')).toBe('decisions[1].note');
    expect(dataPathOf('/decision')).toBe('decision');
    expect(dataPathOf('/a~1b/c~0d')).toBe('a/b.c~d');
  });
});

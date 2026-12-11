// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { describe, expect, it } from 'vitest';
import { EditorState } from 'prosemirror-state';
import { buildRichTextInputPlugins, EpistolaRichTextInput } from './EpistolaRichTextInput.js';
import { richTextBlockSchema } from '../../prosemirror/richTextBlockSchema.js';
import { richTextInlineSchema } from '../../prosemirror/richTextInlineSchema.js';
import { BUBBLE_MENU_KEY } from '../../prosemirror/bubble-menu.js';

describe('buildRichTextInputPlugins', () => {
  it('block mode includes the bubble menu (only UI to create/indent lists)', () => {
    const state = EditorState.create({
      schema: richTextBlockSchema,
      plugins: buildRichTextInputPlugins('block', richTextBlockSchema),
    });
    expect(BUBBLE_MENU_KEY.get(state)).toBeDefined();
  });

  it('inline mode includes the bubble menu for mark formatting only', () => {
    const state = EditorState.create({
      schema: richTextInlineSchema,
      plugins: buildRichTextInputPlugins('inline', richTextInlineSchema),
    });
    expect(BUBBLE_MENU_KEY.get(state)).toBeDefined();
  });
});

describe('EpistolaRichTextInput placeholder', () => {
  it('marks only empty rich-text content for placeholder styling', async () => {
    const input = new EpistolaRichTextInput();
    input.placeholder = 'toelichting';
    document.body.append(input);
    await input.updateComplete;

    const container = input.querySelector('.dc-rich-text-container')!;
    expect(container.getAttribute('data-placeholder')).toBe('toelichting');
    expect(container.hasAttribute('data-empty')).toBe(true);

    input.value = {
      type: 'doc',
      content: [{ type: 'paragraph', content: [{ type: 'text', text: 'Ingevuld' }] }],
    };
    await input.updateComplete;

    expect(container.hasAttribute('data-empty')).toBe(false);
    input.remove();
  });
});

describe('EpistolaRichTextInput toolbar (block-v2)', () => {
  const change = (select: HTMLSelectElement, value: string) => {
    select.value = value;
    select.dispatchEvent(new Event('change'));
  };

  it('shows formatting in a toolbar above the text, with no floating menu', async () => {
    const input = new EpistolaRichTextInput();
    input.mode = 'block-v2';
    const emitted: unknown[] = [];
    input.addEventListener('rich-text-change', (e) =>
      emitted.push((e as CustomEvent).detail.value),
    );
    input.value = {
      type: 'doc',
      content: [{ type: 'paragraph', content: [{ type: 'text', text: 'Dear' }] }],
    };
    document.body.append(input);
    await input.updateComplete;

    const buttons = [...input.querySelectorAll<HTMLButtonElement>('[data-format-buttons] button')];
    expect(buttons.map((b) => b.title)).toEqual(
      expect.arrayContaining(['Bullet List', 'Ordered List']),
    );
    expect(buttons.some((b) => b.classList.contains('bold'))).toBe(true);
    // Indent and outdent show only inside a list.
    expect(input.querySelector<HTMLButtonElement>('.list-indent-btn')!.hidden).toBe(true);

    buttons.find((b) => b.title === 'Bullet List')!.click();
    expect(JSON.stringify(emitted.at(-1))).toContain('"type":"bullet_list"');
    expect(input.querySelector<HTMLButtonElement>('.list-indent-btn')!.hidden).toBe(false);
    input.remove();
  });

  it('inserts the chosen field as a placeholder by its path, and goes back to no choice', async () => {
    const input = new EpistolaRichTextInput();
    input.mode = 'block-v2';
    input.placeholders = [
      { path: 'case.applicant.name', label: 'Applicant', value: 'Jane' },
      { path: 'case.reference', label: 'reference' },
    ];
    const emitted: unknown[] = [];
    input.addEventListener('rich-text-change', (e) =>
      emitted.push((e as CustomEvent).detail.value),
    );
    document.body.append(input);
    await input.updateComplete;

    const choice = input.querySelector<HTMLSelectElement>(
      '[data-testid="rich-text-insert-field"]',
    )!;
    expect([...choice.options].map((o) => o.textContent?.trim())).toEqual([
      'Insert a value…',
      'Applicant: Jane',
      'reference',
    ]);
    change(choice, 'case.reference');
    expect(JSON.stringify(emitted.at(-1))).toContain(
      '{"type":"field","attrs":{"path":"case.reference","label":"reference"}}',
    );
    expect(choice.value).toBe('');
    input.remove();
  });

  it('puts a chosen standard text beside what is written, not in its place', async () => {
    const input = new EpistolaRichTextInput();
    input.mode = 'block-v2';
    input.value = {
      type: 'doc',
      content: [{ type: 'paragraph', content: [{ type: 'text', text: 'Already written.' }] }],
    };
    input.texts = [
      {
        name: 'Granted',
        content: {
          type: 'doc',
          content: [{ type: 'paragraph', content: [{ type: 'text', text: 'We agree.' }] }],
        },
      },
    ];
    const emitted: unknown[] = [];
    input.addEventListener('rich-text-change', (e) =>
      emitted.push((e as CustomEvent).detail.value),
    );
    document.body.append(input);
    await input.updateComplete;

    const choice = input.querySelector<HTMLSelectElement>('[data-testid="rich-text-insert-text"]')!;
    expect([...choice.options].map((o) => o.textContent?.trim())).toEqual([
      'Insert a standard text…',
      'Granted',
    ]);
    change(choice, '0');

    const written = JSON.stringify(emitted.at(-1));
    expect(written).toContain('Already written.');
    expect(written).toContain('We agree.');
    input.remove();
  });

  it('takes a chosen standard text as the whole of an empty text', async () => {
    const input = new EpistolaRichTextInput();
    input.mode = 'block-v2';
    const content = {
      type: 'doc',
      content: [{ type: 'paragraph', content: [{ type: 'text', text: 'We agree.' }] }],
    };
    input.texts = [{ name: 'Granted', content }];
    const emitted: unknown[] = [];
    input.addEventListener('rich-text-change', (e) =>
      emitted.push((e as CustomEvent).detail.value),
    );
    document.body.append(input);
    await input.updateComplete;

    change(input.querySelector<HTMLSelectElement>('[data-testid="rich-text-insert-text"]')!, '0');

    expect(emitted.at(-1)).toEqual(content);
    input.remove();
  });

  it('offers nothing to insert without fields or texts, and no toolbar outside block-v2 or when read-only', async () => {
    const plain = new EpistolaRichTextInput();
    plain.mode = 'block-v2';
    document.body.append(plain);
    await plain.updateComplete;
    expect(plain.querySelector('[data-testid="rich-text-toolbar"]')).not.toBeNull();
    expect(plain.querySelector('[data-testid="rich-text-insert-field"]')).toBeNull();
    expect(plain.querySelector('[data-testid="rich-text-insert-text"]')).toBeNull();
    plain.remove();

    for (const setUp of [
      (i: EpistolaRichTextInput) => (i.mode = 'block'),
      (i: EpistolaRichTextInput) => (i.readOnly = true),
    ]) {
      const input = new EpistolaRichTextInput();
      input.mode = 'block-v2';
      input.placeholders = [{ path: 'applicant', label: 'Applicant' }];
      setUp(input);
      document.body.append(input);
      await input.updateComplete;
      expect(input.querySelector('[data-testid="rich-text-toolbar"]')).toBeNull();
      input.remove();
    }
  });
});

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

  const paragraph = (...content: unknown[]) => ({ type: 'paragraph', content });
  const words = (text: string) => ({ type: 'text', text });
  const granted = {
    key: 'granted',
    name: 'Granted',
    content: [
      paragraph(words('We agree, '), {
        type: 'field',
        attrs: { id: 'name', label: 'Name', value: 'Jan' },
      }),
    ],
    missing: [],
    block: { type: 'standardText', attrs: { text: 'granted' } },
  };
  const reasoned = {
    key: 'reasoned',
    catalog: 'shared',
    name: 'Reasoned',
    content: [
      paragraph(words('Because '), { type: 'field', attrs: { id: 'why', label: 'Reason' } }),
    ],
    missing: [{ id: 'why', label: 'Reason', reason: 'blank' }],
    block: { type: 'standardText', attrs: { text: 'reasoned', catalog: 'shared' } },
  };

  async function mounted(setUp: (input: EpistolaRichTextInput) => void) {
    const input = new EpistolaRichTextInput();
    input.mode = 'block-v2';
    setUp(input);
    const emitted: unknown[] = [];
    input.addEventListener('rich-text-change', (e) =>
      emitted.push((e as CustomEvent).detail.value),
    );
    document.body.append(input);
    await input.updateComplete;
    return { input, emitted };
  }

  it('adds a chosen standard text after what is written, naming it, and goes back to no choice', async () => {
    const { input, emitted } = await mounted((i) => {
      i.value = { type: 'doc', content: [paragraph(words('Already written.'))] };
      i.texts = [granted, reasoned];
    });
    const choice = input.querySelector<HTMLSelectElement>('[data-testid="rich-text-insert-text"]')!;
    expect([...choice.options].map((o) => o.textContent?.trim())).toEqual([
      'Add a standard text…',
      'Granted',
      'Reasoned · 1 missing',
    ]);
    change(choice, '1');

    expect(emitted.at(-1)).toEqual({
      type: 'doc',
      content: [
        paragraph(words('Already written.')),
        { type: 'standardText', attrs: { text: 'reasoned', catalog: 'shared' } },
      ],
    });
    expect(choice.value).toBe('');
    // It shows filled in, its blank as a placeholder.
    expect(input.querySelector('[data-testid="standard-text"]')?.textContent).toContain(
      'Because [Reason]',
    );
    input.remove();
  });

  it('takes a chosen standard text as the whole of an empty text', async () => {
    const { input, emitted } = await mounted((i) => (i.texts = [granted]));
    change(input.querySelector<HTMLSelectElement>('[data-testid="rich-text-insert-text"]')!, '0');
    expect(emitted.at(-1)).toEqual({
      type: 'doc',
      content: [{ type: 'standardText', attrs: { text: 'granted' } }],
    });
    input.remove();
  });

  it("makes a text the person's own when edited, sending its content, and removes one", async () => {
    const { input, emitted } = await mounted((i) => {
      i.value = {
        type: 'doc',
        content: [
          { type: 'standardText', attrs: { text: 'granted' } },
          { type: 'standardText', attrs: { text: 'reasoned', catalog: 'shared' } },
        ],
      };
      i.texts = [granted, reasoned];
    });
    const blocks = () => [...input.querySelectorAll<HTMLElement>('[data-testid="standard-text"]')];
    expect(blocks().map((b) => b.querySelector('.ep-standard-text-name')?.textContent)).toEqual([
      'Granted',
      'Reasoned',
    ]);
    blocks()[0]!.querySelector<HTMLButtonElement>('[data-testid="standard-text-edit"]')!.click();
    expect(emitted.at(-1)).toEqual({
      type: 'doc',
      content: [
        {
          type: 'standardText',
          attrs: { text: 'granted' },
          content: [
            paragraph(words('We agree, '), { type: 'field', attrs: { id: 'name', label: 'Name' } }),
          ],
        },
        { type: 'standardText', attrs: { text: 'reasoned', catalog: 'shared' } },
      ],
    });
    // An edited text no longer offers to be edited.
    expect(blocks()[0]!.querySelector('[data-testid="standard-text-edit"]')).toBeNull();

    blocks()[1]!.querySelector<HTMLButtonElement>('[data-testid="standard-text-remove"]')!.click();
    expect((emitted.at(-1) as { content: unknown[] }).content).toHaveLength(1);
    input.remove();
  });

  it('shows the values of a new answer without changing the value', async () => {
    const { input, emitted } = await mounted((i) => {
      i.value = {
        type: 'doc',
        content: [{ type: 'standardText', attrs: { text: 'granted' }, content: granted.content }],
      };
      i.texts = [granted];
    });
    expect(input.textContent).toContain('We agree, Jan');
    input.texts = [
      {
        ...granted,
        content: [
          paragraph(words('We agree, '), {
            type: 'field',
            attrs: { id: 'name', label: 'Name', value: 'Piet' },
          }),
        ],
      },
    ];
    await input.updateComplete;
    expect(input.textContent).toContain('We agree, Piet');
    expect(emitted).toEqual([]);
    input.remove();
  });

  it('offers no text without texts, and no toolbar outside block-v2 or when read-only', async () => {
    const { input: plain } = await mounted(() => {});
    expect(plain.querySelector('[data-testid="rich-text-toolbar"]')).not.toBeNull();
    expect(plain.querySelector('[data-testid="rich-text-insert-text"]')).toBeNull();
    plain.remove();

    const { input: notOffered } = await mounted((i) => {
      i.texts = [granted];
      i.offersTexts = false;
    });
    expect(notOffered.querySelector('[data-testid="rich-text-insert-text"]')).toBeNull();
    notOffered.remove();

    for (const setUp of [
      (i: EpistolaRichTextInput) => (i.mode = 'block'),
      (i: EpistolaRichTextInput) => (i.readOnly = true),
    ]) {
      const { input } = await mounted((i) => {
        i.texts = [granted];
        setUp(i);
      });
      expect(input.querySelector('[data-testid="rich-text-toolbar"]')).toBeNull();
      input.remove();
    }
  });
});

describe("EpistolaRichTextInput for a standard text's own content (text-content)", () => {
  it('inserts placeholders with ids unique in the text, a value without its label', async () => {
    const input = new EpistolaRichTextInput();
    input.mode = 'text-content';
    const emitted: unknown[] = [];
    const selected: unknown[] = [];
    input.addEventListener('rich-text-change', (e) =>
      emitted.push((e as CustomEvent).detail.value),
    );
    input.addEventListener('placeholder-select', (e) =>
      selected.push((e as CustomEvent).detail.attrs),
    );
    document.body.append(input);
    await input.updateComplete;

    expect(input.insertPlaceholder({ path: 'applicant.name', label: 'Name' })).toBe(
      'applicant-name',
    );
    expect(input.insertPlaceholder({ path: 'applicant.name', label: 'Name' })).toBe(
      'applicant-name-2',
    );
    expect(input.insertPlaceholder({ label: 'Reason' })).toBe('reason');
    expect(
      input.insertPlaceholder({ label: 'Shout', expression: '$uppercase(x)', optional: true }),
    ).toBe('shout');
    expect(input.insertPlaceholder({})).toBeNull();

    expect(
      (emitted.at(-1) as { content: Array<{ content: unknown[] }> }).content[0]!.content,
    ).toEqual([
      { type: 'field', attrs: { id: 'applicant-name', path: 'applicant.name' } },
      { type: 'field', attrs: { id: 'applicant-name-2', path: 'applicant.name' } },
      { type: 'field', attrs: { id: 'reason', label: 'Reason' } },
      {
        type: 'field',
        attrs: { id: 'shout', expression: '$uppercase(x)', optional: true, label: 'Shout' },
      },
    ]);
    expect(input.querySelector('[data-field-id="applicant-name"]')?.textContent).toBe('Name');
    expect(input.querySelector('[data-field-id="reason"]')?.classList).toContain('ep-field-blank');
    expect(selected.length).toBeGreaterThan(0);
    input.remove();
  });
});

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { describe, expect, it } from 'vitest';
import { EditorState, NodeSelection, TextSelection } from 'prosemirror-state';
import type { EditorView } from 'prosemirror-view';
import { undo } from 'prosemirror-history';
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
        type: 'value',
        attrs: { text: 'granted', id: 'name', label: 'Name' },
      }),
    ],
    placeholders: [{ id: 'name', label: 'Name', status: 'found' as const, value: 'Jan' }],
    summary: { found: 1, missing: 0, blanks: 0 },
  };
  const reasoned = {
    key: 'reasoned',
    catalog: 'shared',
    name: 'Reasoned',
    content: [
      paragraph(
        words('On '),
        {
          type: 'value',
          attrs: { text: 'reasoned', catalog: 'shared', id: 'when', label: 'Date' },
        },
        words(' because '),
        { type: 'blank', attrs: { label: 'Reason' } },
      ),
    ],
    placeholders: [
      { id: 'when', label: 'Date', status: 'missing' as const },
      { id: 'why', label: 'Reason', status: 'blank' as const },
    ],
    summary: { found: 0, missing: 1, blanks: 1 },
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

  it('adds a chosen standard text as its wording after what is written, names it as used, and goes back to no choice', async () => {
    const { input, emitted } = await mounted((i) => {
      i.value = { type: 'doc', content: [paragraph(words('Already written.'))] };
      i.texts = [granted, reasoned];
    });
    const choice = input.querySelector<HTMLSelectElement>('[data-testid="rich-text-insert-text"]')!;
    expect([...choice.options].map((o) => o.textContent?.trim())).toEqual([
      'Add a standard text…',
      'Granted',
      'Reasoned · 2 to fill in',
    ]);
    change(choice, '1');

    expect(emitted.at(-1)).toEqual({
      type: 'doc',
      attrs: { texts: [{ text: 'reasoned', catalog: 'shared' }] },
      content: [paragraph(words('Already written.')), ...reasoned.content],
    });
    expect(choice.value).toBe('');
    // A value the data gives nothing and a blank show their labels, waiting for the person.
    expect(input.querySelector('.ProseMirror')?.textContent).toBe(
      'Already written.On [Date] because [Reason]',
    );
    expect(input.querySelector('[data-value-id="when"]')?.getAttribute('data-value-state')).toBe(
      'missing',
    );
    input.remove();
  });

  it('takes a chosen standard text as the whole of an empty text, its value showing what the data gives', async () => {
    const { input, emitted } = await mounted((i) => (i.texts = [granted]));
    change(input.querySelector<HTMLSelectElement>('[data-testid="rich-text-insert-text"]')!, '0');
    expect(emitted.at(-1)).toEqual({
      type: 'doc',
      attrs: { texts: [{ text: 'granted' }] },
      content: granted.content,
    });
    expect(input.querySelector('.ProseMirror')?.textContent).toBe('We agree, Jan');
    input.remove();
  });

  it('lets the person write over a blank: the letter then holds their words', async () => {
    const { input, emitted } = await mounted((i) => {
      i.value = { type: 'doc', content: reasoned.content };
      i.texts = [reasoned];
    });
    const view = (input as unknown as { _view: import('prosemirror-view').EditorView })._view;
    let at = -1;
    view.state.doc.descendants((node, pos) => {
      if (node.type.name === 'blank') at = pos;
    });
    view.dispatch(view.state.tr.setSelection(NodeSelection.create(view.state.doc, at)));
    view.dispatch(view.state.tr.insertText('it was late'));
    expect(JSON.stringify(emitted.at(-1))).not.toContain('"blank"');
    expect(input.querySelector('.ProseMirror')?.textContent).toBe('On [Date] because it was late');
    input.remove();
  });

  it('shows the values of a new answer without changing the value', async () => {
    const { input, emitted } = await mounted((i) => {
      i.value = { type: 'doc', content: granted.content };
      i.texts = [granted];
    });
    expect(input.textContent).toContain('We agree, Jan');
    input.texts = [
      {
        ...granted,
        placeholders: [{ id: 'name', label: 'Name', status: 'found' as const, value: 'Piet' }],
      },
    ];
    await input.updateComplete;
    expect(input.textContent).toContain('We agree, Piet');
    expect(emitted).toEqual([]);
    input.remove();
  });

  it('keeps the cursor and what undo takes back when the values it shows change', async () => {
    const { input } = await mounted((i) => {
      i.value = { type: 'doc', content: granted.content };
      i.texts = [granted];
    });
    const view = (input as unknown as { _view: EditorView })._view;
    // The person types "Yes. " at the start of the letter, and the cursor stays after it.
    view.dispatch(
      view.state.tr.setSelection(TextSelection.create(view.state.doc, 1)).insertText('Yes. '),
    );
    const cursor = view.state.selection.from;

    input.texts = [
      {
        ...granted,
        placeholders: [{ id: 'name', label: 'Name', status: 'found' as const, value: 'Piet' }],
      },
    ];
    await input.updateComplete;

    expect(input.textContent).toContain('Yes. We agree, Piet');
    expect(view.state.selection.from).toBe(cursor);
    expect(undo(view.state, view.dispatch)).toBe(true);
    expect(input.textContent).toContain('We agree, Piet');
    expect(input.textContent).not.toContain('Yes.');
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

    expect(input.insertPlaceholder({ expression: 'applicant.name', label: 'Name' })).toBe('name');
    expect(input.insertPlaceholder({ expression: 'applicant.name', label: 'Name' })).toBe('name-2');
    expect(input.insertPlaceholder({ label: 'Reason' })).toBe('reason');
    expect(
      input.insertPlaceholder({ label: 'Shout', expression: '$uppercase(x)', optional: true }),
    ).toBe('shout');
    expect(input.insertPlaceholder({})).toBeNull();

    expect(
      (emitted.at(-1) as { content: Array<{ content: unknown[] }> }).content[0]!.content,
    ).toEqual([
      { type: 'field', attrs: { id: 'name', expression: 'applicant.name', label: 'Name' } },
      { type: 'field', attrs: { id: 'name-2', expression: 'applicant.name', label: 'Name' } },
      { type: 'field', attrs: { id: 'reason', label: 'Reason' } },
      {
        type: 'field',
        attrs: { id: 'shout', expression: '$uppercase(x)', optional: true, label: 'Shout' },
      },
    ]);
    expect(input.querySelector('[data-field-id="name"]')?.textContent).toBe('Name');
    expect(input.querySelector('[data-field-id="reason"]')?.classList).toContain('ep-field-blank');
    expect(selected.length).toBeGreaterThan(0);
    input.remove();
  });
});

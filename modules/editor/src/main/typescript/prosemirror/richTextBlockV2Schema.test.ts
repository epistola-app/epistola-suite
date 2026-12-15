// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { Node as ProsemirrorNode } from 'prosemirror-model';
import {
  fromData,
  markText,
  richTextBlockV2Schema,
  standardTextNode,
  toData,
  type OfferedText,
} from './richTextBlockV2Schema.js';

const paragraph = (...content: unknown[]) => ({ type: 'paragraph', content });
const words = (text: string) => ({ type: 'text', text });
const mark = (id: string, label: string, value?: string) => ({
  type: 'field',
  attrs: value === undefined ? { id, label } : { id, label, value },
});

/** A text as the form's route answers it: filled in, a mark for each placeholder. */
const upheld: OfferedText = {
  key: 'upheld',
  name: 'Objection upheld',
  content: [paragraph(words('Dear '), mark('name', 'Name', 'Jan'), words(', we agree.'))],
  missing: [],
  block: { type: 'standardText', attrs: { text: 'upheld' } },
};
const reasoned: OfferedText = {
  key: 'reasoned',
  catalog: 'shared',
  name: 'With a reason',
  content: [paragraph(words('Because '), mark('reason', 'Reason'))],
  missing: [{ id: 'reason', label: 'Reason', reason: 'blank' }],
  block: { type: 'standardText', attrs: { text: 'reasoned', catalog: 'shared' } },
};

describe("a letter's rich text with standard texts", () => {
  it('shows a text named without content as the text filled in, and sends back its name only', () => {
    const data = {
      type: 'doc',
      content: [paragraph(words('Hello')), { type: 'standardText', attrs: { text: 'upheld' } }],
    };
    const shown = fromData(data, [upheld]) as { content: Array<Record<string, unknown>> };
    expect(shown.content[1]).toEqual({
      type: 'standardText',
      attrs: { text: 'upheld', edited: false, name: 'Objection upheld' },
      content: upheld.content,
    });
    const node = ProsemirrorNode.fromJSON(richTextBlockV2Schema, shown as never);
    expect(node.textContent).toBe('HelloDear Jan, we agree.');
    expect(toData(node.toJSON())).toEqual(data);
  });

  it("keeps a person's version as written, its marks showing the values the data has now and sending their ids", () => {
    const data = {
      type: 'doc',
      content: [
        {
          type: 'standardText',
          attrs: { text: 'upheld' },
          content: [paragraph(words('Dear '), mark('name', 'Name', 'old'), words('!'))],
        },
      ],
    };
    const shown = fromData(data, [upheld]);
    const node = ProsemirrorNode.fromJSON(richTextBlockV2Schema, shown as never);
    expect(node.textContent).toBe('Dear Jan!');
    expect(node.firstChild?.attrs.edited).toBe(true);
    expect(toData(node.toJSON())).toEqual({
      type: 'doc',
      content: [
        {
          type: 'standardText',
          attrs: { text: 'upheld' },
          content: [paragraph(words('Dear '), mark('name', 'Name'), words('!'))],
        },
      ],
    });
  });

  it('shows a text it does not know (yet) by its key', () => {
    const shown = fromData(
      { type: 'doc', content: [{ type: 'standardText', attrs: { text: 'gone' } }] },
      [],
    );
    const node = ProsemirrorNode.fromJSON(richTextBlockV2Schema, shown as never);
    expect(node.textContent).toBe('gone');
    expect(toData(node.toJSON())).toEqual({
      type: 'doc',
      content: [{ type: 'standardText', attrs: { text: 'gone' } }],
    });
  });

  it('tells texts of the same key apart by their catalog', () => {
    const own = {
      ...reasoned,
      catalog: null,
      name: 'Own',
      block: { type: 'standardText', attrs: { text: 'reasoned' } },
    };
    const shown = fromData(
      {
        type: 'doc',
        content: [{ type: 'standardText', attrs: { text: 'reasoned', catalog: 'shared' } }],
      },
      [own, reasoned],
    ) as { content: Array<{ attrs: Record<string, unknown> }> };
    expect(shown.content[0]!.attrs.name).toBe('With a reason');
  });

  it("inserts a chosen text as it is, named by the offer's block", () => {
    const node = richTextBlockV2Schema.nodeFromJSON(standardTextNode(reasoned));
    expect(node.attrs).toMatchObject({ text: 'reasoned', catalog: 'shared', edited: false });
    expect(toData(node.toJSON())).toEqual({
      type: 'standardText',
      attrs: { text: 'reasoned', catalog: 'shared' },
    });
  });

  it('shows a mark as its value, or its label as a placeholder when the data has none', () => {
    expect(markText({ id: 'name', label: 'Name', value: 'Jan' })).toBe('Jan');
    expect(markText({ id: 'name', label: 'Name', value: '' })).toBe('');
    expect(markText({ id: 'reason', label: 'Reason', value: null })).toBe('[Reason]');
    expect(markText({ id: 'reason', label: null, value: null })).toBe('[reason]');
  });
});

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only
// @vitest-environment happy-dom

import { describe, expect, it } from 'vitest';
import { DOMParser, DOMSerializer, Node as ProsemirrorNode } from 'prosemirror-model';
import {
  fromData,
  richTextBlockV2Schema,
  textBlocks,
  toData,
  toFillIn,
  valueText,
  withUsed,
  type OfferedText,
} from './richTextBlockV2Schema.js';

const paragraph = (...content: unknown[]) => ({ type: 'paragraph', content });
const words = (text: string) => ({ type: 'text', text });
const value = (text: string, id: string, label: string, catalog?: string) => ({
  type: 'value',
  attrs: catalog ? { text, catalog, id, label } : { text, id, label },
});
const blank = (label: string) => ({ type: 'blank', attrs: { label } });

/** Texts as the form's route answers them: their wording, and what the data gives each placeholder. */
const upheld: OfferedText = {
  key: 'upheld',
  name: 'Objection upheld',
  content: [paragraph(words('Dear '), value('upheld', 'name', 'Name'), words(', we agree.'))],
  placeholders: [{ id: 'name', label: 'Name', status: 'found', value: 'Jan' }],
  summary: { found: 1, missing: 0, blanks: 0 },
};
const reasoned: OfferedText = {
  key: 'upheld',
  catalog: 'shared',
  name: 'With a reason',
  content: [
    paragraph(
      words('On '),
      value('upheld', 'when', 'Date', 'shared'),
      words(' because '),
      blank('Reason'),
    ),
  ],
  placeholders: [
    { id: 'when', label: 'Date', status: 'missing' },
    { id: 'reason', label: 'Reason', status: 'blank' },
  ],
  summary: { found: 0, missing: 1, blanks: 1 },
};

describe("a letter's rich text with standard texts", () => {
  it('shows a value as what the data gives, its label in brackets when it gives nothing, and a blank by its label', () => {
    expect(valueText({ id: 'name', label: 'Name', shown: 'Jan' })).toBe('Jan');
    expect(valueText({ id: 'name', label: 'Name', shown: null })).toBe('[Name]');
    expect(valueText({ id: 'name', label: 'Name', shown: '' })).toBe('[Name]');
    const doc = ProsemirrorNode.fromJSON(richTextBlockV2Schema, {
      type: 'doc',
      content: [paragraph(words('Because '), blank('Reason'))],
    });
    expect(doc.textContent).toBe('Because [Reason]');
  });

  it('shows what the data gives each value, telling texts of the same key apart by their catalog', () => {
    const letter = {
      type: 'doc',
      content: [
        paragraph(
          value('upheld', 'name', 'Name'),
          words(' '),
          value('upheld', 'when', 'Date', 'shared'),
        ),
      ],
    };
    const shown = fromData(letter, [upheld, reasoned]) as any;
    expect(shown.content[0].content[0].attrs.shown).toBe('Jan');
    expect(shown.content[0].content[2].attrs.shown).toBeNull();
    // A value of a text not offered (yet) shows its label.
    expect((fromData(letter, []) as any).content[0].content[0].attrs.shown).toBeNull();
  });

  it('sends a value back without what it shows, keeping its marks, and names the texts used only when there are any', () => {
    const doc = ProsemirrorNode.fromJSON(
      richTextBlockV2Schema,
      fromData(
        {
          type: 'doc',
          attrs: { texts: [{ text: 'upheld' }] },
          content: [
            paragraph(
              { ...value('upheld', 'name', 'Name'), marks: [{ type: 'strong' }] },
              blank('Reason'),
            ),
          ],
        },
        [upheld],
      ) as Record<string, unknown>,
    );
    expect(toData(doc.toJSON())).toEqual({
      type: 'doc',
      attrs: { texts: [{ text: 'upheld' }] },
      content: [
        paragraph(
          { ...value('upheld', 'name', 'Name'), marks: [{ type: 'strong' }] },
          blank('Reason'),
        ),
      ],
    });
    const plain = ProsemirrorNode.fromJSON(richTextBlockV2Schema, {
      type: 'doc',
      content: [paragraph(words('Hi'))],
    });
    expect(toData(plain.toJSON())).toEqual({ type: 'doc', content: [paragraph(words('Hi'))] });
  });

  it('puts a chosen text in as its blocks, each value showing what the data gives', () => {
    const blocks = textBlocks(upheld) as any[];
    expect(blocks[0].content[1].attrs).toEqual({
      text: 'upheld',
      id: 'name',
      label: 'Name',
      shown: 'Jan',
    });
    // The offered text itself is left as it was.
    expect((upheld.content[0] as any).content[1].attrs.shown).toBeUndefined();
    expect(() =>
      ProsemirrorNode.fromJSON(richTextBlockV2Schema, {
        type: 'doc',
        content: textBlocks(reasoned),
      }),
    ).not.toThrow();
  });

  it('keeps the catalog of a copied value and what it shows, as the clipboard carries it through the page', () => {
    // A copy goes out through toDOM and a paste comes back through parseDOM, as ProseMirror's
    // clipboard does: a value of a dependency's text must still name that catalog.
    const letter = ProsemirrorNode.fromJSON(richTextBlockV2Schema, {
      type: 'doc',
      content: [
        paragraph(
          {
            type: 'value',
            attrs: {
              text: 'reasoned',
              catalog: 'shared',
              id: 'date',
              label: 'Date',
              shown: '2 October',
            },
          },
          { type: 'value', attrs: { text: 'upheld', id: 'note', label: 'Note', shown: '' } },
          { type: 'value', attrs: { text: 'upheld', id: 'name', label: 'Name', shown: null } },
        ),
      ],
    });
    const page = document.createElement('div');
    page.appendChild(
      DOMSerializer.fromSchema(richTextBlockV2Schema).serializeFragment(letter.content),
    );

    const pasted = DOMParser.fromSchema(richTextBlockV2Schema).parse(page);

    const values: Record<string, unknown>[] = [];
    pasted.descendants((node) => {
      if (node.type.name === 'value') values.push(node.attrs);
    });
    expect(values).toEqual([
      { text: 'reasoned', catalog: 'shared', id: 'date', label: 'Date', shown: '2 October' },
      { text: 'upheld', catalog: null, id: 'note', label: 'Note', shown: '' },
      { text: 'upheld', catalog: null, id: 'name', label: 'Name', shown: null },
    ]);
  });

  it('counts what is left to fill in, and names each text used once', () => {
    expect(toFillIn(upheld)).toBe(0);
    expect(toFillIn(reasoned)).toBe(2);
    expect(withUsed(null, upheld)).toEqual([{ text: 'upheld' }]);
    expect(withUsed([{ text: 'upheld' }], upheld)).toEqual([{ text: 'upheld' }]);
    expect(withUsed([{ text: 'upheld' }], reasoned)).toEqual([
      { text: 'upheld' },
      { text: 'upheld', catalog: 'shared' },
    ]);
  });
});

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { ThemeEditorState } from '../ThemeEditorState.js';
import { renderPresetItem, type PresetActions } from './PresetItem.js';

function templateToHtml(value: unknown): string {
  if (value == null || value === false || typeof value === 'symbol') return '';
  if (typeof value === 'string' || typeof value === 'number') return String(value);
  if (Array.isArray(value)) return value.map(templateToHtml).join('');
  if (typeof value === 'object' && 'strings' in value && 'values' in value) {
    const result = value as { strings: ArrayLike<string>; values: unknown[] };
    return Array.from(result.strings)
      .map((part, index) => part + templateToHtml(result.values[index]))
      .join('');
  }
  return '';
}

const nothing = () => undefined;
const actions: PresetActions = {
  readOnly: false,
  removing: false,
  style: nothing,
  askRemove: nothing,
  cancelRemove: nothing,
  remove: nothing,
  openProperty: nothing,
};

describe('PresetItem spacing controls', () => {
  it('renders compound margin and padding controls without longhand duplicates', () => {
    const state = new ThemeEditorState({
      id: 'test',
      name: 'Test',
      documentStyles: {},
      blockStylePresets: {
        card: {
          label: 'Card',
          styles: { marginTop: '1sp', paddingLeft: '2sp' },
        },
      },
      spacingUnit: 6,
    });

    const html = templateToHtml(renderPresetItem(state, state.presetRows[0]!, actions));

    expect(html.match(/>Margin<\/label>/g)).toHaveLength(1);
    expect(html.match(/>Padding<\/label>/g)).toHaveLength(1);
    // What it does not set is offered, not shown.
    expect(html).not.toContain('>Color</label>');
    expect(html).toContain('>Color</option>');
    expect(html).not.toContain('Top Margin');
    expect(html).not.toContain('Left Padding');
  });
});

describe('PresetItem notice', () => {
  const small = { label: 'Small print', styles: {} };
  const user = { kind: 'template', name: 'Invoice', catalogKey: 'letters' };
  const noticeOf = (users: (typeof user)[]) => {
    const state = new ThemeEditorState(
      { id: 't', name: 'T', documentStyles: {}, blockStylePresets: { 'Small Print': small } },
      [],
      undefined,
      { usage: { 'Small Print': users } },
    );
    return templateToHtml(renderPresetItem(state, state.presetRows[0]!, actions)).replace(
      /\s+/g,
      ' ',
    );
  };

  it('says what to do first when blocks use a preset the catalog cannot have', () => {
    // A new preset is refused while a block still uses this one.
    expect(noticeOf([user])).toContain(
      'first choose another preset, or none, for the blocks that use it, then make a new preset',
    );
  });

  it('says to make a new preset when no block uses it', () => {
    expect(noticeOf([])).toContain('cannot be used in a catalog: make a new preset instead');
  });
});

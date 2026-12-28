// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { ThemeEditorState, type ThemeData } from './ThemeEditorState.js';
import { inheritedStyle, type ResolvedTheme } from './inheritance.js';

const parks: ThemeData = {
  id: 'parks',
  name: 'Parks',
  documentStyles: { color: '#1f5130' },
  blockStylePresets: { heading: { label: 'Heading', styles: { color: '#1f5130' } } },
  inheritsFrom: [{ key: 'house', catalogKey: null }],
};

const resolved: ResolvedTheme = {
  chain: ['Parks', 'House'],
  theme: {
    documentStyles: { color: '#1f5130', fontSize: '10pt', fontFamily: { key: 'inter' } },
    pageSettings: { format: 'A5', orientation: 'landscape', margins: { top: 30 } },
    blockStylePresets: {
      heading: {
        label: 'Heading',
        styles: { color: '#1f5130', marginTop: '4pt', marginBottom: '8pt' },
      },
      muted: { label: 'Muted', styles: { color: '#666666' }, applicableTo: ['text'] },
    },
    spacingUnit: 6,
  },
  sources: {
    '/documentStyles/color': 0,
    '/documentStyles/fontSize': 1,
    '/documentStyles/fontFamily': 1,
    '/pageSettings/format': 1,
    '/pageSettings/orientation': 1,
    '/pageSettings/margins/top': 1,
    '/blockStylePresets/heading/label': 0,
    '/blockStylePresets/heading/styles/color': 0,
    '/blockStylePresets/heading/styles/marginTop': 1,
    '/blockStylePresets/heading/styles/marginBottom': 1,
    '/blockStylePresets/muted/label': 1,
    '/blockStylePresets/muted/styles/color': 1,
    '/spacingUnit': 1,
  },
};

const based = () => new ThemeEditorState(parks, [{ key: 'house', name: 'House' }], resolved);

describe('inheritedStyle', () => {
  const styles = resolved.theme.documentStyles;

  it('says what applies where the theme sets nothing, and which theme sets it', () => {
    expect(
      inheritedStyle(resolved, '/documentStyles', styles, parks.documentStyles, 'fontSize'),
    ).toEqual({ text: '10pt', from: 'House' });
    expect(
      inheritedStyle(resolved, '/documentStyles', styles, parks.documentStyles, 'fontFamily')?.text,
    ).toBe('inter');
  });

  it('is nothing for a value the theme sets, or that no theme sets', () => {
    expect(
      inheritedStyle(resolved, '/documentStyles', styles, parks.documentStyles, 'color'),
    ).toBeUndefined();
    expect(inheritedStyle(resolved, '/documentStyles', styles, {}, 'lineHeight')).toBeUndefined();
    expect(inheritedStyle(undefined, '/documentStyles', undefined, {}, 'color')).toBeUndefined();
  });

  it('lists only the sides that are inherited, and none under a shorthand of its own', () => {
    const heading = resolved.theme.blockStylePresets?.heading.styles;
    const at = '/blockStylePresets/heading/styles';
    expect(inheritedStyle(resolved, at, heading, {}, 'margin')?.text).toBe('top 4pt, bottom 8pt');
    expect(inheritedStyle(resolved, at, heading, { marginTop: '0pt' }, 'margin')?.text).toBe(
      'bottom 8pt',
    );
    expect(inheritedStyle(resolved, at, heading, { margin: '0pt' }, 'margin')).toBeUndefined();
  });
});

describe('a theme that inherits from others', () => {
  it('sends the whole list when it changes, and an empty one when the last is removed', () => {
    const state = based();
    expect(state.isDirty).toBe(false);
    state.addBase({ key: 'corporate', catalogKey: 'demo' });
    expect(state.computePatchPayload()).toEqual({
      inheritsFrom: [
        { key: 'house', catalogKey: null },
        { key: 'corporate', catalogKey: 'demo' },
      ],
    });
    state.removeBase(1);
    expect(state.computePatchPayload()).toEqual({});
    state.removeBase(0);
    expect(state.computePatchPayload()).toEqual({ inheritsFrom: [] });
  });

  it('keeps the order, which decides which one wins, and holds each theme once', () => {
    const state = based();
    state.addBase({ key: 'forms' });
    state.addBase({ key: 'house' });
    expect(state.bases.map((base) => base.key)).toEqual(['house', 'forms']);
    state.moveBase(1, 1);
    expect(state.bases.map((base) => base.key)).toEqual(['house', 'forms']);
    state.moveBase(1, -1);
    expect(state.bases.map((base) => base.key)).toEqual(['forms', 'house']);
    state.markSaved();
    state.moveBase(0, 1);
    expect(state.computePatchPayload()).toEqual({
      inheritsFrom: [{ key: 'house', catalogKey: null }, { key: 'forms' }],
    });
  });

  it('leaves a theme without bases as it was', () => {
    const state = new ThemeEditorState({ ...parks, inheritsFrom: undefined });
    expect(state.isDirty).toBe(false);
    state.updateName('Parks department');
    expect(state.computePatchPayload()).toEqual({ name: 'Parks department' });
  });

  it('shows nothing as inherited until a new base is saved and resolved', () => {
    const state = based();
    state.addBase({ key: 'corporate' });
    expect(state.resolved).toBeUndefined();
    expect(state.baseUnresolved).toBe(false);
    state.markSaved();
    state.setResolved(null);
    expect(state.baseUnresolved).toBe(true);
  });

  it('starts its own page settings on the inherited paper, and can drop them again', () => {
    const state = based();
    state.updateMargin('left', 12);
    expect(state.theme.pageSettings).toEqual({
      format: 'A5',
      orientation: 'landscape',
      margins: { left: 12 },
    });
    state.markSaved();
    state.clearPageSettings();
    expect(state.computePatchPayload()).toEqual({ clearPageSettings: true });
  });

  it('inherits the spacing unit until it has its own', () => {
    const state = based();
    expect(state.spacingUnit).toBe(6);
    state.updateSpacingUnit(4);
    expect(state.spacingUnit).toBe(4);
    expect(state.computePatchPayload()).toEqual({ spacingUnit: 4 });
  });

  it('lists the presets it only inherits, and changes one without copying its styles', () => {
    const state = based();
    expect(state.inheritedPresets.map(([name]) => name)).toEqual(['muted']);
    state.stylePreset('muted', 'Muted');
    expect(state.theme.blockStylePresets.muted).toEqual({ label: 'Muted', styles: {} });
    expect(state.inheritedPresets).toEqual([]);
  });

  it('waits for the inherited paper before it takes page settings of its own', () => {
    const state = based();
    state.addBase({ key: 'corporate' });
    expect(state.pageSettingsPending).toBe(true);
    state.updatePageSetting('orientation', 'portrait');
    state.updateMargin('top', 5);
    expect(state.theme.pageSettings).toBeUndefined();
    state.markSaved();
    state.setResolved(resolved);
    state.updatePageSetting('orientation', 'portrait');
    expect(state.theme.pageSettings).toEqual({ format: 'A5', orientation: 'portrait' });
    state.markSaved();
    state.clearPageSettings();
    expect(state.pageSettingsPending).toBe(true);
  });

  it('stores no margins of its own when no base sets the paper', () => {
    const state = new ThemeEditorState(parks, [], { ...resolved, sources: {} });
    state.updatePageSetting('format', 'Letter');
    expect(state.theme.pageSettings).toEqual({ format: 'Letter', orientation: 'portrait' });
  });

  it('turns an inherited border off, one side or all, and inherits it again', () => {
    const bordered = structuredClone(resolved);
    const styles = bordered.theme.blockStylePresets!.heading.styles as Record<string, unknown>;
    for (const side of ['Top', 'Right', 'Bottom', 'Left']) {
      styles[`border${side}`] = '1pt solid #000000';
      bordered.sources[`/blockStylePresets/heading/styles/border${side}`] = 1;
    }
    const state = new ThemeEditorState(parks, [], bordered);
    const own = () => state.theme.blockStylePresets.heading.styles as Record<string, unknown>;
    const none = { width: '1pt', style: 'none', color: '#000000' };
    const shown = state.presetBorder('heading')!;
    expect(shown.top.style).toBe('solid');

    state.updatePresetBorder('heading', { ...shown, top: none });
    expect(own()).toEqual({ color: '#1f5130', borderTop: '0pt none' });
    expect(state.presetBorder('heading')!.top.style).toBe('none');

    state.updatePresetBorder('heading', { top: none, right: none, bottom: none, left: none });
    expect(own().borderLeft).toBe('0pt none');

    state.clearPresetProperty('heading', 'border');
    expect(own()).toEqual({ color: '#1f5130' });
    expect(state.presetBorder('heading')!.top.style).toBe('solid');
  });

  it('reads a border written as one value, inherited or its own, as its four sides', () => {
    const bordered = structuredClone(resolved);
    const styles = bordered.theme.blockStylePresets!.heading.styles as Record<string, unknown>;
    styles.border = '1pt solid #000000';
    bordered.sources['/blockStylePresets/heading/styles/border'] = 1;
    const none = { width: '1pt', style: 'none', color: '#000000' };
    const off = { top: none, right: none, bottom: none, left: none };

    const inheriting = new ThemeEditorState(parks, [], bordered);
    const shown = inheriting.presetBorder('heading')!;
    expect([shown.top, shown.right, shown.bottom, shown.left].map((side) => side.style)).toEqual(
      Array(4).fill('solid'),
    );
    inheriting.updatePresetBorder('heading', off);
    expect(inheriting.theme.blockStylePresets.heading.styles).toEqual({
      color: '#1f5130',
      borderTop: '0pt none',
      borderRight: '0pt none',
      borderBottom: '0pt none',
      borderLeft: '0pt none',
    });

    const ownBorder = structuredClone(parks);
    ownBorder.blockStylePresets.heading.styles = { border: '2pt dashed #ff0000' };
    const own = new ThemeEditorState(ownBorder, [], bordered);
    const ownStyles = () => own.theme.blockStylePresets.heading.styles;
    expect(own.presetBorder('heading')!.left.style).toBe('dashed');
    own.updatePresetBorder('heading', { ...own.presetBorder('heading')!, top: none });
    expect(ownStyles()).toEqual({
      borderTop: '0pt none',
      borderRight: '2pt dashed #ff0000',
      borderBottom: '2pt dashed #ff0000',
      borderLeft: '2pt dashed #ff0000',
    });

    const cleared = new ThemeEditorState(ownBorder, [], bordered);
    cleared.clearPresetProperty('heading', 'border');
    expect(cleared.theme.blockStylePresets.heading.styles).toEqual({});
    expect(cleared.presetBorder('heading')!.top.style).toBe('solid');
  });

  it('stores a setting that is turned off, which replaces the inherited one', () => {
    const state = based();
    state.updatePresetStyle('heading', 'keepTogether', false, 'boolean');
    expect(state.theme.blockStylePresets.heading.styles).toHaveProperty('keepTogether', false);
    state.updatePresetStyle('heading', 'keepTogether', undefined, 'boolean');
    expect(state.theme.blockStylePresets.heading.styles).not.toHaveProperty('keepTogether');
  });
});

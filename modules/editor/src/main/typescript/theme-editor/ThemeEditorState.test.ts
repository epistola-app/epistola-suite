// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, it, expect, vi } from 'vitest';
import { ThemeEditorState, type ThemeData } from './ThemeEditorState.js';

function createTestTheme(overrides?: Partial<ThemeData>): ThemeData {
  return {
    id: 'test-theme',
    name: 'Test Theme',
    description: 'A test theme',
    documentStyles: { fontSize: '12pt', color: '#333' },
    pageSettings: {
      format: 'A4',
      orientation: 'portrait',
      margins: { top: 20, right: 20, bottom: 20, left: 20 },
    },
    blockStylePresets: {
      heading: {
        label: 'Heading',
        styles: { fontSize: '24pt', fontWeight: 'bold' },
        applicableTo: ['text'],
      },
    },
    ...overrides,
  };
}

describe('ThemeEditorState', () => {
  describe('initial state', () => {
    it('is not dirty initially', () => {
      const state = new ThemeEditorState(createTestTheme());
      expect(state.isDirty).toBe(false);
    });

    it('returns the theme data', () => {
      const data = createTestTheme();
      const state = new ThemeEditorState(data);
      expect(state.theme.name).toBe('Test Theme');
      expect(state.theme.id).toBe('test-theme');
    });

    it('deep-clones initial data so mutations do not affect original', () => {
      const data = createTestTheme();
      const state = new ThemeEditorState(data);
      state.updateName('Changed');
      expect(data.name).toBe('Test Theme');
    });
  });

  describe('basic info', () => {
    it('updateName marks dirty and fires change', () => {
      const state = new ThemeEditorState(createTestTheme());
      const handler = vi.fn();
      state.addEventListener('change', handler);

      state.updateName('New Name');
      expect(state.theme.name).toBe('New Name');
      expect(state.isDirty).toBe(true);
      expect(handler).toHaveBeenCalledTimes(1);
    });

    it('updateDescription to undefined clears it', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateDescription(undefined);
      expect(state.theme.description).toBeUndefined();
      expect(state.isDirty).toBe(true);
    });
  });

  describe('document styles', () => {
    it('updateDocumentStyle sets a value', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateDocumentStyle('fontFamily', 'Arial');
      expect(state.theme.documentStyles.fontFamily).toBe('Arial');
      expect(state.isDirty).toBe(true);
    });

    it('updateDocumentStyle removes a value when empty', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateDocumentStyle('color', undefined);
      expect('color' in state.theme.documentStyles).toBe(false);
    });

    it('updateDocumentStyle removes a value when empty string', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateDocumentStyle('color', '');
      expect('color' in state.theme.documentStyles).toBe(false);
    });

    it('updateDocumentStyle expands border to per-side keys', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateDocumentStyle(
        'border',
        {
          top: { width: '1pt', style: 'solid', color: '#000' },
          right: { width: '', style: 'none', color: '' },
          bottom: { width: '1pt', style: 'solid', color: '#000' },
          left: { width: '', style: 'none', color: '' },
        },
        'border',
      );
      expect(state.theme.documentStyles.borderTop).toBe('1pt solid #000');
      expect(state.theme.documentStyles.borderBottom).toBe('1pt solid #000');
      expect(state.theme.documentStyles.borderRight).toBeUndefined();
    });

    it('updateDocumentStyle expands spacing to individual keys', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateDocumentStyle(
        'margin',
        { top: '0px', right: '0px', bottom: '10px', left: '0px' },
        'spacing',
      );
      expect(state.theme.documentStyles.marginBottom).toBe('10px');
      expect(state.theme.documentStyles.margin).toBeUndefined();
    });
  });

  describe('block spacing', () => {
    it('sends the baseline margins it sets, and clears them when none is left', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateDefaultBlockStyle('marginBottom', '8pt');
      expect(state.computePatchPayload().defaultBlockStyles).toEqual({ marginBottom: '8pt' });
      state.markSaved();
      state.updateDefaultBlockStyle('marginBottom', undefined);
      expect(state.theme.defaultBlockStyles).toBeUndefined();
      expect(state.computePatchPayload().clearDefaultBlockStyles).toBe(true);
    });

    it('leaves an unchanged baseline out of the patch', () => {
      const state = new ThemeEditorState(
        createTestTheme({ defaultBlockStyles: { marginTop: '2sp' } }),
      );
      state.updateName('Renamed');
      const patch = state.computePatchPayload();
      expect(patch.defaultBlockStyles).toBeUndefined();
      expect(patch.clearDefaultBlockStyles).toBeUndefined();
    });
  });

  describe('page settings', () => {
    it('updatePageSetting creates page settings if missing', () => {
      const state = new ThemeEditorState(createTestTheme({ pageSettings: undefined }));
      state.updatePageSetting('format', 'Letter');
      expect(state.theme.pageSettings?.format).toBe('Letter');
    });

    it('updatePageSetting updates existing setting', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updatePageSetting('orientation', 'landscape');
      expect(state.theme.pageSettings?.orientation).toBe('landscape');
    });

    it('updateMargin updates a specific margin', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateMargin('top', 30);
      expect(state.theme.pageSettings?.margins.top).toBe(30);
      expect(state.theme.pageSettings?.margins.right).toBe(20);
    });

    it('updateMargin creates page settings if missing', () => {
      const state = new ThemeEditorState(createTestTheme({ pageSettings: undefined }));
      state.updateMargin('left', 15);
      expect(state.theme.pageSettings?.margins.left).toBe(15);
    });

    it('updateMargin with undefined deletes the side and leaves other sides untouched', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateMargin('top', undefined);
      const margins = state.theme.pageSettings?.margins;
      expect(margins).toBeDefined();
      expect(margins?.top).toBeUndefined();
      expect('top' in (margins as object)).toBe(false);
      expect(margins?.right).toBe(20);
      expect(margins?.bottom).toBe(20);
      expect(margins?.left).toBe(20);
      expect(state.isDirty).toBe(true);
    });
  });

  describe('presets', () => {
    it('stylePreset gives a preset a style of its own, once', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.stylePreset('quote', 'Quote');
      expect(state.theme.blockStylePresets.quote).toEqual({ label: 'Quote', styles: {} });
      state.stylePreset('heading', 'Other');
      expect(state.theme.blockStylePresets.heading.label).toBe('Heading');
    });

    it('lists the presets of the catalog and its own, with how each is styled and used', () => {
      const users = [{ kind: 'template', name: 'Invoice', catalogKey: 'letters' }];
      const state = new ThemeEditorState(createTestTheme(), [], undefined, {
        catalog: [
          { key: 'quote', name: 'Quote' },
          { key: 'callout', name: 'Callout', catalog: 'shared' },
        ],
        usage: { heading: users },
      });
      expect(state.presetRows).toMatchObject([
        { key: 'callout', status: 'unstyled', declared: true, catalog: 'shared', users: [] },
        { key: 'quote', status: 'unstyled', declared: true },
        { key: 'heading', name: 'Heading', status: 'styled', declared: false, users },
      ]);
      state.stylePreset('quote', 'Quote');
      expect(state.presetRows[1]).toMatchObject({ key: 'quote', status: 'styled' });
    });

    it('shows only the properties a preset sets, and those opened to be set', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.stylePreset('quote', 'Quote');
      state.updatePresetStyle('quote', 'marginTop', '2sp');
      expect(state.presetShows('quote', 'margin')).toBe(true);
      expect(state.presetShows('quote', 'padding')).toBe(false);

      state.openPresetProperty('quote', 'color');
      expect(state.presetShows('quote', 'color')).toBe(true);

      state.clearPresetProperty('quote', 'margin');
      state.clearPresetProperty('quote', 'color');
      expect(state.presetShows('quote', 'margin')).toBe(false);
      expect(state.presetShows('quote', 'color')).toBe(false);
      expect(state.theme.blockStylePresets.quote.styles).toEqual({});
    });

    it('removePreset removes a preset', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.removePreset('heading');
      expect(state.theme.blockStylePresets.heading).toBeUndefined();
    });

    it('updatePresetLabel updates the label', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updatePresetLabel('heading', 'Main Heading');
      expect(state.theme.blockStylePresets.heading.label).toBe('Main Heading');
    });

    it('updatePresetStyle sets a style value', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updatePresetStyle('heading', 'color', '#000');
      expect(state.theme.blockStylePresets.heading.styles.color).toBe('#000');
    });

    it('updatePresetStyle removes a style value when empty', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updatePresetStyle('heading', 'fontSize', undefined);
      expect('fontSize' in state.theme.blockStylePresets.heading.styles).toBe(false);
    });

    it('updatePresetStyle expands spacing to individual keys', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updatePresetStyle(
        'heading',
        'margin',
        {
          top: '10px',
          right: undefined,
          bottom: '16px',
          left: undefined,
        },
        'spacing',
      );
      const styles = state.theme.blockStylePresets.heading.styles as Record<string, unknown>;
      expect(styles.marginTop).toBe('10px');
      expect(styles.marginBottom).toBe('16px');
      expect(styles.marginRight).toBeUndefined(); // undefined sides not stored
      expect(styles.marginLeft).toBeUndefined();
      expect(styles.margin).toBeUndefined(); // compound key removed
    });

    it('updatePresetStyle expands padding to individual keys', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updatePresetStyle(
        'heading',
        'padding',
        {
          top: '8px',
          right: '12px',
          bottom: '8px',
          left: '12px',
        },
        'spacing',
      );
      const styles = state.theme.blockStylePresets.heading.styles as Record<string, unknown>;
      expect(styles.paddingTop).toBe('8px');
      expect(styles.paddingRight).toBe('12px');
      expect(styles.paddingBottom).toBe('8px');
      expect(styles.paddingLeft).toBe('12px');
      expect(styles.padding).toBeUndefined();
    });

    it('updatePresetStyle expands border to per-side shorthand keys', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updatePresetStyle(
        'heading',
        'border',
        {
          top: { width: '2pt', style: 'solid', color: '#000' },
          right: { width: '', style: 'none', color: '' },
          bottom: { width: '1pt', style: 'dashed', color: '#ccc' },
          left: { width: '', style: 'none', color: '' },
        },
        'border',
      );
      const styles = state.theme.blockStylePresets.heading.styles as Record<string, unknown>;
      expect(styles.borderTop).toBe('2pt solid #000');
      expect(styles.borderBottom).toBe('1pt dashed #ccc');
      expect(styles.borderRight).toBeUndefined();
      expect(styles.borderLeft).toBeUndefined();
    });

    it('updatePresetApplicableTo sets node types', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updatePresetApplicableTo('heading', ['text', 'container']);
      expect(state.theme.blockStylePresets.heading.applicableTo).toEqual(['text', 'container']);
    });

    it('updatePresetApplicableTo clears when empty', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updatePresetApplicableTo('heading', []);
      expect(state.theme.blockStylePresets.heading.applicableTo).toBeUndefined();
    });
  });

  describe('computePatchPayload', () => {
    it('returns empty object when nothing changed', () => {
      const state = new ThemeEditorState(createTestTheme());
      expect(state.computePatchPayload()).toEqual({});
    });

    it('includes name when changed', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateName('New Name');
      expect(state.computePatchPayload()).toEqual({ name: 'New Name' });
    });

    it('includes clearDescription when description removed', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateDescription(undefined);
      expect(state.computePatchPayload()).toEqual({ clearDescription: true });
    });

    it('includes documentStyles when changed', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateDocumentStyle('fontSize', '14pt');
      const patch = state.computePatchPayload();
      expect(patch.documentStyles).toEqual({ fontSize: '14pt', color: '#333' });
    });

    it('includes pageSettings when changed', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateMargin('top', 30);
      const patch = state.computePatchPayload();
      expect(patch.pageSettings).toBeDefined();
    });

    it('includes clearBlockStylePresets when all removed', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.removePreset('heading');
      expect(state.computePatchPayload()).toEqual({ clearBlockStylePresets: true });
    });

    it('includes blockStylePresets when changed', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updatePresetLabel('heading', 'Title');
      const patch = state.computePatchPayload();
      expect(patch.blockStylePresets).toBeDefined();
    });

    it('does not include unchanged fields', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateName('Changed');
      const patch = state.computePatchPayload();
      expect(patch.documentStyles).toBeUndefined();
      expect(patch.pageSettings).toBeUndefined();
      expect(patch.blockStylePresets).toBeUndefined();
    });
  });

  describe('markSaved', () => {
    it('resets dirty state', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateName('Changed');
      expect(state.isDirty).toBe(true);
      state.markSaved();
      expect(state.isDirty).toBe(false);
    });

    it('subsequent changes are dirty relative to saved state', () => {
      const state = new ThemeEditorState(createTestTheme());
      state.updateName('Changed');
      state.markSaved();
      state.updateName('Changed Again');
      expect(state.isDirty).toBe(true);
      expect(state.computePatchPayload()).toEqual({ name: 'Changed Again' });
    });
  });
});

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { describe, expect, it } from 'vitest';
import { isPresetKey, presetKey } from './presets.js';

describe('presetKey', () => {
  it.each([
    ['Sub Heading!!', 'sub-heading'],
    ['Café crème', 'cafe-creme'],
    ['2 columns', 'preset-2-columns'],
  ])('makes a key a catalog accepts of "%s"', (name, key) => {
    expect(presetKey(name, new Set())).toBe(key);
    expect(isPresetKey(key)).toBe(true);
  });

  it('numbers a key that is taken, and keeps a long one within the limit', () => {
    expect(presetKey('Callout', new Set(['callout', 'callout-2']))).toBe('callout-3');
    const long = 'a'.repeat(80);
    const second = presetKey(long, new Set([presetKey(long, new Set())!]))!;
    expect(isPresetKey(second)).toBe(true);
  });

  it('gives none for a name without letters or digits', () => {
    expect(presetKey('!!', new Set())).toBeUndefined();
  });
});

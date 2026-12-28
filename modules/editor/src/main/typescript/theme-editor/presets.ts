// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The presets a theme styles. Which presets exist is the catalog's to say; each of its themes gives
 * them their look, itself or from the themes it inherits from.
 */

/** A preset the theme's catalog has. */
export interface CatalogPreset {
  key: string;
  name: string;
  description?: string | null;
  /** The catalog it depends on that declares it; absent for its own. */
  catalog?: string | null;
}

/** A template or stencil with a block that uses a preset. */
export interface PresetUser {
  kind: string;
  name: string;
  catalogKey: string;
}

export interface PresetData {
  catalog?: CatalogPreset[] | null;
  usage?: Record<string, PresetUser[]> | null;
}

export type DeclarePreset = (preset: { key: string; name: string }) => Promise<CatalogPreset[]>;

/** One preset as the theme editor lists it. */
export interface PresetRow {
  key: string;
  name: string;
  description?: string | null;
  /** The catalog has it, so its templates can pick it. */
  declared: boolean;
  /** The catalog it depends on that declares it. */
  catalog?: string | null;
  /** Styled by this theme, only by a theme it inherits from, or by none. */
  status: 'styled' | 'inherited' | 'unstyled';
  users: PresetUser[];
}

const MAX_KEY_LENGTH = 50;

/** The key rule of a catalog's presets (`CatalogPreset.PRESET_KEY`). */
export function isPresetKey(key: string): boolean {
  return key.length <= MAX_KEY_LENGTH && /^[a-z][a-z0-9]*(?:-[a-z0-9]+)*$/.test(key);
}

/** The key for a preset called [name], not one of [taken]; undefined when the name has nothing to make one of. */
export function presetKey(name: string, taken: ReadonlySet<string>): string | undefined {
  const trimmed = (text: string, length: number) => text.slice(0, length).replace(/-+$/, '');
  const words = name
    .normalize('NFD')
    .replace(/\p{Diacritic}/gu, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '');
  if (!words) return undefined;
  const base = trimmed(/^[a-z]/.test(words) ? words : `preset-${words}`, MAX_KEY_LENGTH);
  let key = base;
  for (let i = 2; taken.has(key); i++) key = `${trimmed(base, MAX_KEY_LENGTH - 4)}-${i}`;
  return key;
}

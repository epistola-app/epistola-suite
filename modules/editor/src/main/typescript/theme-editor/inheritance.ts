// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * What a theme inherits from other themes, as the server resolved it. The theme editor
 * edits only what the theme sets itself; this says what applies where it sets nothing.
 */

import type { Theme } from '@epistola.app/epistola-catalog';
import type { ThemeData } from './ThemeEditorState.js';

/** A reference to a theme; without a catalogKey one of the same catalog. */
export interface BaseThemeRef {
  key: string;
  catalogKey?: string | null;
}

/** A theme this one can inherit from. */
export interface BaseThemeOption extends BaseThemeRef {
  name: string;
}

export function sameTheme(a: BaseThemeRef, b: BaseThemeRef): boolean {
  return a.key === b.key && (a.catalogKey ?? null) === (b.catalogKey ?? null);
}

/** The theme with what it inherits, and which theme each value came from. */
export interface ResolvedTheme {
  /** The names of the themes it was resolved from, the strongest first: the theme itself, then its bases. */
  chain: string[];
  theme: {
    documentStyles?: Record<string, unknown> | null;
    pageSettings?: Theme['pageSettings'] | null;
    blockStylePresets?: ThemeData['blockStylePresets'] | null;
    spacingUnit?: number | null;
    defaultBlockStyles?: Record<string, unknown> | null;
  };
  /** By JSON Pointer (`/documentStyles/color`), the index in [chain] of the theme that set the value. */
  sources: Record<string, number>;
}

export interface InheritedValue {
  text: string;
  /** The name of the theme that sets it. */
  from: string;
}

const SIDES = ['Top', 'Right', 'Bottom', 'Left'];

export function escapePointer(key: string): string {
  return key.replaceAll('~', '~0').replaceAll('/', '~1');
}

/** The name of the base theme that sets the value at [pointer], or undefined when none does. */
export function inheritedFrom(
  resolved: ResolvedTheme | undefined,
  pointer: string,
): string | undefined {
  const index = resolved?.sources[pointer];
  return index ? resolved?.chain[index] : undefined;
}

/**
 * What applies for style [key] where [own] sets nothing, or undefined when nothing is inherited.
 * A property with sides (`margin`) is the sides that are inherited.
 */
export function inheritedStyle(
  resolved: ResolvedTheme | undefined,
  pointer: string,
  styles: Record<string, unknown> | null | undefined,
  own: Record<string, unknown> | null | undefined,
  key: string,
): InheritedValue | undefined {
  // A shorthand of its own replaces every inherited side.
  if (own?.[key] != null) return undefined;
  const found = [key, ...SIDES.map((side) => key + side)]
    .filter((k) => styles?.[k] != null && own?.[k] == null)
    .map((k) => ({ k, from: inheritedFrom(resolved, `${pointer}/${escapePointer(k)}`) }))
    .filter((entry): entry is { k: string; from: string } => entry.from !== undefined);
  if (found.length === 0) return undefined;
  return {
    text: found
      .map(({ k }) =>
        k === key
          ? describe(styles?.[k])
          : `${k.slice(key.length).toLowerCase()} ${describe(styles?.[k])}`,
      )
      .join(', '),
    from: [...new Set(found.map((entry) => entry.from))].join(', '),
  };
}

function describe(value: unknown): string {
  if (value === null || typeof value !== 'object') return String(value);
  const ref = value as { key?: unknown; catalogKey?: unknown };
  if (typeof ref.key === 'string') {
    return typeof ref.catalogKey === 'string' ? `${ref.key} (${ref.catalogKey})` : ref.key;
  }
  return Object.values(value).map(describe).join(' ');
}

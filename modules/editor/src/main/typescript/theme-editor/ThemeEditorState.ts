// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * ThemeEditorState — Pure state management for the theme editor.
 *
 * EventTarget-based: fires 'change' events so Lit components react.
 * No Lit dependency — testable with plain unit tests.
 */

import type { BlockStylePreset, Theme } from '@epistola.app/epistola-catalog';
import {
  COMPOUND_STYLE_TYPES,
  DEFAULT_SPACING_UNIT,
  expandBorderToStyles,
  readBorderFromStyles,
  type BorderValue,
} from '../ui/inputs/style-inputs.js';
import {
  escapePointer,
  inheritedFrom,
  sameTheme,
  type BaseThemeOption,
  type BaseThemeRef,
  type ResolvedTheme,
} from './inheritance.js';
import type { CatalogPreset, PresetData, PresetRow } from './presets.js';

const SIDES = ['Top', 'Right', 'Bottom', 'Left'];

/** The keys the input of property [key] edits: itself, and its sides. */
function keysOf(key: string): string[] {
  return [key, ...SIDES.map((side) => key + side)];
}

const BORDER_KEYS = ['borderTop', 'borderRight', 'borderBottom', 'borderLeft'] as const;

/**
 * Writes the `border` shorthand of [styles] as the four sides it stands for; a side of its own wins, as in a
 * render. This editor writes sides only, but a theme written over MCP or REST, or imported, may hold it.
 */
function expandBorderShorthand(styles: Record<string, unknown>): void {
  if (styles.border == null) return;
  for (const key of BORDER_KEYS) styles[key] ??= styles.border;
  delete styles.border;
}

/** A side without a border, which replaces an inherited one. */
const NO_BORDER = '0pt none';

export interface ThemeData {
  id: string;
  name: string;
  description?: string;
  documentStyles: Record<string, unknown>;
  pageSettings?: Theme['pageSettings'];
  blockStylePresets: Record<string, BlockStylePreset>;
  spacingUnit?: number | null;
  /** Baseline margins of every flow block (`marginTop`/`marginBottom`); absent for the renderer's 6pt. */
  defaultBlockStyles?: Record<string, unknown> | null;
  /** The themes it inherits from, a later one winning. */
  inheritsFrom?: BaseThemeRef[] | null;
}

export class ThemeEditorState extends EventTarget {
  private _original: ThemeData;
  private _current: ThemeData;
  private _resolved?: ResolvedTheme | null;
  readonly baseOptions: BaseThemeOption[];
  private _catalogPresets: CatalogPreset[];
  private readonly _presets: PresetData;
  /** Properties opened for a preset that have no value yet, by preset. */
  private readonly _opened = new Map<string, Set<string>>();

  /**
   * [baseOptions] are the themes it can inherit from; [resolved] is the theme with what it inherits,
   * null when a base cannot be read, absent when it has none.
   */
  constructor(
    initial: ThemeData,
    baseOptions: BaseThemeOption[] = [],
    resolved?: ResolvedTheme | null,
    presets: PresetData = {},
  ) {
    super();
    this._original = structuredClone(initial);
    this._current = structuredClone(initial);
    this._resolved = resolved;
    this.baseOptions = baseOptions;
    this._presets = presets;
    this._catalogPresets = presets.catalog ?? [];
  }

  get theme(): Readonly<ThemeData> {
    return this._current;
  }

  get isDirty(): boolean {
    return JSON.stringify(this._current) !== JSON.stringify(this._original);
  }

  // -----------------------------------------------------------------------
  // Base themes
  // -----------------------------------------------------------------------

  /** The theme with what it inherits as last saved; undefined while the chosen bases are not saved yet. */
  get resolved(): ResolvedTheme | undefined {
    return this._basesChanged ? undefined : (this._resolved ?? undefined);
  }

  get baseUnresolved(): boolean {
    return this.bases.length > 0 && !this._basesChanged && this._resolved === null;
  }

  setResolved(resolved: ResolvedTheme | null | undefined): void {
    this._resolved = resolved;
  }

  /** The themes it inherits from, a later one winning. */
  get bases(): readonly BaseThemeRef[] {
    return this._current.inheritsFrom ?? [];
  }

  /** Adds a theme after the others, so it wins over them. */
  addBase(base: BaseThemeRef): void {
    if (this.bases.some((present) => sameTheme(present, base))) return;
    this._setBases([...this.bases, base]);
  }

  removeBase(index: number): void {
    this._setBases(this.bases.filter((_, i) => i !== index));
  }

  /** Swaps the theme at [index] with the one before it (-1) or after it (1). */
  moveBase(index: number, by: -1 | 1): void {
    const bases = [...this.bases];
    const [moved, other] = [bases[index], bases[index + by]];
    if (!moved || !other) return;
    bases[index + by] = moved;
    bases[index] = other;
    this._setBases(bases);
  }

  private _setBases(bases: BaseThemeRef[]): void {
    this._current.inheritsFrom = bases;
    this._fireChange();
  }

  /** The spacing unit that applies: its own, the inherited one, or the default. */
  get spacingUnit(): number {
    return this._current.spacingUnit ?? this.inheritedSpacingUnit ?? DEFAULT_SPACING_UNIT;
  }

  get inheritedSpacingUnit(): number | undefined {
    return inheritedFrom(this.resolved, '/spacingUnit')
      ? (this.resolved?.theme.spacingUnit ?? undefined)
      : undefined;
  }

  /** The page settings it inherits, while it sets none itself. */
  get inheritedPageSettings(): Theme['pageSettings'] | undefined {
    return inheritedFrom(this.resolved, '/pageSettings/format')
      ? (this.resolved?.theme.pageSettings ?? undefined)
      : undefined;
  }

  /**
   * Whether the paper it inherits is not known yet: its bases changed, or it dropped its own page
   * settings, and that is not saved. Page settings set now would start from the wrong paper.
   */
  get pageSettingsPending(): boolean {
    return (
      this.bases.length > 0 &&
      !this._current.pageSettings &&
      (this._basesChanged || this._original.pageSettings != null)
    );
  }

  /** The presets it has only from the themes it inherits from. */
  get inheritedPresets(): [string, BlockStylePreset][] {
    return Object.entries(this.resolved?.theme.blockStylePresets ?? {}).filter(
      ([name]) => !this._current.blockStylePresets[name] && !this._original.blockStylePresets[name],
    );
  }

  private get _basesChanged(): boolean {
    const original = this._original.inheritsFrom ?? [];
    return (
      this.bases.length !== original.length ||
      this.bases.some((base, i) => !sameTheme(base, original[i]!))
    );
  }

  // -----------------------------------------------------------------------
  // Basic info
  // -----------------------------------------------------------------------

  updateName(name: string): void {
    this._current.name = name;
    this._fireChange();
  }

  updateDescription(description: string | undefined): void {
    this._current.description = description;
    this._fireChange();
  }

  // -----------------------------------------------------------------------
  // Block spacing
  // -----------------------------------------------------------------------

  /** Sets one baseline block margin ([key] `marginTop` or `marginBottom`); undefined removes it. */
  updateDefaultBlockStyle(key: 'marginTop' | 'marginBottom', value: unknown): void {
    const next = { ...this._current.defaultBlockStyles };
    if (value === undefined || value === null || value === '') {
      delete next[key];
    } else {
      next[key] = value;
    }
    this._current.defaultBlockStyles = Object.keys(next).length > 0 ? next : undefined;
    this._fireChange();
  }

  // -----------------------------------------------------------------------
  // Document styles
  // -----------------------------------------------------------------------

  updateDocumentStyle(key: string, value: unknown, type?: string): void {
    const compound = type ? COMPOUND_STYLE_TYPES[type] : undefined;
    if (compound && value != null && typeof value === 'object') {
      compound.write(key, value, this._current.documentStyles);
    } else if (value === undefined || value === '' || value === null) {
      delete this._current.documentStyles[key];
    } else {
      this._current.documentStyles[key] = value;
    }
    this._fireChange();
  }

  // -----------------------------------------------------------------------
  // Page settings
  // -----------------------------------------------------------------------

  updatePageSetting(key: string, value: unknown): void {
    if (this.pageSettingsPending) return;
    this._current.pageSettings ??= this._firstPageSettings({
      margins: { top: 20, right: 20, bottom: 20, left: 20 },
    });
    (this._current.pageSettings as unknown as Record<string, unknown>)[key] = value;
    this._fireChange();
  }

  updateMargin(side: 'top' | 'right' | 'bottom' | 'left', value: number | undefined): void {
    if (this.pageSettingsPending) return;
    this._current.pageSettings ??= this.bases.length > 0 ? this._firstPageSettings() : {};
    const newMargins = { ...this._current.pageSettings.margins };
    if (value !== undefined && Number.isFinite(value)) {
      newMargins[side] = value;
    } else {
      delete newMargins[side];
    }
    this._current.pageSettings.margins = newMargins;
    this._fireChange();
  }

  /** Drops its own page settings, so that it inherits them again. */
  clearPageSettings(): void {
    this._current.pageSettings = undefined;
    this._fireChange();
  }

  /**
   * What its first page settings start from. A theme with page settings decides the paper, so that is
   * what it inherited. [defaults] are for a theme without bases only: with bases, a value it does not
   * set can still come from one of them.
   */
  private _firstPageSettings(
    defaults: NonNullable<Theme['pageSettings']> = {},
  ): NonNullable<Theme['pageSettings']> {
    const paper = {
      format: this.inheritedPageSettings?.format ?? 'A4',
      orientation: this.inheritedPageSettings?.orientation ?? 'portrait',
    } as const;
    return this.bases.length > 0 ? paper : { ...paper, ...defaults };
  }

  // -----------------------------------------------------------------------
  // Spacing unit
  // -----------------------------------------------------------------------

  updateSpacingUnit(value: number | null): void {
    this._current.spacingUnit = value;
    this._fireChange();
  }

  // -----------------------------------------------------------------------
  // Presets
  // -----------------------------------------------------------------------

  /** Every preset it can style: the catalog's, by name, then those only this theme or its bases have. */
  get presetRows(): PresetRow[] {
    const own = this._current.blockStylePresets;
    const inherited = new Map(this.inheritedPresets);
    const row = (key: string, preset?: CatalogPreset): PresetRow => ({
      key,
      name: preset?.name || own[key]?.label || inherited.get(key)?.label || key,
      description: preset?.description,
      declared: preset !== undefined,
      catalog: preset?.catalog,
      status: own[key] ? 'styled' : inherited.has(key) ? 'inherited' : 'unstyled',
      users: this._presets.usage?.[key] ?? [],
    });
    const declared = new Set(this._catalogPresets.map((preset) => preset.key));
    return [
      ...this._catalogPresets
        .map((preset) => row(preset.key, preset))
        .sort((a, b) => a.name.localeCompare(b.name)),
      ...[...Object.keys(own), ...inherited.keys()]
        .filter((key) => !declared.has(key))
        .map((key) => row(key)),
    ];
  }

  /** The catalog has presets of its own, so its templates can pick only those. */
  get catalogHasPresets(): boolean {
    return this._catalogPresets.length > 0;
  }

  setCatalogPresets(presets: CatalogPreset[]): void {
    this._catalogPresets = presets;
  }

  /** Gives preset [key] a style of this theme's own; what it leaves out is still inherited. */
  stylePreset(key: string, label: string): void {
    if (this._current.blockStylePresets[key]) return;
    this._current.blockStylePresets[key] = {
      label: this.resolved?.theme.blockStylePresets?.[key]?.label ?? label,
      styles: {},
    };
    this._fireChange();
  }

  removePreset(name: string): void {
    delete this._current.blockStylePresets[name];
    this._opened.delete(name);
    this._fireChange();
  }

  /** Whether preset [name] sets property [key] itself, or it was opened to be set. */
  presetSets(name: string, key: string): boolean {
    const styles = this._current.blockStylePresets[name]?.styles as
      | Record<string, unknown>
      | undefined;
    return (
      this._opened.get(name)?.has(key) === true || keysOf(key).some((k) => styles?.[k] != null)
    );
  }

  /** Whether the editor shows property [key] of preset [name]: it sets it, or inherits it. */
  presetShows(name: string, key: string): boolean {
    const inherited = this.resolved?.theme.blockStylePresets?.[name]?.styles as
      | Record<string, unknown>
      | undefined;
    return this.presetSets(name, key) || keysOf(key).some((k) => inherited?.[k] != null);
  }

  /** Shows the input of property [key] of preset [name], which has no value yet. */
  openPresetProperty(name: string, key: string): void {
    const opened = this._opened.get(name) ?? new Set();
    this._opened.set(name, opened.add(key));
  }

  /** Drops property [key] from preset [name], so that it inherits it or has none. */
  clearPresetProperty(name: string, key: string): void {
    this._opened.get(name)?.delete(key);
    const styles = this._current.blockStylePresets[name]?.styles as
      | Record<string, unknown>
      | undefined;
    if (!styles) return;
    for (const k of keysOf(key)) delete styles[k];
    this._fireChange();
  }

  /** The styles a text with preset [name] is shown in: the document's, then the preset's, inherited ones first. */
  presetSample(name: string): Record<string, unknown> {
    const inherited = this.resolved?.theme;
    return {
      ...inherited?.documentStyles,
      ...this._current.documentStyles,
      ...inherited?.blockStylePresets?.[name]?.styles,
      ...this._current.blockStylePresets[name]?.styles,
    };
  }

  updatePresetLabel(name: string, label: string): void {
    const preset = this._current.blockStylePresets[name];
    if (!preset) return;
    preset.label = label;
    this._fireChange();
  }

  updatePresetStyle(name: string, key: string, value: unknown, type?: string): void {
    const preset = this._current.blockStylePresets[name];
    if (!preset) return;
    const styles = preset.styles as Record<string, unknown>;

    const compound = type ? COMPOUND_STYLE_TYPES[type] : undefined;
    if (compound && value != null && typeof value === 'object') {
      compound.write(key, value, styles);
    } else if (value === undefined || value === '' || value === null) {
      delete styles[key];
    } else {
      styles[key] = value;
    }
    this._fireChange();
  }

  /** The border preset [name] shows: per side its own, else the inherited one. */
  presetBorder(name: string): BorderValue | undefined {
    const inherited = this.resolved?.theme.blockStylePresets?.[name]?.styles ?? {};
    const pointer = `/blockStylePresets/${escapePointer(name)}/styles`;
    const styles = { ...this._current.blockStylePresets[name]?.styles } as Record<string, unknown>;
    expandBorderShorthand(styles);
    for (const key of BORDER_KEYS) {
      const from = [key, 'border'].find((k) => inheritedFrom(this.resolved, `${pointer}/${k}`));
      if (styles[key] == null && from) styles[key] = inherited[from];
    }
    return readBorderFromStyles(styles);
  }

  /**
   * Sets the sides of preset [name]'s border that differ from what it shows. A side set to none is
   * stored as such while the theme has bases: without a value, the inherited border would apply.
   */
  updatePresetBorder(name: string, value: BorderValue): void {
    const preset = this._current.blockStylePresets[name];
    if (!preset) return;
    const styles = preset.styles as Record<string, unknown>;
    const next: Record<string, unknown> = {};
    expandBorderToStyles(value, next);
    const shown: Record<string, unknown> = {};
    const border = this.presetBorder(name);
    if (border) expandBorderToStyles(border, shown);
    expandBorderShorthand(styles);
    for (const key of BORDER_KEYS) {
      if (next[key] === shown[key]) continue;
      if (next[key] != null) styles[key] = next[key];
      else if (this.bases.length > 0) styles[key] = NO_BORDER;
      else delete styles[key];
    }
    this._fireChange();
  }

  updatePresetApplicableTo(name: string, types: string[]): void {
    const preset = this._current.blockStylePresets[name];
    if (!preset) return;
    preset.applicableTo = types.length > 0 ? types : undefined;
    this._fireChange();
  }

  // -----------------------------------------------------------------------
  // Patch payload
  // -----------------------------------------------------------------------

  /**
   * Computes the minimal PATCH body — only changed fields.
   */
  computePatchPayload(): Record<string, unknown> {
    const patch: Record<string, unknown> = {};

    if (this._current.name !== this._original.name) {
      patch.name = this._current.name;
    }

    if (this._current.description !== this._original.description) {
      if (this._current.description === undefined || this._current.description === '') {
        patch.clearDescription = true;
      } else {
        patch.description = this._current.description;
      }
    }

    if (
      JSON.stringify(this._current.documentStyles) !== JSON.stringify(this._original.documentStyles)
    ) {
      patch.documentStyles = this._current.documentStyles;
    }

    if (
      JSON.stringify(this._current.pageSettings) !== JSON.stringify(this._original.pageSettings)
    ) {
      if (this._current.pageSettings) {
        patch.pageSettings = this._current.pageSettings;
      } else {
        patch.clearPageSettings = true;
      }
    }

    if (
      JSON.stringify(this._current.blockStylePresets) !==
      JSON.stringify(this._original.blockStylePresets)
    ) {
      if (Object.keys(this._current.blockStylePresets).length === 0) {
        patch.clearBlockStylePresets = true;
      } else {
        patch.blockStylePresets = this._current.blockStylePresets;
      }
    }

    if (this._current.spacingUnit !== this._original.spacingUnit) {
      if (this._current.spacingUnit == null) {
        patch.clearSpacingUnit = true;
      } else {
        patch.spacingUnit = this._current.spacingUnit;
      }
    }

    if (
      JSON.stringify(this._current.defaultBlockStyles ?? null) !==
      JSON.stringify(this._original.defaultBlockStyles ?? null)
    ) {
      if (this._current.defaultBlockStyles == null) {
        patch.clearDefaultBlockStyles = true;
      } else {
        patch.defaultBlockStyles = this._current.defaultBlockStyles;
      }
    }

    // The whole list; an empty one removes them.
    if (this._basesChanged) patch.inheritsFrom = this.bases;

    return patch;
  }

  /**
   * Marks [saved], the theme as it was sent, as what is stored: what changed since is still dirty.
   */
  markSaved(saved: Readonly<ThemeData> = this._current): void {
    this._original = structuredClone(saved);
  }

  // -----------------------------------------------------------------------
  // Internal
  // -----------------------------------------------------------------------

  private _fireChange(): void {
    this.dispatchEvent(new Event('change'));
  }
}

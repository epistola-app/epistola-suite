// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * A standard text as the text page edits it (ADR 0059): its wordings, its placeholders and its
 * roles, and the conversions between wording as saved (placeholders by id) and as the editor holds
 * it (each chip carrying its definition). `text-editor-lib.ts` re-exports what pages use.
 */

import type { PlaceholderFormat } from './prosemirror/textContentSchema.js';
import type { JsonValue } from './schema-editor/types.js';

/** The attribute that names a wording's language (`TextFields.LOCALE`). */
export const LOCALE = 'system.locale';

/**
 * One wording of a text: the attributes that pick it (its language as `system.locale`, BCP 47) and
 * its content, a text-content-v1 document.
 */
export interface TextAlternative {
  attributes: Record<string, string>;
  content: JsonValue | null;
}

/** One placeholder of a text: a value (a role and an expression over it) or a blank (neither). */
export interface TextPlaceholder {
  id: string;
  label: string;
  expression?: string | null;
  format?: PlaceholderFormat | null;
  optional?: boolean | null;
  role?: string | null;
}

/** An object a text's values are read from: what a person calls it, and its data type. */
export interface TextRole {
  label: string;
  type: { $ref: string };
}

/** What a text says, as the editor gives it to be saved. */
export interface TextWording {
  alternatives: TextAlternative[];
  placeholders: TextPlaceholder[];
}

/** A BCP 47 tag as the contract takes one (`nl`, `nl-NL`, `zh-Hant-TW`): `TextResource.LANGUAGE_PATTERN`. */
export const LANGUAGE_PATTERN = /^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*$/;

/** [tag] as a person names the language in [locale] (`nl` is "Dutch"); the tag itself when it has no name. */
export function languageName(tag: string, locale?: string): string {
  try {
    const name = new Intl.DisplayNames(locale ? [locale] : undefined, { type: 'language' }).of(tag);
    if (!name || name.toLowerCase() === tag.toLowerCase()) return tag;
    return name.charAt(0).toLocaleUpperCase(locale) + name.slice(1);
  } catch {
    return tag;
  }
}

/** The language that picks [alternative]. */
export function languageOf(alternative: Pick<TextAlternative, 'attributes'>): string {
  return alternative.attributes[LOCALE] ?? '';
}

/** [alternative]'s attributes other than its language, as `key=value`, for its tab. */
export function otherAttributes(alternative: Pick<TextAlternative, 'attributes'>): string {
  return Object.entries(alternative.attributes)
    .filter(([key]) => key !== LOCALE)
    .map(([key, value]) => `${key}=${value}`)
    .join(', ');
}

export type Json = Record<string, unknown>;

/** [content] with each placeholder's definition from [defined] on its chip, for the editor. */
export function withDefinitions(
  content: unknown,
  defined: ReadonlyMap<string, TextPlaceholder>,
): unknown {
  if (Array.isArray(content)) return content.map((node) => withDefinitions(node, defined));
  if (!content || typeof content !== 'object') return content;
  const node = content as Json;
  if (node.type === 'field') {
    const id = String((node.attrs as Json | undefined)?.id ?? '');
    const placeholder = defined.get(id);
    return { ...node, attrs: { ...placeholder, id, label: placeholder?.label ?? id } };
  }
  return Object.fromEntries(
    Object.entries(node).map(([key, value]) => [
      key,
      key === 'content' ? withDefinitions(value, defined) : value,
    ]),
  );
}

/** [content] as it is saved: each placeholder by its id only. */
export function withIdsOnly(content: unknown): unknown {
  if (Array.isArray(content)) return content.map(withIdsOnly);
  if (!content || typeof content !== 'object') return content;
  const node = content as Json;
  if (node.type === 'field')
    return { ...node, attrs: { id: (node.attrs as Json | undefined)?.id ?? null } };
  return Object.fromEntries(
    Object.entries(node).map(([key, value]) => [
      key,
      key === 'content' ? withIdsOnly(value) : value,
    ]),
  );
}

/** Each placeholder chip of [content], with what it carries, in document order. */
export function chipsIn(content: unknown, out: Json[] = []): Json[] {
  if (Array.isArray(content)) content.forEach((node) => chipsIn(node, out));
  else if (content && typeof content === 'object') {
    const node = content as Json;
    if (node.type === 'field' && node.attrs) out.push(node.attrs as Json);
    chipsIn(node.content, out);
  }
  return out;
}

/** What [attrs], a chip's attributes, define, with nothing empty in it. */
export function definitionOf(attrs: Json): TextPlaceholder {
  const placeholder: TextPlaceholder = {
    id: String(attrs.id),
    label: String(attrs.label ?? attrs.id),
  };
  if (typeof attrs.expression === 'string' && attrs.expression)
    placeholder.expression = attrs.expression;
  if (typeof attrs.role === 'string' && attrs.role) placeholder.role = attrs.role;
  if (attrs.format && typeof attrs.format === 'object')
    placeholder.format = attrs.format as PlaceholderFormat;
  if (attrs.optional === true) placeholder.optional = true;
  return placeholder;
}

/** Whether [content] holds anything: text, or a placeholder. */
export function hasContent(content: JsonValue | null): boolean {
  if (!content || typeof content !== 'object') return false;
  if (Array.isArray(content)) return content.some(hasContent);
  const node = content as Record<string, JsonValue>;
  if (node.type === 'field') return true;
  if (typeof node.text === 'string' && node.text.trim().length > 0) return true;
  return hasContent(node.content ?? null);
}

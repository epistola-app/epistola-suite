// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The detail panel's rules for the selected field's type (text, numbers, lists, objects), and the
 * keywords kept on it that the panel cannot edit.
 */

import { html, nothing } from 'lit';
import type {
  ArrayField,
  JsonObject,
  JsonValue,
  ObjectField,
  BindingCandidate,
  OfferableText,
  OfferableTextRole,
  PrimitiveField,
  SchemaField,
  SchemaFieldUpdate,
  StringFormat,
  TextCatalog,
  TextOffer,
  TextSource,
} from '../types.js';
import { ANY_TEXT_CATALOG, TEXT_OFFERS_KEYWORD } from '../types.js';
import { TEXT_FIELD_KEYWORDS } from '../schema/schema-keywords.js';
import { pathToErrorId } from '../validation-display.js';
import type { SchemaUiState } from './SchemaSection.js';

/**
 * String format options. Date and date-time are first-class field types (see
 * FIELD_TYPES), not string formats, so only the non-date formats appear here.
 */
const STRING_FORMATS: Array<{ value: StringFormat | ''; label: string }> = [
  { value: '', label: 'None' },
  { value: 'email', label: 'Email' },
  { value: 'uri', label: 'URI' },
  { value: 'uuid', label: 'UUID' },
];

export function renderTypeConstraints(
  field: SchemaField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  if (field.type === 'string') {
    return renderStringConstraints(field, uiState, emitUpdate);
  }
  if (field.type === 'number' || field.type === 'integer') {
    return renderNumericConstraints(field, uiState, emitUpdate);
  }
  if (field.type === 'array') {
    return renderArrayConstraints(field, uiState, emitUpdate);
  }
  if (field.type === 'object') {
    return renderObjectConstraints(field, uiState, emitUpdate);
  }
  if (field.type === 'richTextFields') {
    return renderTextFieldConstraints(field, uiState, emitUpdate);
  }
  if ((field.type === 'richTextBlock' || field.type === 'richTextInline') && uiState.textFields) {
    // The plain rich-text types offer no standard texts; someone looking for them is told where they are.
    return html`<p class="dc-detail-hint" data-testid="dc-texts-elsewhere">
      To let people pick standard texts for this field, change its type to Rich text with standard
      texts.
    </p>`;
  }
  return nothing;
}

// =============================================================================
// Rich text with standard texts
// =============================================================================

/** The strings of [raw] (a list), each once. */
function stringsOf(raw: unknown): string[] {
  return Array.isArray(raw)
    ? [...new Set(raw.filter((s): s is string => typeof s === 'string'))]
    : [];
}

/** What [field] offers; null when it offers no standard texts. A source it cannot read is left out. */
function textOfferOf(field: SchemaField): TextOffer | null {
  const raw = field.extraKeywords?.[TEXT_OFFERS_KEYWORD];
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const sources = (raw as JsonObject).sources;
  const rolesRaw = (raw as JsonObject).roles;
  const roles =
    rolesRaw && typeof rolesRaw === 'object' && !Array.isArray(rolesRaw)
      ? Object.fromEntries(
          Object.entries(rolesRaw).filter((e): e is [string, string] => typeof e[1] === 'string'),
        )
      : {};
  const bound = Object.keys(roles).length > 0 ? { roles } : {};
  if (!Array.isArray(sources)) return { sources: [], ...bound };
  return {
    ...bound,
    sources: sources
      .filter((s): s is JsonObject => !!s && typeof s === 'object' && !Array.isArray(s))
      .map((s) => ({
        ...(typeof s.catalog === 'string' ? { catalog: s.catalog } : {}),
        ...(Array.isArray(s.texts) ? { texts: stringsOf(s.texts) } : {}),
        ...(Array.isArray(s.tags) ? { tags: stringsOf(s.tags) } : {}),
      })),
  };
}

/**
 * Whether [offer] takes the text [key] carrying [tags] of the catalog [catalog] (null for the
 * template's own), as `textOfferTakes` of the contract's npm module decides: a source of its catalog,
 * or of every catalog, that lists it, takes one of its tags, or names neither.
 */
export function offerTakes(
  offer: TextOffer,
  catalog: string | null,
  key: string,
  tags: readonly string[],
): boolean {
  return offer.sources.some(
    (source) =>
      (source.catalog === ANY_TEXT_CATALOG || (source.catalog ?? null) === catalog) &&
      ((!source.texts?.length && !source.tags?.length) ||
        (source.texts ?? []).includes(key) ||
        (source.tags ?? []).some((tag) => tags.includes(tag))),
  );
}

/** [text] split on commas and lines, trimmed, each once. */
function listOf(text: string): string[] {
  return [
    ...new Set(
      text
        .split(/[\n,]/)
        .map((s) => s.trim())
        .filter((s) => s !== ''),
    ),
  ];
}

/** The most sources an offer may have (`text-offer-v1.json`). */
const MAX_TEXT_SOURCES = 20;

/** The texts a source of [catalog] can take: of the template's own catalog, of the alias, or of every one. */
function textsIn(catalog: string | undefined, texts: OfferableText[]): OfferableText[] {
  if (catalog === ANY_TEXT_CATALOG) return texts;
  return texts.filter((t) => t.catalog === (catalog ?? null));
}

/**
 * What a rich-text field offers (ADR 0059, rule 2): a union of sources. Each names a catalog (this
 * one, one it declares, or this one and every one it declares) and takes the texts it lists and those
 * carrying one of its tags, or every text of it when it names neither. This catalog is offered only
 * when a source names it, and a text with wording in the letter's language. Each role the offered
 * texts read is bound to where its object is in the data; a role left unbound makes its values
 * blanks for the person to fill in.
 *
 * With the texts at hand, keys and tags are chosen from them and what the field then offers is
 * listed; without, they are typed.
 */
function renderTextFieldConstraints(
  field: PrimitiveField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const offer = textOfferOf(field);
  const readOnly = uiState.readOnly;
  const update = (next: TextOffer | null) => emitUpdate({ textOffer: next });
  return html`
    <div class="dc-detail-section-label">Standard texts</div>
    <div class="dc-detail-row">
      <label class="dc-form-checkbox-label">
        <input
          type="checkbox"
          class="ep-checkbox"
          data-testid="dc-offers-texts"
          .checked=${offer !== null}
          ?disabled=${readOnly}
          @change=${(e: Event) =>
            update((e.target as HTMLInputElement).checked ? { sources: [{}] } : null)}
        />
        Offers standard texts
      </label>
    </div>
    ${
      offer === null
        ? nothing
        : html`
            ${offer.sources.map((_, index) => renderSource(offer, index, uiState, update))}
            ${
              readOnly || offer.sources.length >= MAX_TEXT_SOURCES
                ? nothing
                : html`<button
                    type="button"
                    class="ep-btn ep-btn-outline ep-btn-sm dc-offer-add-source"
                    data-testid="dc-offer-add-source"
                    @click=${() => update({ ...offer, sources: [...offer.sources, {}] })}
                  >
                    + Add a source
                  </button>`
            }
            <p class="dc-detail-hint">
              Each source takes texts from one catalog: those it lists and those with one of its
              tags, or every text when it names neither. This catalog's texts are offered only when
              a source names it.
            </p>
            ${renderRoleBindings(field, offer, uiState, update)}
            ${uiState.texts ? renderOffered(offer, uiState.texts, uiState) : nothing}
          `
    }
  `;
}

/** One source of [offer], at [index]: its catalog, the texts it lists and its tags. */
function renderSource(
  offer: TextOffer,
  index: number,
  uiState: SchemaUiState,
  update: (next: TextOffer) => void,
): unknown {
  const source = offer.sources[index] as TextSource;
  const readOnly = uiState.readOnly;
  const change = (next: TextSource) =>
    update({ ...offer, sources: offer.sources.map((s, i) => (i === index ? next : s)) });
  const remove = () => update({ ...offer, sources: offer.sources.filter((_, i) => i !== index) });
  const keys = source.texts ?? [];
  const tags = source.tags ?? [];
  return html`
    <div class="dc-offer-source" data-testid="dc-offer-source">
      <div class="dc-offer-source-head">
        <span class="dc-detail-label">From</span>
        ${
          readOnly || offer.sources.length === 1
            ? nothing
            : html`<button
                type="button"
                class="ep-btn ep-btn-outline ep-btn-sm"
                data-testid="dc-offer-remove-source"
                aria-label="Remove this source"
                @click=${remove}
              >
                Remove source
              </button>`
        }
      </div>
      ${renderSourceCatalog(source, uiState, change)}
      ${
        uiState.texts
          ? renderSourceChoice(source, uiState.texts, uiState, change)
          : renderSourceTyped(source, uiState, change)
      }
      ${
        keys.length === 0 && tags.length === 0
          ? html`<p class="dc-detail-hint" data-testid="dc-offer-every-text">
              Neither texts nor tags: every text of
              ${source.catalog === ANY_TEXT_CATALOG ? 'these catalogs' : 'this catalog'} is offered.
            </p>`
          : nothing
      }
    </div>
  `;
}

/** The catalog a source names: chosen from those it can name, or typed as an alias without them. */
function renderSourceCatalog(
  source: TextSource,
  uiState: SchemaUiState,
  change: (next: TextSource) => void,
): unknown {
  const set = (catalog: string) => {
    const { catalog: _old, ...rest } = source;
    change(catalog ? { ...rest, catalog } : rest);
  };
  const catalogs = uiState.textCatalogs;
  if (!catalogs) {
    return html`<input
      class="ep-input dc-detail-input"
      data-testid="dc-offer-catalog"
      maxlength="50"
      aria-label="Catalog alias; empty for this catalog, * for this and every catalog it depends on"
      placeholder="this catalog"
      .value=${source.catalog ?? ''}
      ?disabled=${uiState.readOnly}
      @change=${(e: Event) => set((e.target as HTMLInputElement).value.trim())}
    />`;
  }
  const own = catalogs.find((c) => c.alias === null);
  const declared = catalogs.filter((c): c is TextCatalog & { alias: string } => c.alias !== null);
  const known =
    source.catalog === undefined ||
    source.catalog === ANY_TEXT_CATALOG ||
    declared.some((c) => c.alias === source.catalog);
  return html`<select
    class="ep-select dc-detail-select"
    data-testid="dc-offer-catalog"
    aria-label="Catalog"
    ?disabled=${uiState.readOnly}
    @change=${(e: Event) => set((e.target as HTMLSelectElement).value)}
  >
    <option value="" ?selected=${source.catalog === undefined}>
      This catalog${own ? ` (${own.name})` : ''}
    </option>
    ${declared.map(
      (c) =>
        html`<option value=${c.alias} ?selected=${source.catalog === c.alias}>
          ${c.name} (${c.alias})
        </option>`,
    )}
    <option value=${ANY_TEXT_CATALOG} ?selected=${source.catalog === ANY_TEXT_CATALOG}>
      This catalog and every catalog it depends on
    </option>
    ${
      known
        ? nothing
        : html`<option value=${source.catalog} selected>
            ${source.catalog} (not a catalog this one depends on)
          </option>`
    }
  </select>`;
}

/** One chosen key or tag, with a button that takes it out of the source. */
function renderOfferChip(
  label: string,
  title: string,
  readOnly: boolean,
  remove: () => void,
): unknown {
  return html`<span class="dc-offer-chip" title=${title}>
    ${label}
    ${
      readOnly
        ? nothing
        : html`<button
            type="button"
            class="dc-offer-chip-remove"
            aria-label=${`Remove ${label}`}
            @click=${remove}
          >
            ×
          </button>`
    }
  </span>`;
}

/** A choice that adds what is chosen and goes back to saying what it adds. */
function renderOfferAdd(
  testId: string,
  prompt: string,
  options: Array<{ value: string; label: string }>,
  add: (value: string) => void,
): unknown {
  if (options.length === 0) return nothing;
  return html`<select
    class="ep-select dc-detail-select dc-offer-add"
    data-testid=${testId}
    aria-label=${prompt}
    @change=${(e: Event) => {
      const select = e.target as HTMLSelectElement;
      const value = select.value;
      select.value = '';
      if (value) add(value);
    }}
  >
    <option value="">+ ${prompt}</option>
    ${options.map((o) => html`<option value=${o.value}>${o.label}</option>`)}
  </select>`;
}

/** A source's texts and tags, chosen from the texts of its catalog. */
function renderSourceChoice(
  source: TextSource,
  texts: OfferableText[],
  uiState: SchemaUiState,
  change: (next: TextSource) => void,
): unknown {
  const readOnly = uiState.readOnly;
  const inScope = textsIn(source.catalog, texts);
  const keys = source.texts ?? [];
  const tags = source.tags ?? [];
  const byKey = new Map(inScope.map((t) => [t.key, t]));
  const tagCount = new Map<string, number>();
  for (const text of inScope) {
    for (const tag of text.tags) tagCount.set(tag, (tagCount.get(tag) ?? 0) + 1);
  }
  const textsToAdd = [...new Map(inScope.map((t) => [t.key, t])).values()]
    .filter((t) => !keys.includes(t.key))
    .sort((a, b) => a.name.localeCompare(b.name))
    .map((t) => ({ value: t.key, label: `${t.name} (${t.key})` }));
  const tagsToAdd = [...tagCount.keys()]
    .filter((tag) => !tags.includes(tag))
    .sort((a, b) => a.localeCompare(b))
    .map((tag) => {
      const count = tagCount.get(tag) ?? 0;
      return { value: tag, label: `${tag} (${count} ${count === 1 ? 'text' : 'texts'})` };
    });
  return html`
    ${
      inScope.length === 0
        ? html`<p class="dc-detail-hint" data-testid="dc-offer-none">
            This catalog has no standard texts yet. Add them under Standard texts.
          </p>`
        : nothing
    }
    <div class="dc-detail-row">
      <span class="dc-detail-label">Texts</span>
      <div class="dc-offer-chips" data-testid="dc-offered-texts">
        ${keys.map((key) =>
          renderOfferChip(
            byKey.get(key)?.name ?? key,
            byKey.has(key) ? key : `${key}: there is no such text here`,
            readOnly,
            () => change({ ...source, texts: keys.filter((k) => k !== key) }),
          ),
        )}
        ${
          readOnly
            ? nothing
            : renderOfferAdd('dc-offer-add-text', 'Add a text', textsToAdd, (key) =>
                change({ ...source, texts: [...keys, key] }),
              )
        }
      </div>
    </div>
    <div class="dc-detail-row">
      <span class="dc-detail-label">Tagged</span>
      <div class="dc-offer-chips" data-testid="dc-offered-tags">
        ${tags.map((tag) =>
          renderOfferChip(
            tag,
            tagCount.has(tag) ? tag : `${tag}: no text here has this tag yet`,
            readOnly,
            () => change({ ...source, tags: tags.filter((t) => t !== tag) }),
          ),
        )}
        ${
          readOnly
            ? nothing
            : renderOfferAdd('dc-offer-add-tag', 'Add a tag', tagsToAdd, (tag) =>
                change({ ...source, tags: [...tags, tag] }),
              )
        }
      </div>
    </div>
  `;
}

/** A source's texts and tags, typed: without the texts at hand. */
function renderSourceTyped(
  source: TextSource,
  uiState: SchemaUiState,
  change: (next: TextSource) => void,
): unknown {
  return html`
    <div class="dc-detail-row">
      <label class="dc-detail-label">Texts</label>
      <input
        class="ep-input dc-detail-input"
        data-testid="dc-offered-texts"
        maxlength="2000"
        aria-label="Text keys, separated by commas"
        placeholder="objection-upheld"
        .value=${(source.texts ?? []).join(', ')}
        ?disabled=${uiState.readOnly}
        @change=${(e: Event) =>
          change({ ...source, texts: listOf((e.target as HTMLInputElement).value) })}
      />
    </div>
    <div class="dc-detail-row">
      <label class="dc-detail-label">Tagged</label>
      <input
        class="ep-input dc-detail-input"
        data-testid="dc-offered-tags"
        maxlength="2000"
        aria-label="Tags, separated by commas"
        placeholder="decision"
        .value=${(source.tags ?? []).join(', ')}
        ?disabled=${uiState.readOnly}
        @change=${(e: Event) =>
          change({ ...source, tags: listOf((e.target as HTMLInputElement).value) })}
      />
    </div>
  `;
}

/**
 * The roles the offered texts read, or that the offer binds, by name: the first text naming a role
 * says what it is called and its data type.
 */
function rolesOf(offer: TextOffer, texts: OfferableText[] | undefined): OfferableTextRole[] {
  const byName = new Map<string, OfferableTextRole>();
  for (const text of texts ?? []) {
    if (!offerTakes(offer, text.catalog, text.key, text.tags)) continue;
    for (const role of text.roles) if (!byName.has(role.name)) byName.set(role.name, role);
  }
  for (const name of Object.keys(offer.roles ?? {})) {
    if (!byName.has(name)) byName.set(name, { name, label: name, type: '', typeName: null });
  }
  return [...byName.values()];
}

/**
 * Where each role is in the data, for this field: a JSONata expression read from the object that
 * holds the field (`$$` is the whole of the data), suggested from the objects of the role's data
 * type the field reaches.
 */
function renderRoleBindings(
  field: PrimitiveField,
  offer: TextOffer,
  uiState: SchemaUiState,
  update: (next: TextOffer) => void,
): unknown {
  const roles = rolesOf(offer, uiState.texts);
  if (roles.length === 0) return nothing;
  const candidates: BindingCandidate[] = uiState.bindingCandidates?.(field.id) ?? [];
  // A data type is the same one whatever alias names it: its page tells them apart.
  const typeOf = (ref: string) => uiState.dataTypes?.describe(ref)?.href ?? ref;
  const bind = (name: string, binding: string) => {
    const { [name]: _old, ...rest } = offer.roles ?? {};
    update({ ...offer, roles: binding ? { ...rest, [name]: binding } : rest });
  };
  return html`
    <div class="dc-detail-section-label">Where the texts read their values</div>
    ${roles.map((role) => {
      const fitting = role.type
        ? candidates.filter((c) => typeOf(c.ref) === typeOf(role.type))
        : [];
      const listId = `dc-role-${pathToErrorId(field.id)}-${role.name}`;
      const binding = offer.roles?.[role.name] ?? '';
      return html`<div class="dc-detail-row" data-testid="dc-offer-role-row" data-role=${role.name}>
        <label class="dc-detail-label" for=${`${listId}-input`}>
          ${role.label}${role.typeName ? html` <span class="dc-offer-why">${role.typeName}</span>` : nothing}
        </label>
        <input
          id=${`${listId}-input`}
          class="ep-input dc-detail-input"
          data-testid="dc-offer-role"
          data-role=${role.name}
          maxlength="2000"
          list=${listId}
          placeholder=${fitting[0]?.binding ?? 'not bound'}
          .value=${binding}
          ?disabled=${uiState.readOnly}
          @change=${(e: Event) => bind(role.name, (e.target as HTMLInputElement).value.trim())}
        />
        <datalist id=${listId}>
          ${fitting.map((c) => html`<option value=${c.binding}></option>`)}
        </datalist>
        ${
          !uiState.readOnly && !binding && fitting.length > 0
            ? html`<button
                type="button"
                class="ep-btn ep-btn-outline ep-btn-sm"
                data-testid="dc-offer-role-suggestion"
                @click=${() => bind(role.name, fitting[0]!.binding)}
              >
                Use ${fitting[0]!.binding}
              </button>`
            : nothing
        }
      </div>`;
    })}
    <p class="dc-detail-hint">
      Read from the object that holds this field; <code>$$</code> is the whole of the data. A role
      left unbound leaves its values for the person to fill in.
    </p>
  `;
}

/** What the field offers of the texts at hand, each saying whether this contract can take it. */
function renderOffered(offer: TextOffer, texts: OfferableText[], uiState: SchemaUiState): unknown {
  const offered = texts
    .filter((t) => offerTakes(offer, t.catalog, t.key, t.tags))
    .sort((a, b) => a.name.localeCompare(b.name));
  const catalogName = (alias: string) =>
    uiState.textCatalogs?.find((c) => c.alias === alias)?.name ?? alias;
  const bound = offer.roles ?? {};
  return html`
    <div class="dc-detail-row">
      <span class="dc-detail-label">
        ${
          offered.length === 0
            ? 'This field offers no text yet'
            : `This field offers ${offered.length} ${offered.length === 1 ? 'text' : 'texts'}`
        }
      </span>
      <ul class="dc-offer-list" data-testid="dc-offer-result">
        ${offered.map((text) => {
          const unbound = text.roles.filter((role) => !bound[role.name]);
          return html`<li
            class=${unbound.length === 0 ? '' : 'dc-offer-unfit'}
            data-text=${text.catalog ? `${text.catalog}/${text.key}` : text.key}
          >
            <span class="dc-offer-name">${text.name}</span>
            ${
              text.catalog
                ? html`<span class="dc-offer-why">${catalogName(text.catalog)}</span>`
                : nothing
            }
            <span class="dc-offer-why">${text.languages.join(', ')}</span>
            ${
              unbound.length === 0
                ? nothing
                : html`<span class="dc-offer-warning" data-testid="dc-offer-unfit">
                    Reads ${unbound.map((role) => role.label).join(', ')}, which this field does not
                    bind: those values are left for the person to fill in.
                  </span>`
            }
          </li>`;
        })}
      </ul>
    </div>
    <p class="dc-detail-hint">
      A person writing a letter picks from these, in the letter's language. A new text with one of a
      source's tags is offered from its catalog's next release, without changing this template.
    </p>
  `;
}

function renderStringConstraints(
  field: PrimitiveField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const fieldError = uiState.fieldErrors.get(field.id);
  const errorId = fieldError ? pathToErrorId(field.id) : undefined;
  const patternError = regularExpressionError(field.pattern);
  const patternErrorId = `${pathToErrorId(field.id)}-pattern`;
  const currentFormat = field.format ?? '';
  // A format the list does not name, read from a schema, is offered as it is so
  // the select shows it instead of falling back to "None".
  const formats = STRING_FORMATS.some((f) => f.value === currentFormat)
    ? STRING_FORMATS
    : [...STRING_FORMATS, { value: currentFormat, label: currentFormat }];
  return html`
    <div class="dc-detail-section-label">Constraints</div>
    <div class="dc-detail-row">
      <label class="dc-detail-label">Format</label>
      <select
        class="ep-select dc-detail-select"
        data-testid="dc-format-select"
        .value=${currentFormat}
        ?disabled=${uiState.readOnly}
        @change=${(e: Event) => {
          const val = (e.target as HTMLSelectElement).value;
          emitUpdate({ format: val || undefined });
        }}
      >
        ${formats.map(
          (f) =>
            html`<option value=${f.value} ?selected=${currentFormat === f.value}>
              ${f.label}
            </option>`,
        )}
      </select>
    </div>
    <div class="dc-detail-row">
      <label class="dc-detail-label" for="dc-detail-enum">Allowed values</label>
      <textarea
        class="ep-input dc-detail-textarea"
        id="dc-detail-enum"
        data-testid="dc-enum-input"
        rows=${Math.min(10, Math.max(3, (field.enum?.length ?? 0) + 1))}
        .value=${(field.enum ?? []).join('\n')}
        placeholder="Any text — or one allowed value per line"
        ?disabled=${uiState.readOnly}
        @change=${(e: Event) => {
          emitUpdate({ enum: parseAllowedValues((e.target as HTMLTextAreaElement).value) });
        }}
      ></textarea>
    </div>
    <div class="dc-detail-row">
      <label class="dc-detail-label" for="dc-detail-pattern">Pattern</label>
      <input
        type="text"
        class="ep-input dc-detail-input dc-detail-input-code ${patternError ? 'dc-input-error' : ''}"
        id="dc-detail-pattern"
        data-testid="dc-pattern-input"
        .value=${field.pattern ?? ''}
        placeholder="Regular expression"
        title="Checked by the server when an example is saved"
        ?disabled=${uiState.readOnly}
        aria-describedby=${patternError ? patternErrorId : nothing}
        @change=${(e: Event) => {
          const value = (e.target as HTMLInputElement).value;
          emitUpdate({ pattern: value === '' ? undefined : value });
        }}
      />
      ${
        patternError
          ? html`<span class="dc-field-error" id=${patternErrorId} data-testid="dc-pattern-error"
              >Not a valid regular expression: ${patternError}</span
            >`
          : nothing
      }
    </div>
    <div class="dc-detail-constraints">
      ${renderCountRow(
        'Min length',
        'dc-min-length-input',
        field.minLength,
        !!fieldError,
        errorId,
        uiState.readOnly,
        (val) => emitUpdate({ minLength: val }),
      )}
      ${renderCountRow(
        'Max length',
        'dc-max-length-input',
        field.maxLength,
        !!fieldError,
        errorId,
        uiState.readOnly,
        (val) => emitUpdate({ maxLength: val }),
      )}
    </div>
  `;
}

/** Allowed values from the panel's list: one per line, trimmed, without blanks or repeats. */
function parseAllowedValues(text: string): string[] | undefined {
  const values = [...new Set(text.split(/\r?\n/).map((line) => line.trim()))].filter(Boolean);
  return values.length > 0 ? values : undefined;
}

function renderObjectConstraints(
  field: ObjectField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  return html`
    <div class="dc-detail-section-label">Constraints</div>
    <div class="dc-detail-row dc-detail-row-inline">
      <input
        type="checkbox"
        class="ep-checkbox"
        id="dc-detail-reject-unknown"
        data-testid="dc-reject-unknown-checkbox"
        .checked=${field.rejectUnknownFields === true}
        ?disabled=${uiState.readOnly}
        @change=${(e: Event) => {
          emitUpdate({ rejectUnknownFields: (e.target as HTMLInputElement).checked || undefined });
        }}
      />
      <label class="dc-detail-label" for="dc-detail-reject-unknown">
        Reject fields the contract does not name
      </label>
    </div>
  `;
}

function renderNumericConstraints(
  field: PrimitiveField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const min = field.minimum;
  const max = field.maximum;
  const step = field.type === 'integer' ? '1' : 'any';

  return html`
    <div class="dc-detail-section-label">Constraints</div>
    <div class="dc-detail-constraints">
      <div class="dc-detail-row">
        <label class="dc-detail-label">Minimum</label>
        <input
          type="number"
          class="ep-input dc-detail-input"
          data-testid="dc-minimum-input"
          step=${step}
          .value=${min !== undefined ? String(min) : ''}
          placeholder="—"
          ?disabled=${uiState.readOnly}
          @change=${(e: Event) => {
            const val = (e.target as HTMLInputElement).value;
            emitUpdate({ minimum: val ? Number(val) : undefined });
          }}
        />
      </div>
      <div class="dc-detail-row">
        <label class="dc-detail-label">Maximum</label>
        <input
          type="number"
          class="ep-input dc-detail-input"
          data-testid="dc-maximum-input"
          step=${step}
          .value=${max !== undefined ? String(max) : ''}
          placeholder="—"
          ?disabled=${uiState.readOnly}
          @change=${(e: Event) => {
            const val = (e.target as HTMLInputElement).value;
            emitUpdate({ maximum: val ? Number(val) : undefined });
          }}
        />
      </div>
    </div>
  `;
}

/**
 * Why [pattern] is not a JSON Schema regular expression (ECMA-262, read by the browser), or
 * `undefined` when it is.
 *
 * A hint that does not block saving: the server checks the pattern on save, with Java's regular
 * expressions. Most of what is marked here, such as an unclosed bracket, the server refuses too.
 * Java also reads inline flags (`(?i)`), atomic groups and possessive quantifiers, which ECMA-262
 * lacks: the server saves those, but a caller validating with another JSON Schema validator cannot
 * read them, so they are marked as well. The pattern is read without the `u` flag, which leaves
 * escapes such as `\-` and `\Z` alone.
 */
function regularExpressionError(pattern: string | undefined): string | undefined {
  if (!pattern) return undefined;
  try {
    // Throws a SyntaxError for what the browser cannot read.
    RegExp(pattern);
    return undefined;
  } catch (error) {
    // "Invalid regular expression: /([/: Unterminated character class" → the reason alone.
    const message = error instanceof Error ? error.message : String(error);
    return message.split(': ').pop() || message;
  }
}

function renderCountRow(
  label: string,
  testId: string,
  value: number | undefined,
  hasError: boolean,
  errorId: string | undefined,
  readOnly: boolean,
  onChange: (val: number | undefined) => void,
): unknown {
  return html`
    <div class="dc-detail-row">
      <label class="dc-detail-label">${label}</label>
      <input
        type="number"
        class="ep-input dc-detail-input ${hasError ? 'dc-input-error' : ''}"
        data-testid=${testId}
        min="0"
        step="1"
        .value=${value !== undefined ? String(value) : ''}
        placeholder="—"
        ?disabled=${readOnly}
        aria-describedby=${hasError ? errorId : nothing}
        @change=${(e: Event) => {
          const val = (e.target as HTMLInputElement).value;
          onChange(val ? Number(val) : undefined);
        }}
      />
    </div>
  `;
}

function renderArrayConstraints(
  field: ArrayField,
  uiState: SchemaUiState,
  emitUpdate: (updates: SchemaFieldUpdate) => void,
): unknown {
  const fieldError = uiState.fieldErrors.get(field.id);
  const errorId = fieldError ? pathToErrorId(field.id) : undefined;

  return html`
    <div class="dc-detail-section-label">Constraints</div>
    <div class="dc-detail-constraints">
      ${renderCountRow(
        'Min items',
        'dc-min-items-input',
        field.minItems,
        !!fieldError,
        errorId,
        uiState.readOnly,
        (val) => emitUpdate({ minItems: val }),
      )}
      ${renderCountRow(
        'Max items',
        'dc-max-items-input',
        field.maxItems,
        !!fieldError,
        errorId,
        uiState.readOnly,
        (val) => emitUpdate({ maxItems: val }),
      )}
    </div>
    <div class="dc-detail-row dc-detail-row-inline">
      <input
        type="checkbox"
        class="ep-checkbox"
        id="dc-detail-unique-items"
        data-testid="dc-unique-items-checkbox"
        .checked=${field.uniqueItems === true}
        ?disabled=${uiState.readOnly}
        @change=${(e: Event) => {
          emitUpdate({ uniqueItems: (e.target as HTMLInputElement).checked || undefined });
        }}
      />
      <label class="dc-detail-label" for="dc-detail-unique-items">Items must be unique</label>
    </div>
    ${fieldError ? html`<span class="dc-field-error" id=${errorId}>${fieldError}</span>` : nothing}
  `;
}

// =============================================================================
// Keywords kept without editing
// =============================================================================

function withoutTextFieldKeywords(extras: JsonObject | undefined): JsonObject | undefined {
  if (!extras) return undefined;
  const kept = Object.fromEntries(
    Object.entries(extras).filter(([k]) => !TEXT_FIELD_KEYWORDS.has(k)),
  );
  return Object.keys(kept).length > 0 ? kept : undefined;
}

/** A kept value as compact JSON, shortened for the panel; the full value is in its title. */
function keptValue(value: JsonValue): string {
  const text = JSON.stringify(value);
  return text.length > 60 ? `${text.slice(0, 59)}…` : text;
}

function renderKeywordList(keywords: JsonObject): unknown {
  return html`
    <dl class="dc-kept-keyword-list">
      ${Object.entries(keywords).map(
        ([keyword, value]) => html`
          <div class="dc-kept-keyword">
            <dt><code>${keyword}</code></dt>
            <dd><code title=${JSON.stringify(value)}>${keptValue(value)}</code></dd>
          </div>
        `,
      )}
    </dl>
  `;
}

/**
 * The keywords of the field's schema the visual editor keeps but does not
 * edit, read-only, so the author can see what else the contract asks of the
 * field and that a type change drops what depends on the type.
 */
export function renderKeptKeywords(field: SchemaField): unknown {
  // What a rich-text field offers is edited above, not kept unseen.
  const own =
    field.type === 'richTextFields'
      ? withoutTextFieldKeywords(field.extraKeywords)
      : field.extraKeywords;
  const items = field.type === 'array' ? field.itemExtraKeywords : undefined;
  if (!own && !items) return nothing;

  return html`
    <div class="dc-kept-keywords" data-testid="dc-kept-keywords">
      <div class="dc-detail-section-label">Other schema keywords</div>
      <p class="dc-detail-hint">
        Kept as they are when you save. Changing the type removes the ones that depend on it. Change
        them by importing a schema.
      </p>
      ${own ? renderKeywordList(own) : nothing}
      ${
        items
          ? html`
              <div class="dc-kept-keyword-scope">On each item</div>
              ${renderKeywordList(items)}
            `
          : nothing
      }
    </div>
  `;
}

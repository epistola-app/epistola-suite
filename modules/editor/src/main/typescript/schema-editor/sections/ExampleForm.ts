// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * ExampleForm — Auto-generates form inputs from a JSON Schema.
 *
 * Renders type-appropriate inputs for each schema property:
 *   string  -> text input
 *   number  -> number input (step="any")
 *   integer -> number input (step="1")
 *   boolean -> checkbox
 *   object  -> collapsible section with nested fields
 *   array   -> repeatable rows with add/remove controls
 *
 * The onChange callback receives (dotPath, newValue) for immutable deep updates.
 *
 * Inline validation: an optional `errors` map (form path -> error message)
 * adds red borders and error text to invalid fields, and red dots to
 * collapsed groups containing errors.
 */

import { html, nothing } from 'lit';
import {
  type JsonObject,
  type JsonSchema,
  type JsonSchemaProperty,
  type JsonValue,
} from '../types.js';
import { findRefType, getRefTypeById, type RefTypeId } from '../ref-types.js';
import { scalarFromJsonSchema } from '../field-types.js';
import {
  resolveSchemaForValue,
  resolveVariantForValue,
} from '../../json-schema/schema-resolution.js';
import { sameJson } from '../../json-schema/schema-node.js';
import { applySchemaDefaults } from '../examples/example-generation.js';
import { acceptsOtherFields, schemaAllowsNull } from '../schema/validation.js';
import { selectValue } from './select-value.js';
import { fieldIdFromPath, hasChildErrors, pathToErrorId } from '../validation-display.js';
import './EpistolaRichTextInput.js';
import type {
  ExampleChoice,
  ExampleReferences,
  ExampleSource,
} from '../examples/example-references.js';
import { exampleReferenceOf } from '@epistola.app/epistola-catalog';

/**
 * The example references of the form being rendered, set for the length of one synchronous
 * [renderExampleForm] so the recursive field renderers need not each pass it on.
 */
let activeReferences: ExampleReferences | null = null;

/**
 * The object fields being rendered that the example has no value for, outermost first in the same
 * synchronous render, each with the references it was reached by. A schema that refers to itself
 * would nest these without end; one met again is where it repeats, so there the form stops until the
 * example has a value one level up. Levels that do have a value end by themselves.
 */
const openWithoutValue: { schema: JsonSchemaProperty; references: ReadonlySet<string> }[] = [];

/**
 * Whether [propSchema] repeats what is open: the same field, or, for a definition with several fields
 * that refer to it, that definition for the third time. Each field shows it once, not every path
 * through them all.
 */
function repeatsOpen(propSchema: JsonSchemaProperty, references: ReadonlySet<string>): boolean {
  return (
    openWithoutValue.some((open) => open.schema === propSchema) ||
    [...references].some(
      (reference) => openWithoutValue.filter((open) => open.references.has(reference)).length > 1,
    )
  );
}

/** Resolve a JSON Schema property to a simple type label, including ref types. */
function resolvePropertyType(
  prop: JsonSchemaProperty | null | undefined,
  rootSchema?: JsonSchema,
  value?: JsonValue,
): string {
  if (!prop) return 'string';
  const effective = rootSchema ? resolveSchemaForValue(prop, rootSchema, value) : prop;
  const refType = findRefType(effective.$ref);
  if (refType !== null) return refType.id;
  const declaredTypes: readonly string[] = Array.isArray(effective.type)
    ? effective.type
    : effective.type
      ? [effective.type]
      : [];
  const raw = declaredTypes.find((type) => type !== 'null') ?? declaredTypes[0];
  if (raw === undefined) return 'string';
  // Collapse scalars (incl. date / date-time) via the registry; non-scalars
  // (containers, email/uri strings) keep their raw type.
  return scalarFromJsonSchema(raw, prop.format) ?? raw;
}

/** True for any field type that the registry recognises as a ref-shaped value. */
function isRefFieldType(type: string): type is RefTypeId {
  return type === 'richTextInline' || type === 'richTextBlock' || type === 'richTextFields';
}

/** The rich-text input's mode for a rich-text field type. */
function richTextMode(type: string): 'inline' | 'block' | 'block-v2' {
  if (type === 'richTextInline') return 'inline';
  return type === 'richTextFields' ? 'block-v2' : 'block';
}

/**
 * Coerce a stored ISO date-time into a value `<input type="datetime-local">`
 * accepts. The control has no timezone/fractional-second support, so keep only
 * the calendar date and wall-clock time.
 */
export function toDateTimeLocal(value: JsonValue | undefined): string {
  if (typeof value !== 'string' || value === '') return '';
  // `datetime-local` needs `YYYY-MM-DDTHH:MM(:SS)`. Show the local wall-clock
  // part, dropping any zone designator — the zone is shown/edited separately via
  // the offset dropdown and re-applied on save by `combineDateTime`. A date-only
  // value is widened to midnight so it still renders; anything else unparseable
  // yields '' rather than a value the control silently rejects (which would
  // blank the picker and mask the data).
  const dateTime = value.match(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?/);
  if (dateTime) return dateTime[0];
  if (/^\d{4}-\d{2}-\d{2}$/.test(value)) return `${value}T00:00`;
  return '';
}

/**
 * The zone designator of a stored date-time (`Z` / `±HH:MM`), or `''` when the
 * value carries none ("time is time"). Drives the offset dropdown's selection.
 */
export function dateTimeOffset(value: JsonValue | undefined): string {
  if (typeof value !== 'string') return '';
  const offset = value.match(/(Z|[+-]\d{2}:\d{2})$/)?.[0] ?? '';
  // `DATETIME_OFFSET_OPTIONS` represents UTC as `Z` and omits `+00:00`, so map a
  // stored `+00:00` onto `Z` — otherwise the `<select>` has no matching option
  // and silently drops the zone until the user re-touches it.
  return offset === '+00:00' ? 'Z' : offset;
}

/**
 * Recombine a `datetime-local` wall-clock part with an explicit zone offset
 * (from the offset dropdown) into the stored value. Seconds are filled in so an
 * offset-bearing result is a valid RFC 3339 instant; an empty offset leaves the
 * value naive ("time is time"). `offset` is `''` (none), `'Z'`, or `'±HH:MM'`.
 */
export function combineDateTime(localPart: string, offset: string): string {
  if (localPart === '') return '';
  const withSeconds = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(localPart)
    ? `${localPart}:00`
    : localPart;
  return `${withSeconds}${offset}`;
}

/**
 * Zone-offset choices offered next to a date-time picker. `''` means "no
 * timezone" (stored naive); `Z` is UTC; the rest are whole-hour offsets across
 * the valid range. Half-hour/quarter zones are omitted (rare); a value that
 * already carries one still round-trips via [dateTimeOffset].
 */
export const DATETIME_OFFSET_OPTIONS: { value: string; label: string }[] = [
  { value: '', label: 'No timezone' },
  { value: 'Z', label: 'UTC (Z)' },
  ...Array.from({ length: 27 }, (_, i) => {
    const hours = 14 - i; // +14 … -12
    if (hours === 0) return null; // Z already covers +00:00
    const sign = hours > 0 ? '+' : '-';
    const hh = String(Math.abs(hours)).padStart(2, '0');
    return { value: `${sign}${hh}:00`, label: `${sign}${hh}:00` };
  }).filter((o): o is { value: string; label: string } => o !== null),
];

// ---------------------------------------------------------------------------
// Deep value helpers
// ---------------------------------------------------------------------------

/**
 * Read a nested value from an object using a dot-separated path.
 * Supports array indices as numeric segments (e.g., "items.0.name").
 */
export function getNestedValue(obj: JsonObject, path: string): JsonValue | undefined {
  if (!path) return undefined;

  const segments = path.split('.');
  let current: unknown = obj;

  for (const segment of segments) {
    if (current === null || current === undefined) return undefined;

    if (Array.isArray(current)) {
      const index = parseInt(segment, 10);
      if (isNaN(index)) return undefined;
      current = current[index];
    } else if (typeof current === 'object') {
      current = (current as Record<string, unknown>)[segment];
    } else {
      return undefined;
    }
  }

  return current as JsonValue | undefined;
}

/**
 * Immutably set a nested value in an object using a dot-separated path.
 * Creates intermediate objects/arrays as needed. `undefined` leaves the property
 * out instead, without creating a missing parent for it. Only own properties are
 * followed, and a path naming `__proto__` is ignored, so no path — field names
 * come from the data contract — can reach `Object.prototype`.
 */
export function setNestedValue(
  obj: JsonObject,
  path: string,
  value: JsonValue | undefined,
): JsonObject {
  if (!path) return obj;

  const segments = path.split('.');
  if (segments.includes('__proto__')) return obj;
  const result = structuredClone(obj);
  let current: Record<string, unknown> = result;

  for (let i = 0; i < segments.length - 1; i++) {
    const segment = segments[i];
    const nextSegment = segments[i + 1];
    const isNextIndex = /^\d+$/.test(nextSegment);

    if (
      !Object.hasOwn(current, segment) ||
      current[segment] === null ||
      current[segment] === undefined
    ) {
      if (value === undefined) return result;
      current[segment] = isNextIndex ? [] : {};
    }

    if (Array.isArray(current[segment])) {
      // Make a shallow copy of the array to preserve immutability along the path
      current[segment] = [...(current[segment] as unknown[])];
    } else if (typeof current[segment] === 'object') {
      current[segment] = { ...(current[segment] as Record<string, unknown>) };
    }

    current = current[segment] as Record<string, unknown>;
  }

  const lastSegment = segments[segments.length - 1];
  if (value === undefined) {
    delete current[lastSegment];
  } else {
    current[lastSegment] = value;
  }

  return result;
}

/**
 * Example data as preview and generation see it: every omitted property that
 * has a schema default filled in. Memoized per data/schema pair, because every
 * field in a render asks; both are replaced, not mutated, when they change.
 */
const dataWithDefaults = new WeakMap<JsonObject, WeakMap<JsonSchema, JsonObject>>();

function withSchemaDefaults(schema: JsonSchema, data: JsonObject): JsonObject {
  let bySchema = dataWithDefaults.get(data);
  if (!bySchema) {
    bySchema = new WeakMap();
    dataWithDefaults.set(data, bySchema);
  }
  let filled = bySchema.get(schema);
  if (!filled) {
    filled = applySchemaDefaults(schema, data, { includeOptional: true });
    bySchema.set(schema, filled);
  }
  return filled;
}

/**
 * The default that stands in for `path` because the example leaves it out, or
 * `undefined` when there is none — including where generation would not apply
 * one: inside array items, or under a parent object the example does not have.
 */
function defaultStandingIn(
  schema: JsonSchema,
  data: JsonObject,
  path: string,
): JsonValue | undefined {
  if (getNestedValue(data, path) !== undefined) return undefined;
  return getNestedValue(withSchemaDefaults(schema, data), path);
}

/**
 * What clearing the input at `path` stores: nothing, when leaving the property
 * out lets its default stand in, otherwise the control's `empty` value.
 */
function clearedValue(
  schema: JsonSchema,
  data: JsonObject,
  path: string,
  empty: JsonValue,
): JsonValue | undefined {
  const omitted = setNestedValue(data, path, undefined);
  return defaultStandingIn(schema, omitted, path) !== undefined ? undefined : empty;
}

function formatDefault(value: JsonValue): string {
  return typeof value === 'string' ? value : JSON.stringify(value);
}

/** Field types whose value is one scalar, and so can be offered as a choice. */
const CHOOSABLE_TYPES = new Set(['string', 'number', 'integer', 'boolean', 'date', 'datetime']);

/**
 * The values a field may take when its schema lists them — `enum`, or `const`
 * as the only one — without null, which the null toggle offers instead.
 */
function allowedChoices(schema: JsonSchemaProperty | null | undefined): JsonValue[] | null {
  if (!schema) return null;
  if (Array.isArray(schema.enum)) {
    const choices = schema.enum.filter((value) => value !== null);
    return choices.length > 0 ? choices : null;
  }
  if (schema.const !== undefined && schema.const !== null) return [schema.const];
  return null;
}

/** Select value for a stored value that is not among the choices. */
const STRAY_CHOICE = '__stray__';

/**
 * A select over the allowed values. A stored value that is not allowed stays
 * visible and selected, marked as such, rather than silently showing nothing.
 * `—` means no value; `onPick` receives `undefined` for it.
 */
function renderChoiceSelect(options: {
  id?: string;
  className: string;
  value: JsonValue | undefined;
  choices: JsonValue[];
  emptyLabel: string;
  disabled: boolean;
  ariaLabel?: string;
  describedBy?: string;
  onPick: (value: JsonValue | undefined) => void;
}): unknown {
  const { value, choices } = options;
  const selected = choices.findIndex((choice) => sameJson(choice, value));
  const stray = selected < 0 && value !== undefined && value !== null && value !== '';
  const current = selected >= 0 ? String(selected) : stray ? STRAY_CHOICE : '';
  return html`
    <select
      id=${options.id ?? nothing}
      class="ep-select ${options.className}"
      ?disabled=${options.disabled}
      aria-label=${options.ariaLabel ?? nothing}
      aria-describedby=${options.describedBy ?? nothing}
      @change=${(e: Event) => {
        const picked = (e.target as HTMLSelectElement).value;
        if (picked === STRAY_CHOICE) return;
        options.onPick(picked === '' ? undefined : choices[Number(picked)]);
      }}
    >
      <option value="">${options.emptyLabel}</option>
      ${choices.map(
        (choice, index) => html`<option value=${String(index)}>${formatDefault(choice)}</option>`,
      )}
      ${
        stray
          ? html`<option value=${STRAY_CHOICE}>${formatDefault(value)} (not allowed)</option>`
          : nothing
      }
      ${selectValue(current)}
    </select>
  `;
}

/**
 * The rules a value must meet that the form does not check itself. A `pattern`
 * is author-supplied and the browser has no work budget for it, so the backend
 * checks it on save; the form says what it is.
 */
function renderFieldRules(path: string, schema: JsonSchemaProperty): unknown {
  if (typeof schema.pattern !== 'string') return nothing;
  return html`<span class="dc-field-default-hint" data-field-rules=${path}
    >Must match ${schema.pattern}</span
  >`;
}

/** The label's hint: the field's title and description, when it has them. */
function labelHint(schema: JsonSchemaProperty): string | undefined {
  const hint = [schema.title, schema.description].filter(Boolean).join(' — ');
  return hint === '' ? undefined : hint;
}

// ---------------------------------------------------------------------------
// Render helpers
// ---------------------------------------------------------------------------

const NO_ERRORS: Map<string, string> = new Map();

/**
 * Render the example form from a JSON Schema.
 * When no schema exists, shows a placeholder message.
 *
 * @param errors Optional map of form path -> error message for inline validation.
 */
export function renderExampleForm(
  schema: JsonSchema | null,
  data: JsonObject,
  onChange: (path: string, value: JsonValue | undefined) => void,
  errors: Map<string, string> = NO_ERRORS,
  readOnly = false,
  references: ExampleReferences | null = null,
): unknown {
  if (!schema) {
    return html` <div class="dc-form-empty">Define a schema first to create examples.</div> `;
  }
  const previous = activeReferences;
  activeReferences = references;
  try {
    return renderExampleFormFields(schema, data, onChange, errors, readOnly);
  } finally {
    activeReferences = previous;
  }
}

function renderExampleFormFields(
  schema: JsonSchema,
  data: JsonObject,
  onChange: (path: string, value: JsonValue | undefined) => void,
  errors: Map<string, string>,
  readOnly: boolean,
): unknown {
  // A schema based on a data type may take one of its examples as the whole example.
  const wholeSource = activeReferences?.at('') ?? null;
  let wholeOffer: unknown = nothing;
  if (wholeSource && activeReferences) {
    const taken = activeReferences.taken(data);
    if (taken) {
      return renderTakenExample(
        'Whole example',
        '',
        false,
        wholeSource,
        taken,
        activeReferences,
        data,
        onChange,
        readOnly,
      );
    }
    if (!readOnly && wholeSource.examples.length > 0) {
      wholeOffer = renderTakeExample('Whole example', '', wholeSource, activeReferences, onChange);
    }
  }

  const effectiveSchema = resolveSchemaForValue(schema, schema, data);
  const unknownValues = renderUnknownValues(
    findUnknownValues(data, effectiveSchema),
    onChange,
    readOnly,
  );
  if (!effectiveSchema.properties || Object.keys(effectiveSchema.properties).length === 0) {
    return html`
      <div class="dc-form-empty">Define a schema first to create examples.</div>
      ${unknownValues}
    `;
  }

  const requiredSet = new Set(effectiveSchema.required ?? []);

  return html`
    ${wholeOffer}
    <div class="dc-tree">
      ${Object.entries(effectiveSchema.properties).map(([name, propSchema]) =>
        renderFormField(
          name,
          propSchema,
          name,
          data,
          schema,
          requiredSet.has(name),
          onChange,
          0,
          errors,
          readOnly,
        ),
      )}
    </div>
    ${unknownValues}
  `;
}

type FieldsSchema = { properties?: Record<string, JsonSchemaProperty> };

/** A value in an example that no field of the contract names, at its form path. */
export interface UnknownValue {
  path: string;
  value: JsonValue;
  /** Whether the contract accepts it all the same: it says so of the fields it does not name. */
  accepted: boolean;
}

/**
 * The values in [data] that no property of [schema] names: in nested objects and in the items of
 * arrays of objects too, as far as the schema describes them. Paths are form paths (`lines.0.sku`).
 */
export function findUnknownValues(data: JsonObject, schema: FieldsSchema): UnknownValue[] {
  const found: UnknownValue[] = [];
  collectUnknownValues(data, schema, '', found);
  return found;
}

function collectUnknownValues(
  data: JsonObject,
  schema: FieldsSchema,
  prefix: string,
  found: UnknownValue[],
): void {
  const properties = schema.properties ?? {};
  for (const [key, value] of Object.entries(data)) {
    const path = prefix ? `${prefix}.${key}` : key;
    const prop = Object.hasOwn(properties, key) ? properties[key] : undefined;
    if (!prop) {
      found.push({ path, value, accepted: acceptsOtherFields(schema) });
    } else if (exampleReferenceOf(value) !== null) {
      // A value taken from a data type's example: what it stands for is that example's data.
      continue;
    } else if (prop.type === 'object' && prop.properties && isPlainObject(value)) {
      collectUnknownValues(value, prop, path, found);
    } else if (prop.items?.type === 'object' && prop.items.properties && Array.isArray(value)) {
      const itemSchema = prop.items;
      value.forEach((item, i) => {
        if (isPlainObject(item)) collectUnknownValues(item, itemSchema, `${path}.${i}`, found);
      });
    }
  }
}

function isPlainObject(value: JsonValue | undefined): value is JsonObject {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

/** A form path as a person reads it: `lines.0.colour` is `lines › 1 › colour`. */
function readablePath(path: string): string {
  return path
    .split('.')
    .map((segment) => (/^\d+$/.test(segment) ? String(Number(segment) + 1) : segment))
    .join(' › ');
}

function previewValue(value: JsonValue): string {
  const text = typeof value === 'string' ? value : JSON.stringify(value);
  return text.length > 80 ? `${text.slice(0, 79)}…` : text;
}

/**
 * The example's values that no field names, each with a Remove button. The form shows only the
 * contract's fields, so a value left by a removed field, an import or the API could not be seen or
 * removed anywhere (#1519). Those the contract accepts all the same are listed apart: nothing is
 * wrong with them.
 */
function renderUnknownValues(
  unknown: UnknownValue[],
  onChange: (path: string, value: JsonValue | undefined) => void,
  readOnly: boolean,
): unknown {
  return html`
    ${renderValuesWithoutField(
      'Not in the contract',
      'No field of the data contract describes these values, so templates cannot use them.',
      unknown.filter(({ accepted }) => !accepted),
      onChange,
      readOnly,
    )}
    ${renderValuesWithoutField(
      'Without a field of their own',
      'The data contract accepts these values without naming them, so this form has no field for them.',
      unknown.filter(({ accepted }) => accepted),
      onChange,
      readOnly,
    )}
  `;
}

function renderValuesWithoutField(
  title: string,
  hint: string,
  values: UnknownValue[],
  onChange: (path: string, value: JsonValue | undefined) => void,
  readOnly: boolean,
): unknown {
  if (values.length === 0) return nothing;
  return html`
    <section class="dc-unknown-values" aria-label=${title}>
      <div class="dc-unknown-values-title">${title}</div>
      <p class="dc-tree-hint">${hint}</p>
      ${values.map(
        ({ path, value }) => html`
          <div class="dc-tree-row dc-unknown-value-row" data-unknown-path=${path}>
            <span class="dc-tree-label" title=${readablePath(path)}>${readablePath(path)}</span>
            <span class="dc-unknown-value">${previewValue(value)}</span>
            ${
              readOnly
                ? nothing
                : html`<button
                    type="button"
                    class="ep-btn ep-btn-outline ep-btn-sm"
                    aria-label="Remove ${readablePath(path)}"
                    @click=${() => onChange(path, undefined)}
                  >
                    Remove
                  </button>`
            }
          </div>
        `,
      )}
    </section>
  `;
}

/**
 * Render a single form field based on its JSON Schema property type.
 * Uses compact inline rows: label and input side-by-side.
 */
function renderFormField(
  name: string,
  propSchema: JsonSchemaProperty,
  path: string,
  rootData: JsonObject,
  rootSchema: JsonSchema,
  isRequired: boolean,
  onChange: (path: string, value: JsonValue | undefined) => void,
  depth: number,
  errors: Map<string, string>,
  readOnly: boolean,
): unknown {
  const value = getNestedValue(rootData, path);
  // A field that is a data type may take one of its examples instead of a value of its own.
  const source = activeReferences?.at(path) ?? null;
  if (source && activeReferences) {
    const taken = activeReferences.taken(value);
    if (taken) {
      return renderTakenExample(
        name,
        path,
        isRequired,
        source,
        taken,
        activeReferences,
        // A taken example is a value: the reference object.
        value ?? null,
        onChange,
        readOnly,
      );
    }
    if (!readOnly && source.examples.length > 0) {
      return html`
        ${renderTakeExample(name, path, source, activeReferences, onChange)}
        ${renderOwnValue(name, propSchema, path, rootData, rootSchema, isRequired, onChange, depth, errors, readOnly)}
      `;
    }
  }
  return renderOwnValue(
    name,
    propSchema,
    path,
    rootData,
    rootSchema,
    isRequired,
    onChange,
    depth,
    errors,
    readOnly,
  );
}

/**
 * A value taken from a data type's example: which one, a choice of the data type's others, and a
 * Detach that copies its data in, to be edited as the example's own.
 */
function renderTakenExample(
  name: string,
  path: string,
  isRequired: boolean,
  source: ExampleSource,
  taken: ExampleChoice,
  references: ExampleReferences,
  value: JsonValue,
  onChange: (path: string, value: JsonValue | undefined) => void,
  readOnly: boolean,
): unknown {
  const fieldId = fieldIdFromPath(path);
  return html`
    <div class="dc-tree-row dc-example-taken" data-example-taken=${path}>
      <label class="dc-tree-label" for=${fieldId}>
        ${name}${isRequired ? html`<span class="dc-required-mark" aria-hidden="true">*</span>` : nothing}
      </label>
      <select
        class="ep-select ep-select-sm dc-tree-input"
        id=${fieldId}
        data-testid="dc-example-taken-select"
        ?disabled=${readOnly}
        title="${taken.name} · example of ${source.dataType.name}"
        @change=${(e: Event) => {
          onChange(path, references.take((e.target as HTMLSelectElement).value));
        }}
      >
        ${source.examples.map(
          (example) =>
            html`<option
              value=${example.reference}
              ?selected=${example.reference === taken.reference}
            >
              ${example.name} · example of ${source.dataType.name}
            </option>`,
        )}
        ${
          source.examples.some((example) => example.reference === taken.reference)
            ? nothing
            : html`<option value=${taken.reference} selected>${taken.name}</option>`
        }
        ${selectValue(taken.reference)}
      </select>
      ${
        readOnly
          ? nothing
          : html`<button
              type="button"
              class="ep-btn ep-btn-outline ep-btn-sm"
              data-testid="dc-example-detach"
              title="Copy this example's data in, to edit it as this example's own"
              @click=${() => onChange(path, references.detach(value))}
            >
              Detach
            </button>`
      }
    </div>
  `;
}

/** The offer to take one of a data type's examples in place of a value of the field's own. */
function renderTakeExample(
  name: string,
  path: string,
  source: ExampleSource,
  references: ExampleReferences,
  onChange: (path: string, value: JsonValue | undefined) => void,
): unknown {
  return html`
    <div class="dc-tree-row dc-example-take" data-example-take=${path}>
      <span class="dc-tree-hint">${name}: use an example of ${source.dataType.name}</span>
      <select
        class="ep-select ep-select-sm"
        data-testid="dc-example-take-select"
        aria-label="Use an example of ${source.dataType.name} for ${name}"
        @change=${(e: Event) => {
          const reference = (e.target as HTMLSelectElement).value;
          if (reference) onChange(path, references.take(reference));
        }}
      >
        <option value="" selected>Choose an example</option>
        ${source.examples.map(
          (example) => html`<option value=${example.reference}>${example.name}</option>`,
        )}
      </select>
    </div>
  `;
}

/** A field with a value of its own, as the schema describes it. */
function renderOwnValue(
  name: string,
  propSchema: JsonSchemaProperty,
  path: string,
  rootData: JsonObject,
  rootSchema: JsonSchema,
  isRequired: boolean,
  onChange: (path: string, value: JsonValue | undefined) => void,
  depth: number,
  errors: Map<string, string>,
  readOnly: boolean,
): unknown {
  const value = getNestedValue(rootData, path);
  const effectiveSchema = resolveSchemaForValue(propSchema, rootSchema, value);
  const type = resolvePropertyType(effectiveSchema, rootSchema, value);
  const fieldError = errors.get(path);
  const fieldId = fieldIdFromPath(path);

  const errorId = fieldError ? pathToErrorId(path) : undefined;

  // What preview and generation use while the example leaves this field out.
  const fallback = defaultStandingIn(rootSchema, rootData, path);
  const placeholder = fallback !== undefined ? `${formatDefault(fallback)} (default)` : name;
  // Date, date-time and yes/no controls cannot show a placeholder.
  const defaultHint =
    fallback !== undefined
      ? html`<span class="dc-field-default-hint">Default: ${formatDefault(fallback)}</span>`
      : nothing;
  // Clearing an optional field leaves it out; a required one keeps the
  // control's empty value, which is reported as missing.
  const cleared = (empty: JsonValue) =>
    isRequired ? clearedValue(rootSchema, rootData, path, empty) : undefined;

  const label = html`
    <label class="dc-tree-label" for=${fieldId} title=${labelHint(effectiveSchema) ?? nothing}>
      ${name}${
        isRequired ? html`<span class="dc-required-mark" aria-hidden="true">*</span>` : nothing
      }
    </label>
  `;

  // Null, where the schema allows it, is a choice of its own: the input is
  // disabled while the value is null.
  const choosable = CHOOSABLE_TYPES.has(type);
  const nullable = choosable && schemaAllowsNull(propSchema, rootSchema);
  const inputDisabled = readOnly || (nullable && value === null);
  const nullToggle = nullable
    ? html`
        <label class="dc-null-toggle">
          <input
            type="checkbox"
            class="ep-checkbox"
            data-null-toggle=${path}
            .checked=${value === null}
            ?disabled=${readOnly}
            @change=${(e: Event) =>
              onChange(path, (e.target as HTMLInputElement).checked ? null : undefined)}
          />
          null
        </label>
      `
    : nothing;
  const fieldErrorText = fieldError
    ? html`<span class="dc-field-error" id=${errorId}>${fieldError}</span>`
    : nothing;

  const choices = choosable ? allowedChoices(effectiveSchema) : null;
  if (choices) {
    return html`
      <div class="dc-tree-row">
        ${label}
        <div class="dc-tree-input-wrapper">
          ${renderChoiceSelect({
            id: fieldId,
            className: `dc-tree-input ${fieldError ? 'dc-input-error' : ''}`,
            value: value ?? undefined,
            choices,
            emptyLabel: fallback !== undefined ? `— (default: ${formatDefault(fallback)})` : '—',
            disabled: inputDisabled,
            describedBy: errorId,
            onPick: (picked) => onChange(path, picked === undefined ? cleared(null) : picked),
          })}
          ${nullToggle} ${fieldErrorText}
        </div>
      </div>
    `;
  }

  switch (type) {
    case 'string':
      return html`
        <div class="dc-tree-row">
          ${label}
          <div class="dc-tree-input-wrapper">
            <input
              type="text"
              class="ep-input dc-tree-input ${fieldError ? 'dc-input-error' : ''}"
              id=${fieldId}
              .value=${String(value ?? '')}
              placeholder=${placeholder}
              ?disabled=${inputDisabled}
              aria-describedby=${fieldError ? errorId : nothing}
              @change=${(e: Event) => {
                const val = (e.target as HTMLInputElement).value;
                onChange(path, val === '' ? cleared('') : val);
              }}
            />
            ${renderFieldRules(path, effectiveSchema)} ${nullToggle} ${fieldErrorText}
          </div>
        </div>
      `;

    case 'number':
      return html`
        <div class="dc-tree-row">
          ${label}
          <div class="dc-tree-input-wrapper">
            <input
              type="number"
              class="ep-input dc-tree-input ${fieldError ? 'dc-input-error' : ''}"
              step="any"
              id=${fieldId}
              .value=${value != null ? String(value) : ''}
              placeholder=${placeholder}
              ?disabled=${inputDisabled}
              aria-describedby=${fieldError ? errorId : nothing}
              @change=${(e: Event) => {
                const raw = (e.target as HTMLInputElement).value;
                onChange(path, raw === '' ? cleared(null) : parseFloat(raw));
              }}
            />
            ${nullToggle} ${fieldErrorText}
          </div>
        </div>
      `;

    case 'integer':
      return html`
        <div class="dc-tree-row">
          ${label}
          <div class="dc-tree-input-wrapper">
            <input
              type="number"
              class="ep-input dc-tree-input ${fieldError ? 'dc-input-error' : ''}"
              step="1"
              id=${fieldId}
              .value=${value != null ? String(value) : ''}
              placeholder=${placeholder}
              ?disabled=${inputDisabled}
              aria-describedby=${fieldError ? errorId : nothing}
              @change=${(e: Event) => {
                const raw = (e.target as HTMLInputElement).value;
                onChange(path, raw === '' ? cleared(null) : parseInt(raw, 10));
              }}
            />
            ${nullToggle} ${fieldErrorText}
          </div>
        </div>
      `;

    case 'boolean':
      return html`
        <div class="dc-tree-row">
          ${label}
          <div class="dc-tree-input-wrapper">
            <label class="dc-tree-checkbox">
              <input
                type="checkbox"
                class="ep-checkbox"
                id=${fieldId}
                .checked=${value === true}
                ?disabled=${inputDisabled}
                aria-label="${name}"
                aria-describedby=${fieldError ? errorId : nothing}
                @change=${(e: Event) => onChange(path, (e.target as HTMLInputElement).checked)}
              />
            </label>
            ${defaultHint} ${nullToggle} ${fieldErrorText}
          </div>
        </div>
      `;

    case 'date':
      return html`
        <div class="dc-tree-row">
          ${label}
          <div class="dc-tree-input-wrapper">
            <input
              type="date"
              class="ep-input dc-tree-input ${fieldError ? 'dc-input-error' : ''}"
              id=${fieldId}
              .value=${String(value ?? '')}
              ?disabled=${inputDisabled}
              aria-describedby=${fieldError ? errorId : nothing}
              @change=${(e: Event) => {
                const val = (e.target as HTMLInputElement).value;
                onChange(path, val === '' ? cleared('') : val);
              }}
            />
            ${defaultHint} ${nullToggle} ${fieldErrorText}
          </div>
        </div>
      `;

    case 'datetime':
      return html`
        <div class="dc-tree-row">
          ${label}
          <div class="dc-tree-input-wrapper">
            <div class="dc-datetime-group">
              <input
                type="datetime-local"
                step="1"
                class="ep-input dc-tree-input ${fieldError ? 'dc-input-error' : ''}"
                id=${fieldId}
                .value=${toDateTimeLocal(value)}
                ?disabled=${inputDisabled}
                aria-describedby=${fieldError ? errorId : nothing}
                @change=${(e: Event) => {
                  const next = combineDateTime(
                    (e.target as HTMLInputElement).value,
                    dateTimeOffset(value),
                  );
                  onChange(path, next === '' ? cleared('') : next);
                }}
              />
              <select
                class="ep-input dc-datetime-offset"
                aria-label="Timezone"
                ?disabled=${inputDisabled}
                .value=${dateTimeOffset(value)}
                @change=${(e: Event) =>
                  onChange(
                    path,
                    combineDateTime(toDateTimeLocal(value), (e.target as HTMLSelectElement).value),
                  )}
              >
                ${DATETIME_OFFSET_OPTIONS.map(
                  (o) =>
                    html`<option value=${o.value} ?selected=${o.value === dateTimeOffset(value)}>
                      ${o.label}
                    </option>`,
                )}
              </select>
            </div>
            ${defaultHint} ${nullToggle} ${fieldErrorText}
          </div>
        </div>
      `;

    case 'richTextInline':
    case 'richTextBlock':
    case 'richTextFields':
      return html`
        <div class="dc-tree-row dc-tree-row-rich-text">
          <span
            class="dc-tree-label"
            role="label"
            @click=${() => document.getElementById(fieldId)?.focus()}
          >
            ${name}${
              isRequired
                ? html`<span class="dc-required-mark" aria-hidden="true">*</span>`
                : nothing
            }
          </span>
          <div class="dc-tree-input-wrapper">
            <epistola-rich-text-input
              class="dc-tree-input ${fieldError ? 'dc-input-error' : ''}"
              id=${fieldId}
              .value=${value ?? null}
              ?readOnly=${readOnly}
              .placeholder=${name}
              .mode=${richTextMode(type)}
              .offersTexts=${false}
              @rich-text-change=${(e: CustomEvent<{ value: JsonValue }>) =>
                onChange(path, e.detail.value)}
            ></epistola-rich-text-input>
            ${
              fieldError
                ? html`<span class="dc-field-error" id=${errorId}>${fieldError}</span>`
                : nothing
            }
          </div>
        </div>
      `;

    case 'object': {
      const hasValue = value !== undefined && value !== null;
      const { resolvingRefs } = resolveVariantForValue(propSchema, rootSchema, value);
      if (!hasValue && repeatsOpen(propSchema, resolvingRefs)) {
        return html`
          <div class="dc-tree-row">
            <span class="dc-tree-label">${name}</span>
            <span class="dc-tree-hint">Fill in ${path.split('.').at(-2)} first</span>
          </div>
        `;
      }
      if (!hasValue) openWithoutValue.push({ schema: propSchema, references: resolvingRefs });
      try {
        return renderObjectField(
          name,
          effectiveSchema,
          path,
          rootData,
          rootSchema,
          isRequired,
          onChange,
          depth,
          errors,
          readOnly,
        );
      } finally {
        if (!hasValue) openWithoutValue.pop();
      }
    }

    case 'array':
      return renderArrayField(
        name,
        effectiveSchema,
        path,
        rootData,
        rootSchema,
        isRequired,
        onChange,
        depth,
        errors,
        readOnly,
      );

    default:
      return html`
        <div class="dc-tree-row">
          ${label}
          <div class="dc-tree-input-wrapper">
            <input
              type="text"
              class="ep-input dc-tree-input ${fieldError ? 'dc-input-error' : ''}"
              id=${fieldId}
              .value=${String(value ?? '')}
              placeholder=${placeholder}
              ?disabled=${inputDisabled}
              aria-describedby=${fieldError ? errorId : nothing}
              @change=${(e: Event) => {
                const val = (e.target as HTMLInputElement).value;
                onChange(path, val === '' ? cleared('') : val);
              }}
            />
            ${renderFieldRules(path, effectiveSchema)} ${nullToggle} ${fieldErrorText}
          </div>
        </div>
      `;
  }
}

/** Render a collapsible object field with nested properties. */
function renderObjectField(
  name: string,
  propSchema: JsonSchemaProperty,
  path: string,
  rootData: JsonObject,
  rootSchema: JsonSchema,
  isRequired: boolean,
  onChange: (path: string, value: JsonValue | undefined) => void,
  depth: number,
  errors: Map<string, string>,
  readOnly: boolean,
): unknown {
  if (!propSchema.properties || Object.keys(propSchema.properties).length === 0) {
    return html`
      <div class="dc-tree-row">
        <span class="dc-tree-label">
          ${name}${
            isRequired ? html`<span class="dc-required-mark" aria-hidden="true">*</span>` : nothing
          }
        </span>
        <span class="dc-tree-hint">No properties defined</span>
      </div>
    `;
  }

  const nestedRequired = new Set(propSchema.required ?? []);
  const groupHasErrors = hasChildErrors(path, errors);

  return html`
    <details
      class="dc-tree-group ${groupHasErrors ? 'dc-tree-group-has-errors' : ''}"
      aria-label="${name} properties"
    >
      <summary class="dc-tree-group-header">
        <span class="dc-tree-group-title">
          ${name}${
            isRequired ? html`<span class="dc-required-mark" aria-hidden="true">*</span>` : nothing
          }
        </span>
        ${
          groupHasErrors
            ? html`<span class="dc-tree-group-error-dot" aria-hidden="true"></span>`
            : nothing
        }
        <span class="dc-tree-type-badge" data-type="object" aria-hidden="true">object</span>
      </summary>
      <div class="dc-tree-group-body">
        ${Object.entries(propSchema.properties).map(([nestedName, nestedProp]) =>
          renderFormField(
            nestedName,
            nestedProp,
            `${path}.${nestedName}`,
            rootData,
            rootSchema,
            nestedRequired.has(nestedName),
            onChange,
            depth + 1,
            errors,
            readOnly,
          ),
        )}
      </div>
    </details>
  `;
}

/**
 * Render an array field with repeatable rows and add/remove controls.
 */
function renderArrayField(
  name: string,
  propSchema: JsonSchemaProperty,
  path: string,
  rootData: JsonObject,
  rootSchema: JsonSchema,
  isRequired: boolean,
  onChange: (path: string, value: JsonValue | undefined) => void,
  depth: number,
  errors: Map<string, string>,
  readOnly: boolean,
): unknown {
  const currentValue = getNestedValue(rootData, path);
  const items: JsonValue[] = Array.isArray(currentValue) ? currentValue : [];
  const itemSchema = propSchema.items;
  const itemVariant = itemSchema
    ? resolveVariantForValue(itemSchema, rootSchema, items[0])
    : undefined;
  const effectiveItemSchema = itemVariant?.schema;
  const itemType = resolvePropertyType(effectiveItemSchema, rootSchema, items[0]);

  const addItem = () => {
    const defaultValue = getDefaultValueForType(
      itemType,
      effectiveItemSchema,
      rootSchema,
      itemVariant?.resolvingRefs,
    );
    const newItems = [...items, defaultValue];
    onChange(path, newItems);
  };

  const removeItem = (index: number) => {
    const newItems = items.filter((_, i) => i !== index);
    onChange(path, newItems);
  };

  if (itemType === 'object' && effectiveItemSchema?.properties && itemSchema) {
    return renderArrayOfObjects(
      name,
      itemSchema,
      path,
      items,
      rootData,
      rootSchema,
      isRequired,
      onChange,
      addItem,
      removeItem,
      depth,
      errors,
      readOnly,
    );
  }

  if (itemType === 'array' && effectiveItemSchema) {
    return renderArrayOfArrays(
      name,
      effectiveItemSchema,
      path,
      items,
      rootData,
      rootSchema,
      isRequired,
      onChange,
      addItem,
      removeItem,
      depth,
      errors,
      readOnly,
    );
  }

  const groupHasErrors = hasChildErrors(path, errors);
  const groupError = errors.get(path);

  // Array of primitives
  return html`
    <div class="dc-tree-field">
      <details
        class="dc-tree-group ${groupHasErrors ? 'dc-tree-group-has-errors' : ''}"
        aria-label="${name} array"
      >
        <summary class="dc-tree-group-header">
          <span class="dc-tree-group-title">
            ${name}${
              isRequired
                ? html`<span class="dc-required-mark" aria-hidden="true">*</span>`
                : nothing
            }
          </span>
          ${
            groupHasErrors
              ? html`<span class="dc-tree-group-error-dot" aria-hidden="true"></span>`
              : nothing
          }
          <span class="dc-tree-type-badge" data-type="list" aria-hidden="true">${itemType}[]</span>
          <span class="dc-tree-count-badge" aria-hidden="true">${items.length}</span>
        </summary>
        <div class="dc-tree-group-body dc-tree-group-body-array" role="list">
          ${items.map((item, index) => {
            const itemPath = `${path}.${index}`;
            const itemError = errors.get(itemPath);
            return html`
              <div class="dc-array-item-row" role="listitem">
                <span class="dc-array-item-number" aria-hidden="true">${index + 1}</span>
                <div class="dc-array-item-content">
                  <div class="dc-array-item-input-wrapper">
                    ${renderPrimitiveInput(
                      itemType,
                      item,
                      `${name}[${index}]`,
                      (newValue) => {
                        const newItems = [...items];
                        newItems[index] = newValue;
                        onChange(path, newItems);
                      },
                      itemError,
                      readOnly,
                      CHOOSABLE_TYPES.has(itemType) ? allowedChoices(effectiveItemSchema) : null,
                    )}
                  </div>
                  ${itemError ? html`<span class="dc-field-error">${itemError}</span>` : nothing}
                </div>
                <button
                  class="dc-array-item-remove"
                  title="Remove item"
                  aria-label="Remove item ${index + 1}"
                  ?disabled=${readOnly}
                  @click=${() => removeItem(index)}
                >
                  <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                    <path
                      d="M4 4l8 8M12 4l-8 8"
                      stroke="currentColor"
                      stroke-width="1.5"
                      stroke-linecap="round"
                    />
                  </svg>
                </button>
              </div>
            `;
          })}
          ${renderAddArrayItemButton(path, addItem, readOnly)}
        </div>
      </details>
      ${groupError ? html`<span class="dc-field-error">${groupError}</span>` : nothing}
    </div>
  `;
}

/**
 * Render an array of objects with nested forms per item.
 */
function renderArrayOfObjects(
  name: string,
  itemSchema: JsonSchemaProperty,
  path: string,
  items: JsonValue[],
  rootData: JsonObject,
  rootSchema: JsonSchema,
  isRequired: boolean,
  onChange: (path: string, value: JsonValue | undefined) => void,
  addItem: () => void,
  removeItem: (index: number) => void,
  depth: number,
  errors: Map<string, string>,
  readOnly: boolean,
): unknown {
  const groupHasErrors = hasChildErrors(path, errors);
  const groupError = errors.get(path);

  return html`
    <div class="dc-tree-field">
      <details
        class="dc-tree-group ${groupHasErrors ? 'dc-tree-group-has-errors' : ''}"
        aria-label="${name} array of objects"
      >
        <summary class="dc-tree-group-header">
          <span class="dc-tree-group-title">
            ${name}${
              isRequired
                ? html`<span class="dc-required-mark" aria-hidden="true">*</span>`
                : nothing
            }
          </span>
          ${
            groupHasErrors
              ? html`<span class="dc-tree-group-error-dot" aria-hidden="true"></span>`
              : nothing
          }
          <span class="dc-tree-type-badge" data-type="list" aria-hidden="true">object[]</span>
          <span class="dc-tree-count-badge" aria-hidden="true">${items.length}</span>
        </summary>
        <div class="dc-tree-group-body dc-tree-group-body-array" role="list">
          ${items.map((item, index) => {
            const itemPath = `${path}.${index}`;
            const itemHasErrors = hasChildErrors(itemPath, errors);
            const effectiveItemSchema = resolveSchemaForValue(itemSchema, rootSchema, item);
            const nestedRequired = new Set(effectiveItemSchema.required ?? []);
            return html`
              <details
                class="dc-array-object-item ${itemHasErrors ? 'dc-tree-group-has-errors' : ''}"
                role="listitem"
                aria-label="Item ${index + 1}"
              >
                <summary class="dc-array-object-header">
                  <span class="dc-array-item-number dc-array-item-number-lg" aria-hidden="true"
                    >${index + 1}</span
                  >
                  ${
                    itemHasErrors
                      ? html`<span class="dc-tree-group-error-dot" aria-hidden="true"></span>`
                      : nothing
                  }
                  <div class="dc-array-object-spacer" aria-hidden="true"></div>
                  <button
                    class="dc-array-item-remove dc-array-item-remove-subtle"
                    title="Remove item"
                    aria-label="Remove item ${index + 1}"
                    ?disabled=${readOnly}
                    @click=${(e: Event) => {
                      e.preventDefault();
                      removeItem(index);
                    }}
                  >
                    <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                      <path
                        d="M4 4l8 8M12 4l-8 8"
                        stroke="currentColor"
                        stroke-width="1.5"
                        stroke-linecap="round"
                      />
                    </svg>
                  </button>
                </summary>
                <div class="dc-array-object-content">
                  ${
                    effectiveItemSchema.properties
                      ? Object.entries(effectiveItemSchema.properties).map(
                          ([nestedName, nestedProp]) =>
                            renderFormField(
                              nestedName,
                              nestedProp,
                              `${path}.${index}.${nestedName}`,
                              rootData,
                              rootSchema,
                              nestedRequired.has(nestedName),
                              onChange,
                              depth + 1,
                              errors,
                              readOnly,
                            ),
                        )
                      : nothing
                  }
                </div>
              </details>
            `;
          })}
          ${renderAddArrayItemButton(path, addItem, readOnly)}
        </div>
      </details>
      ${groupError ? html`<span class="dc-field-error">${groupError}</span>` : nothing}
    </div>
  `;
}

/** Render imported schemas that contain arrays nested directly inside arrays. */
function renderArrayOfArrays(
  name: string,
  itemSchema: JsonSchemaProperty,
  path: string,
  items: JsonValue[],
  rootData: JsonObject,
  rootSchema: JsonSchema,
  isRequired: boolean,
  onChange: (path: string, value: JsonValue | undefined) => void,
  addItem: () => void,
  removeItem: (index: number) => void,
  depth: number,
  errors: Map<string, string>,
  readOnly: boolean,
): unknown {
  const groupHasErrors = hasChildErrors(path, errors);
  const groupError = errors.get(path);

  return html`
    <div class="dc-tree-field">
      <details
        class="dc-tree-group ${groupHasErrors ? 'dc-tree-group-has-errors' : ''}"
        aria-label="${name} nested arrays"
      >
        <summary class="dc-tree-group-header">
          <span class="dc-tree-group-title">
            ${name}${
              isRequired
                ? html`<span class="dc-required-mark" aria-hidden="true">*</span>`
                : nothing
            }
          </span>
          ${
            groupHasErrors
              ? html`<span class="dc-tree-group-error-dot" aria-hidden="true"></span>`
              : nothing
          }
          <span class="dc-tree-type-badge" data-type="list" aria-hidden="true">array[]</span>
          <span class="dc-tree-count-badge" aria-hidden="true">${items.length}</span>
        </summary>
        <div class="dc-tree-group-body dc-tree-group-body-array" role="list">
          ${items.map((_item, index) => {
            const itemPath = `${path}.${index}`;
            return html`
              <div class="dc-array-item-row dc-array-item-row-nested" role="listitem">
                <span class="dc-array-item-number" aria-hidden="true">${index + 1}</span>
                <div class="dc-array-item-content">
                  ${renderFormField(
                    `${name}[${index}]`,
                    itemSchema,
                    itemPath,
                    rootData,
                    rootSchema,
                    true,
                    onChange,
                    depth + 1,
                    errors,
                    readOnly,
                  )}
                </div>
                <button
                  class="dc-array-item-remove"
                  title="Remove item"
                  aria-label="Remove item ${index + 1}"
                  ?disabled=${readOnly}
                  @click=${() => removeItem(index)}
                >
                  <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                    <path
                      d="M4 4l8 8M12 4l-8 8"
                      stroke="currentColor"
                      stroke-width="1.5"
                      stroke-linecap="round"
                    />
                  </svg>
                </button>
              </div>
            `;
          })}
          ${renderAddArrayItemButton(path, addItem, readOnly)}
        </div>
      </details>
      ${groupError ? html`<span class="dc-field-error">${groupError}</span>` : nothing}
    </div>
  `;
}

interface ArrayTargetLabel {
  visible: string;
  accessible: string;
}

/** Turn a data path into an author-facing destination for an array action. */
export function arrayTargetLabel(path: string): ArrayTargetLabel {
  const segments = path.split('.').map((segment) => {
    const index = Number(segment);
    return Number.isInteger(index) && index >= 0 && String(index) === segment
      ? `item ${index + 1}`
      : segment;
  });
  return {
    visible: segments.join(' › '),
    accessible: segments.join(', '),
  };
}

function renderAddArrayItemButton(path: string, addItem: () => void, readOnly: boolean): unknown {
  const target = arrayTargetLabel(path);
  const accessibleLabel = `Add item to ${target.accessible}`;
  return html`
    <button
      class="dc-array-add-btn"
      ?disabled=${readOnly}
      @click=${addItem}
      aria-label=${accessibleLabel}
      title=${accessibleLabel}
    >
      <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
        <path d="M8 3v10M3 8h10" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
      </svg>
      <span aria-hidden="true">Add item to</span>
      <span class="dc-array-add-target" aria-hidden="true">${target.visible}</span>
    </button>
  `;
}

/**
 * Render a primitive input (string, number, integer, boolean).
 */
function renderPrimitiveInput(
  type: string,
  value: JsonValue,
  label: string,
  onChange: (value: JsonValue) => void,
  error?: string,
  readOnly = false,
  choices: JsonValue[] | null = null,
): unknown {
  const errorClass = error ? 'dc-input-error' : '';

  if (choices) {
    return renderChoiceSelect({
      className: `dc-array-item-input ${errorClass}`,
      value,
      choices,
      emptyLabel: '—',
      disabled: readOnly,
      ariaLabel: label,
      onPick: (picked) => onChange(picked ?? getDefaultValueForType(type)),
    });
  }

  switch (type) {
    case 'number':
      return html`
        <input
          type="number"
          class="ep-input dc-array-item-input ${errorClass}"
          step="any"
          .value=${value != null ? String(value) : ''}
          placeholder="${label}"
          ?disabled=${readOnly}
          aria-label="${label}"
          @change=${(e: Event) => {
            const raw = (e.target as HTMLInputElement).value;
            onChange(raw === '' ? null : parseFloat(raw));
          }}
        />
      `;
    case 'integer':
      return html`
        <input
          type="number"
          class="ep-input dc-array-item-input ${errorClass}"
          step="1"
          .value=${value != null ? String(value) : ''}
          placeholder="${label}"
          ?disabled=${readOnly}
          aria-label="${label}"
          @change=${(e: Event) => {
            const raw = (e.target as HTMLInputElement).value;
            onChange(raw === '' ? null : parseInt(raw, 10));
          }}
        />
      `;
    case 'boolean':
      return html`
        <label class="dc-form-checkbox-label">
          <input
            type="checkbox"
            class="ep-checkbox"
            .checked=${value === true}
            ?disabled=${readOnly}
            aria-label="${label}"
            @change=${(e: Event) => onChange((e.target as HTMLInputElement).checked)}
          />
        </label>
      `;
    case 'date':
      return html`
        <input
          type="date"
          class="ep-input dc-array-item-input ${errorClass}"
          .value=${String(value ?? '')}
          ?disabled=${readOnly}
          aria-label="${label}"
          @change=${(e: Event) => onChange((e.target as HTMLInputElement).value)}
        />
      `;
    case 'datetime':
      return html`
        <div class="dc-datetime-group">
          <input
            type="datetime-local"
            step="1"
            class="ep-input dc-array-item-input ${errorClass}"
            .value=${toDateTimeLocal(value)}
            ?disabled=${readOnly}
            aria-label="${label}"
            @change=${(e: Event) =>
              onChange(
                combineDateTime((e.target as HTMLInputElement).value, dateTimeOffset(value)),
              )}
          />
          <select
            class="ep-input dc-datetime-offset"
            aria-label="Timezone"
            ?disabled=${readOnly}
            .value=${dateTimeOffset(value)}
            @change=${(e: Event) =>
              onChange(
                combineDateTime(toDateTimeLocal(value), (e.target as HTMLSelectElement).value),
              )}
          >
            ${DATETIME_OFFSET_OPTIONS.map(
              (o) =>
                html`<option value=${o.value} ?selected=${o.value === dateTimeOffset(value)}>
                  ${o.label}
                </option>`,
            )}
          </select>
        </div>
      `;
    case 'richTextInline':
    case 'richTextBlock':
    case 'richTextFields':
      return html`
        <epistola-rich-text-input
          class="dc-array-item-input ${errorClass}"
          .value=${value ?? null}
          ?readOnly=${readOnly}
          .placeholder=${label}
          aria-label="${label}"
          .mode=${richTextMode(type)}
          @rich-text-change=${(e: CustomEvent<{ value: JsonValue }>) => onChange(e.detail.value)}
        ></epistola-rich-text-input>
      `;
    default:
      return html`
        <input
          type="text"
          class="ep-input dc-array-item-input ${errorClass}"
          .value=${String(value ?? '')}
          placeholder="${label}"
          ?disabled=${readOnly}
          aria-label="${label}"
          @change=${(e: Event) => onChange((e.target as HTMLInputElement).value)}
        />
      `;
  }
}

/**
 * Get a sensible default value for a given JSON Schema type. [openRefs] are the references followed
 * to reach [schema].
 */
function getDefaultValueForType(
  type: string,
  schema?: JsonSchemaProperty | null,
  rootSchema?: JsonSchema,
  openRefs: ReadonlySet<string> = new Set(),
): JsonValue {
  // A value from the allowed ones is valid from the start.
  const choices = CHOOSABLE_TYPES.has(type) ? allowedChoices(schema) : null;
  if (choices) return choices[0];

  switch (type) {
    case 'string':
      return '';
    case 'number':
    case 'integer':
      return 0;
    case 'boolean':
      return false;
    case 'date':
    case 'datetime':
      return '';
    case 'object': {
      if (!schema?.properties) return {};
      const obj: Record<string, JsonValue> = {};
      for (const [key, propSchema] of Object.entries(schema.properties)) {
        const property = rootSchema
          ? resolveVariantForValue(propSchema, rootSchema)
          : { schema: propSchema, resolvingRefs: new Set<string>() };
        // Where the schema repeats, the field stays out: it would nest without end.
        if ([...property.resolvingRefs].some((reference) => openRefs.has(reference))) continue;
        obj[key] = getDefaultValueForType(
          resolvePropertyType(property.schema, rootSchema),
          property.schema,
          rootSchema,
          new Set([...openRefs, ...property.resolvingRefs]),
        );
      }
      return obj;
    }
    case 'array':
      return [];
    default:
      // Ref-based field types deliver their default via the registry.
      if (isRefFieldType(type)) {
        return getRefTypeById(type).defaultValue();
      }
      return '';
  }
}

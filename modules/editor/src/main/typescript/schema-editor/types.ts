// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Types for the schema editor.
 * Supports common JSON Schema types with visual editing.
 *
 * Ported from schema-manager — Zod removed, pure TypeScript types only.
 */

// =============================================================================
// JSON types
// =============================================================================

export type JsonValue = string | number | boolean | null | JsonObject | JsonArray;

export interface JsonObject {
  [key: string]: JsonValue;
}

export type JsonArray = JsonValue[];

// =============================================================================
// Data Example
// =============================================================================

/** Named example data set that adheres to the template's dataModel schema */
export interface DataExample {
  id: string;
  name: string;
  data: JsonObject;
}

// =============================================================================
// Field Types
// =============================================================================

/** Supported field types in the visual editor */
export type SchemaFieldType =
  | 'string'
  | 'number'
  | 'integer'
  | 'boolean'
  | 'date'
  | 'datetime'
  | 'richTextInline'
  | 'richTextBlock'
  | 'richTextFields'
  | 'array'
  | 'object'
  | 'dataType';

/** Primitive field types (non-container types) */
export type PrimitiveFieldType =
  | 'string'
  | 'number'
  | 'integer'
  | 'boolean'
  | 'date'
  | 'datetime'
  | 'richTextInline'
  | 'richTextBlock'
  | 'richTextFields';

/** Canonical $ref URL for inline rich text (single paragraph, no lists). */
export const RICH_TEXT_INLINE_SCHEMA_REF = 'https://epistola.app/schemas/richtext-inline-v1.json';

/** Canonical $ref URL for block rich text (paragraphs, lists, marks). */
export const RICH_TEXT_BLOCK_SCHEMA_REF = 'https://epistola.app/schemas/richtext-block-v1.json';

/** Canonical $ref URL for rich text that may name standard texts (richtext-block-v2, ADR 0059). */
export const RICH_TEXT_FIELDS_SCHEMA_REF = 'https://epistola.app/schemas/richtext-block-v2.json';

/**
 * The keyword of a rich-text field that offers standard texts (ADR 0059, rule 2): `{sources}`, a
 * union of sources, each a catalog with the texts it lists by key and the tags it takes
 * (`text-offer-v1.json`).
 */
export const TEXT_OFFERS_KEYWORD = 'x-epistola-texts';

/** The catalog of a source that stands for the template's own and every catalog it declares. */
export const ANY_TEXT_CATALOG = '*';

/**
 * One source of a field's offer: [catalog] is a declared alias, {@link ANY_TEXT_CATALOG}, or absent
 * for the template's own catalog. It takes the texts it lists in [texts] and those carrying one of
 * [tags]; with neither, every text of its catalogs. An empty list is never written.
 */
export interface TextSource {
  catalog?: string;
  texts?: string[];
  tags?: string[];
}

/**
 * What a rich-text field offers: the union of its sources (the own catalog only when one names it),
 * and where each role its texts read is in the data (ADR 0059): a JSONata expression by role name,
 * read from the object that holds the field, `$$` being the whole of the data.
 */
export interface TextOffer {
  sources: TextSource[];
  roles?: Record<string, string>;
}

/** A role a text reads: its name, what a person calls it, and its data type with that type's name. */
export interface OfferableTextRole {
  name: string;
  label: string;
  /** The reference of its data type, as the template's catalog reaches it. */
  type: string;
  /** That data type's name; null when it is not found. */
  typeName: string | null;
}

/** Where a field's role may be bound: a binding that reads an object of the data type [ref]. */
export interface BindingCandidate {
  ref: string;
  binding: string;
}

/** A catalog a source can name: by [alias], null for the template's own, with its [name]. */
export interface TextCatalog {
  alias: string | null;
  name: string;
}

/**
 * A standard text a rich-text field can offer, of the template's catalog or one it declares, as the
 * contract editor shows it: what it is called, its tags, the roles it reads and the languages it has
 * wording in.
 */
export interface OfferableText {
  key: string;
  /** The alias of the catalog it is in; null for the template's own. */
  catalog: string | null;
  name: string;
  tags: string[];
  roles: OfferableTextRole[];
  languages: string[];
}

// =============================================================================
// Schema Fields (Discriminated Union)
// =============================================================================

/** Base properties shared by all field types */
interface BaseField {
  id: string;
  name: string;
  required: boolean;
  description?: string;
  /**
   * Default value (JSON Schema `default`). The detail panel edits it for scalar
   * field types only; on other types it is kept as it is.
   */
  default?: JsonValue;
  /** Short label (JSON Schema `title`). */
  title?: string;
  /**
   * The keywords of this field's schema that the visual editor shows but does not
   * edit, such as `const` or a custom `x-` keyword, and edited keywords whose
   * value the panel cannot show. They are written back unchanged, so an edit
   * elsewhere never loses them.
   */
  extraKeywords?: JsonObject;
}

/** String formats the detail panel offers by name */
export type StringFormat = 'date' | 'date-time' | 'email' | 'uri' | 'uuid';

/** A primitive field (string, number, integer, boolean) */
export interface PrimitiveField extends BaseField {
  type: PrimitiveFieldType;
  /**
   * Format constraint (e.g. "email") — only for string types. Any format a
   * schema declares is kept, including ones the detail panel does not offer.
   */
  format?: string;
  /** Minimum value — only for number/integer types */
  minimum?: number;
  /** Maximum value — only for number/integer types */
  maximum?: number;
  /**
   * The value may be null as well (`type: [type, "null"]`) — only for the scalar
   * types string, number, integer, boolean, date and datetime.
   */
  nullable?: boolean;
  /**
   * The values the field may take (`enum`) — only for string types. Null is not
   * listed here: it is written into `enum` when the field is nullable.
   */
  enum?: string[];
  /** Regular expression a value must match — only for string types */
  pattern?: string;
  /** Minimum length in characters — only for string types */
  minLength?: number;
  /** Maximum length in characters — only for string types */
  maxLength?: number;
}

/** An array field with a required item type */
export interface ArrayField extends BaseField {
  type: 'array';
  arrayItemType: SchemaFieldType;
  nestedFields?: SchemaField[];
  /** Minimum number of items in the array */
  minItems?: number;
  /** Maximum number of items in the array */
  maxItems?: number;
  /** No two items may be the same (`uniqueItems: true`). */
  uniqueItems?: boolean;
  /** The keywords of the `items` schema the visual editor does not edit, kept unchanged. */
  itemExtraKeywords?: JsonObject;
  /**
   * The schema declares no `items`, so a list item may be anything. Kept until
   * an item type is chosen; `arrayItemType` is only a placeholder meanwhile.
   */
  itemsUnspecified?: boolean;
  /** The data type each item is (`items: { $ref }`), when `arrayItemType` is `dataType`. */
  itemRef?: string;
}

/** An object field with optional nested fields */
export interface ObjectField extends BaseField {
  type: 'object';
  nestedFields?: SchemaField[];
  /** Fields the contract does not name are not allowed (`additionalProperties: false`). */
  rejectUnknownFields?: boolean;
}

/**
 * A field whose value is a data type (contract ADR 0009): `{ $ref: "epistola:dataType/…" }`. Its
 * fields are the data type's, edited there; the editor shows them read-only.
 */
export interface DataTypeField extends BaseField {
  type: 'dataType';
  /** The reference, `epistola:dataType/[{alias}/]{key}`. */
  ref: string;
}

/** A field in the visual schema editor (discriminated union on `type`) */
export type SchemaField = PrimitiveField | ArrayField | ObjectField | DataTypeField;

// =============================================================================
// Schema Field Update
// =============================================================================

/** Partial update payload for modifying a schema field */
export interface SchemaFieldUpdate {
  name?: string;
  type?: SchemaFieldType;
  required?: boolean;
  description?: string;
  arrayItemType?: SchemaFieldType;
  nestedFields?: SchemaField[];
  format?: string | undefined;
  minimum?: number | undefined;
  maximum?: number | undefined;
  minItems?: number | undefined;
  maxItems?: number | undefined;
  default?: JsonValue | undefined;
  title?: string | undefined;
  nullable?: boolean | undefined;
  enum?: string[] | undefined;
  pattern?: string | undefined;
  minLength?: number | undefined;
  maxLength?: number | undefined;
  uniqueItems?: boolean | undefined;
  rejectUnknownFields?: boolean | undefined;
  /** The data type a `dataType` field is. */
  ref?: string;
  /** The data type each item of a list of `dataType` is. */
  itemRef?: string;
  /** The standard texts a `richTextFields` field offers (`x-epistola-texts`); null removes it. */
  textOffer?: TextOffer | null | undefined;
}

// =============================================================================
// Visual Schema
// =============================================================================

/** Visual schema representation for the editor */
export interface VisualSchema {
  fields: SchemaField[];
  /**
   * The root keywords other than `type`, `properties` and `required` — `$schema`
   * and `additionalProperties` among them — of a schema that was read in, kept
   * unchanged. Absent for a schema created in the editor, which is written with
   * Draft 7 and `additionalProperties: true`.
   */
  rootKeywords?: JsonObject;
  /**
   * The schema's root is not an object but the one field `value` holds it (see
   * `schema/value-root.ts`): what is saved is that field's schema.
   */
  valueRoot?: boolean;
  /**
   * The data type the schema is based on (see `schema/based-on.ts`): its fields are the schema's,
   * with [fields] beside them.
   */
  basedOn?: string;
}

// =============================================================================
// JSON Schema Types (for storage/validation interop)
// =============================================================================

/** JSON Schema property type */
export interface JsonSchemaProperty {
  /** JSON Schema types, including advanced values such as `null`. */
  type?: string | string[];
  $ref?: string;
  title?: string;
  format?: string;
  description?: string;
  items?: JsonSchemaProperty;
  properties?: Record<string, JsonSchemaProperty>;
  required?: string[];
  minimum?: number;
  maximum?: number;
  minItems?: number;
  maxItems?: number;
  minLength?: number;
  maxLength?: number;
  pattern?: string;
  uniqueItems?: boolean;
  minProperties?: number;
  maxProperties?: number;
  additionalProperties?: boolean | JsonSchemaProperty;
  multipleOf?: number;
  exclusiveMinimum?: number;
  exclusiveMaximum?: number;
  enum?: JsonValue[];
  const?: JsonValue;
  default?: JsonValue;
  allOf?: JsonSchemaProperty[];
  anyOf?: JsonSchemaProperty[];
  oneOf?: JsonSchemaProperty[];
}

/** JSON Schema (subset supported by the visual editor) */
export interface JsonSchema {
  $schema?: string;
  $ref?: string;
  type: 'object';
  properties?: Record<string, JsonSchemaProperty>;
  required?: string[];
  additionalProperties?: boolean | JsonSchemaProperty;
  $defs?: Record<string, JsonSchemaProperty>;
  definitions?: Record<string, JsonSchemaProperty>;
  allOf?: JsonSchemaProperty[];
  anyOf?: JsonSchemaProperty[];
  oneOf?: JsonSchemaProperty[];
}

// =============================================================================
// Schema Edit Mode
// =============================================================================

/** Whether the visual editor can represent the current schema */
export type SchemaEditMode = 'visual' | 'json-only';

// =============================================================================
// Validation & Save types
// =============================================================================

/**
 * A single path+message validation problem. Carries both backend-returned
 * save warnings/errors and anything computed client-side (example data
 * checked against the schema, schema-field constraint checks) — one shape
 * for both sources.
 */
export interface ValidationError {
  path: string;
  message: string;
}

export interface UpdateDataExampleResult {
  success: boolean;
  example?: DataExample;
  warnings?: Record<string, ValidationError[]>;
  errors?: Record<string, ValidationError[]>;
}

export interface SaveSchemaResult {
  success: boolean;
  warnings?: Record<string, ValidationError[]>;
  errors?: Record<string, ValidationError[]>;
  error?: string;
}

export interface SaveExamplesResult {
  success: boolean;
  warnings?: Record<string, ValidationError[]>;
  errors?: Record<string, ValidationError[]>;
  error?: string;
}

/** A change that data callers send now would no longer satisfy. */
export interface BreakingChange {
  /** The kind of change: FIELD_REMOVED, TYPE_CHANGED, REQUIRED_ADDED, MADE_REQUIRED or CONSTRAINT_NARROWED. */
  type: string;
  /** Where in the data, such as `address.city` or `lines[]`; empty for the data as a whole. */
  path: string;
  description: string;
  /**
   * False when the change may refuse no data at all, such as a changed pattern: it counts as
   * breaking to be safe. Absent means certain.
   */
  certain?: boolean;
  /**
   * True when the schema stored now already makes this change, so saving does not add it: the
   * editor asks to confirm a save only for changes it adds. Absent means the save adds it.
   */
  alreadySaved?: boolean;
}

/** What a schema, saved, would break, measured against the host's baseline. */
export interface CompatibilityResult {
  /** Empty when the schema accepts all the data the baseline does. */
  breakingChanges: BreakingChange[];
  /**
   * What the schema was measured against, to show: such as "release 2.3.0". Absent when the host
   * names none.
   */
  baseline?: string;
}

/**
 * Measures the schema a save would store: what data the host's baseline accepts it would refuse.
 * The editor keeps no rules and no baseline of its own, so the host decides both: a server that
 * compares with the last release, or a check in the page. Null stands for no schema.
 */
export type CompatibilityCheck = (
  next: JsonSchema | null,
  /** Whether the next schema's formats would be checked; left out, the stored setting is kept. */
  options?: { checkFormats?: boolean },
) => Promise<CompatibilityResult>;

export interface SaveCallbacks {
  /**
   * Measures the schema as it is now, when the editor opens and as it is edited. Without it the
   * editor warns about nothing; a rejected promise counts as nothing to warn about too.
   */
  checkCompatibility?: CompatibilityCheck;
  onSaveSchema?: (
    schema: JsonSchema | null,
    forceUpdate?: boolean,
    dataExamples?: DataExample[],
    /** Whether the schema's formats are checked (contract ADR 0009 part 2); left out, kept. */
    checkFormats?: boolean,
  ) => Promise<{
    success: boolean;
    warnings?: Record<string, ValidationError[]>;
    errors?: Record<string, ValidationError[]>;
    error?: string;
    /** The examples as stored, each addressed by its key from now on; absent when unknown. */
    dataExamples?: DataExample[];
  }>;
  onSaveDataExamples?: (examples: DataExample[]) => Promise<{
    success: boolean;
    warnings?: Record<string, ValidationError[]>;
    errors?: Record<string, ValidationError[]>;
    error?: string;
    /** The examples as stored, each addressed by its key from now on; absent when unknown. */
    dataExamples?: DataExample[];
  }>;
  onUpdateDataExample?: (
    exampleId: string,
    updates: { name?: string; data?: JsonObject },
    forceUpdate?: boolean,
  ) => Promise<UpdateDataExampleResult>;
  onDeleteDataExample?: (exampleId: string) => Promise<{ success: boolean }>;
}

/**
 * Check if a parsed value is a JSON object (not array or primitive).
 * Replaces the Zod `JsonObjectSchema.safeParse()` call.
 */
export function isJsonObject(value: unknown): value is JsonObject {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

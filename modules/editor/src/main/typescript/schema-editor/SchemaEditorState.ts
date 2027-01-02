// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * SchemaEditorState — Pure state management for the schema editor.
 *
 * EventTarget-based: fires 'change' events so Lit components react.
 * No Lit dependency — testable with plain unit tests.
 *
 * Manages both schema and examples with independent dirty tracking.
 */

import type {
  CompatibilityResult,
  DataExample,
  JsonObject,
  JsonSchema,
  OfferableText,
  TextCatalog,
  SaveCallbacks,
  SaveExamplesResult,
  SaveSchemaResult,
  SchemaEditMode,
  UpdateDataExampleResult,
} from './types.js';
import { checksFormats, includesDataType, type SchemaObject } from '@epistola.app/epistola-catalog';
import { OBJECT_ROOT, type RootTypes } from './schema/value-root.js';
import { DataTypeResolver } from './data-types.js';

/**
 * The rules the schema being edited follows, which differ by what holds it: a template's data
 * contract needs an example, a data type does not (contract ADR 0009).
 */
export interface SchemaRules {
  /** Whether at least one example is required, so the last cannot be deleted. Default true. */
  examplesRequired?: boolean;
  /**
   * What the schema's root may be, a filter on the root type: only an object, the default, which
   * a data contract needs; or other field types too, which a data type allows.
   */
  rootTypes?: RootTypes;
  /**
   * Whether the schema's formats are checked, as stored (contract ADR 0009 part 2): a template's
   * `checkFormats`, null when it has none and its dialect decides. Left out, the editor offers no
   * setting and checks formats, as it does for a data type.
   */
  checkFormats?: boolean | null;
  /**
   * Whether rich text with fields (standard texts, an alpha feature) is offered as a field type.
   * Default false; a field already of that type keeps it either way.
   */
  textFields?: boolean;
  /**
   * The standard texts of the catalog, for choosing what a rich-text field offers from them. Left
   * out, the field's tags and text keys are typed.
   */
  texts?: OfferableText[];
  /** The catalogs a source can name, the template's own first; given with {@link texts}. */
  textCatalogs?: TextCatalog[];
}

export class SchemaEditorState extends EventTarget {
  private _committedSchema: JsonSchema | null;
  private _committedExamples: DataExample[];

  private _draftSchema: JsonSchema | null;
  private _draftExamples: DataExample[];

  private _schemaEditMode: SchemaEditMode = 'visual';
  private _rawJsonSchema: object | null = null;

  private _callbacks: SaveCallbacks;
  private readonly _examplesRequired: boolean;
  private readonly _rootTypes: RootTypes;
  private readonly _textFields: boolean;
  private readonly _texts: OfferableText[] | undefined;
  private readonly _textCatalogs: TextCatalog[] | undefined;
  private readonly _offersFormatChecks: boolean;
  /** A schema that did not exist yet when the editor opened checks formats from its first save. */
  private readonly _newSchema: boolean;
  private _committedCheckFormats: boolean | null;
  private _draftCheckFormats: boolean | null;

  constructor(
    initialSchema: JsonSchema | null,
    initialExamples: DataExample[],
    callbacks: SaveCallbacks,
    rules: SchemaRules = {},
  ) {
    super();
    this._examplesRequired = rules.examplesRequired ?? true;
    this._rootTypes = rules.rootTypes ?? OBJECT_ROOT;
    this._textFields = rules.textFields ?? false;
    this._texts = rules.texts;
    this._textCatalogs = rules.textCatalogs;
    this._offersFormatChecks = rules.checkFormats !== undefined;
    this._newSchema = initialSchema === null;
    this._committedCheckFormats = rules.checkFormats ?? null;
    this._draftCheckFormats = this._committedCheckFormats;
    this._committedSchema = structuredClone(initialSchema);
    this._draftSchema = structuredClone(initialSchema);
    this._committedExamples = structuredClone(initialExamples);
    this._draftExamples = structuredClone(initialExamples);
    this._callbacks = callbacks;
  }

  // ---------------------------------------------------------------------------
  // Accessors
  // ---------------------------------------------------------------------------

  get schema(): JsonSchema | null {
    return this._draftSchema;
  }

  private _dataTypes: DataTypeResolver = new DataTypeResolver(null);
  private _resolvedFrom: JsonSchema | null = null;
  private _resolved: JsonSchema | null = null;

  /** The data types references are read in (ADR 0061 section 5); none by default. */
  setDataTypes(dataTypes: DataTypeResolver): void {
    this._dataTypes = dataTypes;
    this._resolvedFrom = null;
    this._resolved = null;
  }

  get dataTypes(): DataTypeResolver {
    return this._dataTypes;
  }

  /**
   * The schema the examples are shown, checked and filled by: the draft with each data type it
   * names followed (the field view). The draft itself when it names none.
   */
  get examplesSchema(): JsonSchema | null {
    const schema = this._draftSchema;
    if (schema !== this._resolvedFrom || this._resolved === null) {
      this._resolvedFrom = schema;
      this._resolved = this._dataTypes.resolveSchema(schema);
    }
    return this._resolved;
  }

  get dataExamples(): DataExample[] {
    return this._draftExamples;
  }

  isExampleCommitted(exampleId: string): boolean {
    return this._committedExamples.some((example) => example.id === exampleId);
  }

  /** Whether at least one example is required ([SchemaRules.examplesRequired]). */
  get examplesRequired(): boolean {
    return this._examplesRequired;
  }

  /** The catalog's standard texts, when the host gave them; see {@link SchemaRules.texts}. */
  get texts(): OfferableText[] | undefined {
    return this._texts;
  }

  /** The catalogs a source can name, when the host gave them; see {@link SchemaRules.textCatalogs}. */
  get textCatalogs(): TextCatalog[] | undefined {
    return this._textCatalogs;
  }

  /** Whether rich text with fields is offered; see {@link SchemaRules.textFields}. */
  get textFields(): boolean {
    return this._textFields;
  }

  /** What the schema's root may be; see {@link SchemaRules.rootTypes}. */
  get rootTypes(): RootTypes {
    return this._rootTypes;
  }

  canDeleteExample(exampleId: string): boolean {
    if (!this._draftExamples.some((example) => example.id === exampleId)) return false;
    if (!this._examplesRequired) return true;
    if (this._draftExamples.length <= 1) return false;
    if (!this.isExampleCommitted(exampleId)) return true;
    return this._draftExamples.some(
      (example) => example.id !== exampleId && this.isExampleCommitted(example.id),
    );
  }

  get schemaEditMode(): SchemaEditMode {
    return this._schemaEditMode;
  }

  get rawJsonSchema(): object | null {
    return this._rawJsonSchema;
  }

  /** Whether the editor offers the setting; see {@link SchemaRules.checkFormats}. */
  get offersFormatChecks(): boolean {
    return this._offersFormatChecks;
  }

  /** Whether the schema includes a data type, which checks its formats whatever the setting. */
  get formatChecksLocked(): boolean {
    const schema = this.schemaToSave;
    return schema !== null && includesDataType(schema as unknown as SchemaObject);
  }

  /**
   * Whether the schema's formats are checked as it stands, the contract's rule
   * (`checksFormats`): the setting, else what the dialect does, and always where a data type is
   * included. Always where the editor offers no setting.
   */
  get checkFormats(): boolean {
    if (!this._offersFormatChecks) return true;
    const schema = (this.schemaToSave ?? {}) as unknown as SchemaObject;
    return checksFormats(this._checkFormatsToSave ?? null, schema);
  }

  /** Sets whether the schema's formats are checked; part of the schema's unsaved changes. */
  setCheckFormats(checkFormats: boolean): void {
    this._draftCheckFormats = checkFormats;
    this._fireChange();
  }

  /**
   * The setting a save sends: as changed or stored, true for a schema new in this editor, and
   * nothing (the stored setting is kept) for a template without one or where none is offered.
   */
  private get _checkFormatsToSave(): boolean | undefined {
    if (!this._offersFormatChecks) return undefined;
    return this._draftCheckFormats ?? (this._newSchema ? true : undefined);
  }

  get isSchemaDirty(): boolean {
    if (this._draftCheckFormats !== this._committedCheckFormats) return true;
    return JSON.stringify(this.schemaToSave) !== JSON.stringify(this._committedSchema);
  }

  get isExamplesDirty(): boolean {
    return JSON.stringify(this._draftExamples) !== JSON.stringify(this._committedExamples);
  }

  get isDirty(): boolean {
    return this.isSchemaDirty || this.isExamplesDirty;
  }

  // ---------------------------------------------------------------------------
  // Schema mutations
  // ---------------------------------------------------------------------------

  setDraftSchema(schema: JsonSchema | null): void {
    this._draftSchema = schema;
    this._fireChange();
  }

  setRawJsonSchema(schema: object | null, mode: SchemaEditMode, asCommitted = false): void {
    this._rawJsonSchema = schema ? structuredClone(schema) : null;
    this._schemaEditMode = mode;
    // Also update the draft schema for validation purposes (cast through unknown)
    this._draftSchema = schema as unknown as JsonSchema | null;
    if (asCommitted) {
      this._committedSchema = structuredClone(this._draftSchema);
    }
    this._fireChange();
  }

  // ---------------------------------------------------------------------------
  // Example mutations
  // ---------------------------------------------------------------------------

  setDraftExamples(examples: DataExample[]): void {
    this._draftExamples = examples;
    this._fireChange();
  }

  addDraftExample(example: DataExample): void {
    this._draftExamples = [...this._draftExamples, example];
    this._fireChange();
  }

  updateDraftExample(id: string, updates: Partial<DataExample>): void {
    this._draftExamples = this._draftExamples.map((e) => (e.id === id ? { ...e, ...updates } : e));
    this._fireChange();
  }

  deleteDraftExample(id: string): void {
    this._draftExamples = this._draftExamples.filter((e) => e.id !== id);
    this._fireChange();
  }

  // ---------------------------------------------------------------------------
  // Save operations
  // ---------------------------------------------------------------------------

  /** The schema a save stores: the raw JSON in JSON-only mode, else the draft. */
  get schemaToSave(): JsonSchema | null {
    return this._schemaEditMode === 'json-only'
      ? (this._rawJsonSchema as unknown as JsonSchema | null)
      : this._draftSchema;
  }

  /** Whether the host measures schemas: without a check the editor warns about nothing. */
  get canCheckCompatibility(): boolean {
    return this._callbacks.checkCompatibility !== undefined;
  }

  /**
   * What the schema a save would store breaks: the host's check, which keeps the baseline too.
   * Asked unsaved or not, since a saved schema can still break what the baseline accepts. Nothing
   * when the host offers no check.
   */
  async checkBreakingChanges(): Promise<CompatibilityResult> {
    if (!this._callbacks.checkCompatibility) return { breakingChanges: [] };
    const checkFormats = this._checkFormatsToSave;
    return checkFormats === undefined
      ? this._callbacks.checkCompatibility(this.schemaToSave)
      : this._callbacks.checkCompatibility(this.schemaToSave, { checkFormats });
  }

  async saveSchema(forceUpdate = false, includeExamples = false): Promise<SaveSchemaResult> {
    if (!this._callbacks.onSaveSchema) {
      return { success: false, error: 'Failed to save schema' };
    }

    try {
      const schemaToSave = this.schemaToSave;
      const examples = includeExamples ? this._draftExamples : undefined;
      const checkFormats = this._checkFormatsToSave;
      // What is saved is what is sent now: the author can go on editing until the answer comes.
      const sentSchema = structuredClone(schemaToSave);
      const sentExamples = structuredClone(examples);
      const sentFromSetting = this._draftCheckFormats;
      // Where there is no setting to send, the host is called as it was before there was one.
      const result = await (checkFormats === undefined
        ? this._callbacks.onSaveSchema(schemaToSave, forceUpdate, examples)
        : this._callbacks.onSaveSchema(schemaToSave, forceUpdate, examples, checkFormats));
      if (result.success) {
        if (checkFormats !== undefined) {
          this._committedCheckFormats = checkFormats;
          if (this._draftCheckFormats === sentFromSetting) this._draftCheckFormats = checkFormats;
        }
        this._committedSchema = sentSchema;
        this._fireChange();
        if (sentExamples) this._commitExamples(sentExamples, result.dataExamples);
      }
      return {
        success: result.success,
        warnings: result.warnings,
        errors: result.errors,
        error: result.error,
      };
    } catch (error) {
      return {
        success: false,
        error: error instanceof Error ? error.message : 'Failed to save schema',
      };
    }
  }

  async saveExamples(examplesToSave?: DataExample[]): Promise<SaveExamplesResult> {
    const examples = examplesToSave ?? this._draftExamples;

    if (!this._callbacks.onSaveDataExamples) {
      return { success: false };
    }

    try {
      const sentExamples = structuredClone(examples);
      const result = await this._callbacks.onSaveDataExamples(examples);
      if (result.success) {
        if (examplesToSave) this._draftExamples = examplesToSave;
        this._commitExamples(sentExamples, result.dataExamples);
      }
      return {
        success: result.success,
        warnings: result.warnings,
        errors: result.errors,
        error: result.error,
      };
    } catch (error) {
      return {
        success: false,
        error: error instanceof Error ? error.message : 'Failed to save examples',
      };
    }
  }

  async saveSingleExample(
    exampleId: string,
    updates: { name?: string; data?: JsonObject },
    forceUpdate = false,
  ): Promise<UpdateDataExampleResult> {
    if (!this._callbacks.onUpdateDataExample) {
      return { success: false };
    }

    try {
      const result = await this._callbacks.onUpdateDataExample(exampleId, updates, forceUpdate);
      if (result.success && result.example) {
        const stored = result.example;
        const withStored = (examples: DataExample[]) =>
          examples.map((e) => (e.id === exampleId ? stored : e));
        this._draftExamples = withStored(this._draftExamples);
        this._committedExamples = structuredClone(withStored(this._committedExamples));
        this._fireChange();
      }
      return result;
    } catch (error) {
      return {
        success: false,
        errors: {
          _: [
            {
              path: '',
              message: error instanceof Error ? error.message : 'Failed to save example',
            },
          ],
        },
      };
    }
  }

  async deleteSingleExample(exampleId: string): Promise<{ success: boolean }> {
    if (!this.canDeleteExample(exampleId)) {
      return { success: false };
    }

    if (!this.isExampleCommitted(exampleId)) {
      this.deleteDraftExample(exampleId);
      return { success: true };
    }

    if (!this._callbacks.onDeleteDataExample) {
      return { success: false };
    }

    try {
      const result = await this._callbacks.onDeleteDataExample(exampleId);
      if (result.success) {
        this._draftExamples = this._draftExamples.filter((e) => e.id !== exampleId);
        this._committedExamples = this._committedExamples.filter((e) => e.id !== exampleId);
        this._fireChange();
      }
      return result;
    } catch {
      return { success: false };
    }
  }

  // ---------------------------------------------------------------------------
  // Discard
  // ---------------------------------------------------------------------------

  discardDraft(): void {
    this._draftCheckFormats = this._committedCheckFormats;
    this._draftSchema = structuredClone(this._committedSchema);
    this._draftExamples = structuredClone(this._committedExamples);
    this._fireChange();
  }

  // ---------------------------------------------------------------------------
  // Internal
  // ---------------------------------------------------------------------------

  /** The ids the last save gave the examples (`new id` by old id), for a selection to follow. */
  get storedIds(): Map<string, string> {
    return this._storedIds;
  }

  private _storedIds = new Map<string, string>();

  /**
   * Records [sent] as saved, under the ids the server stored them with ([stored]): it addresses
   * each by its key, which it derives for an example that has none, so an id the editor gave a new
   * example is replaced (matched by position, which the server keeps). The examples being edited
   * take the new ids and keep what was changed since they were sent.
   */
  private _commitExamples(sent: DataExample[], stored: DataExample[] | undefined): void {
    this._storedIds = new Map();
    if (stored && stored.length === sent.length) {
      sent.forEach((example, index) => {
        if (example.id !== stored[index].id) this._storedIds.set(example.id, stored[index].id);
      });
    }
    const withStoredId = (example: DataExample) => {
      const id = this._storedIds.get(example.id);
      return id === undefined ? example : { ...example, id };
    };
    this._committedExamples = sent.map(withStoredId);
    this._draftExamples = this._draftExamples.map(withStoredId);
    this._fireChange();
  }

  private _fireChange(): void {
    this.dispatchEvent(new Event('change'));
  }
}

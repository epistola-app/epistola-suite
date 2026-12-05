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
  SaveCallbacks,
  SaveExamplesResult,
  SaveSchemaResult,
  SchemaEditMode,
  UpdateDataExampleResult,
} from './types.js';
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
}

export class SchemaEditorState extends EventTarget {
  private _committedSchema: JsonSchema | null;
  private _committedExamples: DataExample[];

  private _draftSchema: JsonSchema | null;
  private _draftExamples: DataExample[];

  private _schemaEditMode: SchemaEditMode = 'visual';
  private _rawJsonSchema: object | null = null;
  private _committedRawJsonSchema: object | null = null;

  private _callbacks: SaveCallbacks;
  private readonly _examplesRequired: boolean;
  private readonly _rootTypes: RootTypes;

  constructor(
    initialSchema: JsonSchema | null,
    initialExamples: DataExample[],
    callbacks: SaveCallbacks,
    rules: SchemaRules = {},
  ) {
    super();
    this._examplesRequired = rules.examplesRequired ?? true;
    this._rootTypes = rules.rootTypes ?? OBJECT_ROOT;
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

  get isSchemaDirty(): boolean {
    if (this._schemaEditMode === 'json-only') {
      return JSON.stringify(this._rawJsonSchema) !== JSON.stringify(this._committedRawJsonSchema);
    }
    return JSON.stringify(this._draftSchema) !== JSON.stringify(this._committedSchema);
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
      this._committedRawJsonSchema = schema ? structuredClone(schema) : null;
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
    return this._callbacks.checkCompatibility(this.schemaToSave);
  }

  async saveSchema(forceUpdate = false, includeExamples = false): Promise<SaveSchemaResult> {
    if (!this._callbacks.onSaveSchema) {
      return { success: false, error: 'Failed to save schema' };
    }

    try {
      const schemaToSave = this.schemaToSave;
      const examples = includeExamples ? this._draftExamples : undefined;
      const result = await this._callbacks.onSaveSchema(schemaToSave, forceUpdate, examples);
      if (result.success) {
        this._markSchemaCommitted();
        if (includeExamples) {
          this._adoptStoredExamples(result.dataExamples);
          this._markExamplesCommitted();
        }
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
      const result = await this._callbacks.onSaveDataExamples(examples);
      if (result.success) {
        this._draftExamples = examples;
        this._adoptStoredExamples(result.dataExamples);
        this._markExamplesCommitted();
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
        this._draftExamples = this._draftExamples.map((e) =>
          e.id === exampleId ? result.example! : e,
        );
        this._markExamplesCommitted();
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
    this._draftSchema = structuredClone(this._committedSchema);
    this._draftExamples = structuredClone(this._committedExamples);
    this._fireChange();
  }

  // ---------------------------------------------------------------------------
  // Internal
  // ---------------------------------------------------------------------------

  private _markSchemaCommitted(): void {
    this._committedSchema = structuredClone(this._draftSchema);
    if (this._schemaEditMode === 'json-only') {
      this._committedRawJsonSchema = structuredClone(this._rawJsonSchema);
    }
    this._fireChange();
  }

  /** The ids the last save gave the examples (`new id` by old id), for a selection to follow. */
  get storedIds(): Map<string, string> {
    return this._storedIds;
  }

  private _storedIds = new Map<string, string>();

  /**
   * Takes the examples as the server stored them: it addresses each by its key, which it derives
   * for an example that has none, so an id the editor gave a new example is replaced (matched by
   * position, which the server keeps).
   */
  private _adoptStoredExamples(stored: DataExample[] | undefined): void {
    this._storedIds = new Map();
    if (!stored || stored.length !== this._draftExamples.length) return;
    this._draftExamples.forEach((draft, index) => {
      if (draft.id !== stored[index].id) this._storedIds.set(draft.id, stored[index].id);
    });
    this._draftExamples = this._draftExamples.map((draft, index) => ({
      ...draft,
      id: stored[index].id,
    }));
  }

  private _markExamplesCommitted(): void {
    this._committedExamples = structuredClone(this._draftExamples);
    this._fireChange();
  }

  private _fireChange(): void {
    this.dispatchEvent(new Event('change'));
  }
}

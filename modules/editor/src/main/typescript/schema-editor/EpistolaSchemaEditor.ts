// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * EpistolaSchemaEditor — Root Lit element for the schema editor.
 *
 * Two tabs: "Schema" and "Test Data".
 * Owns a SchemaEditorState instance, manages all UI state, delegates
 * rendering to section render functions.
 * Light DOM (no Shadow DOM) for design system CSS integration.
 *
 * Schema mutations happen through SchemaCommands, with VisualSchema as the
 * primary editing state. JSON Schema conversion only happens on load and save.
 * A snapshot-based undo/redo stack tracks history.
 *
 * Example edits also have per-example undo/redo via SnapshotHistory<JsonObject>.
 * All examples are validated against the schema, with inline field errors and
 * chip-level badges.
 */

import { basedOnOf } from './schema/based-on.js';
import { dialectProblems, inWrittenDialect } from './schema/dialect.js';
import { SCHEMA_FINDING_CODES } from '@epistola.app/epistola-catalog';
import { LitElement, html, nothing, render as renderLit } from 'lit';
import { customElement, state } from 'lit/decorators.js';
import { nanoid } from 'nanoid';
import { SchemaEditorState, type SchemaRules } from './SchemaEditorState.js';
import { DataTypeResolver, type ReachableDataTypes } from './data-types.js';
import { insideTakenValue, keepExampleReferences } from './examples/example-references.js';

/** What the schema's references are read in (ADR 0061 section 5). */
export interface SchemaReferences {
  /** The data types the page's catalog version reaches; without them none is followed. */
  dataTypes?: ReachableDataTypes | null;
  /** The key of the data type being edited, when it is one: it cannot name itself. */
  self?: string | null;
}
import {
  allowsValueRoot,
  isValueRoot,
  OBJECT_ROOT,
  type RootTypes,
  toObjectRoot,
  toValueRoot,
  unwrapData,
  unwrapExamples,
  unwrapSchema,
  VALUE_FIELD_ID,
  wrapData,
  wrapDataPath,
  wrapExamples,
  wrapSchema,
} from './schema/value-root.js';
import type {
  BreakingChange,
  CompatibilityResult,
  DataExample,
  JsonObject,
  JsonSchema,
  JsonValue,
  SaveCallbacks,
  BindingCandidate,
  SchemaEditMode,
  SchemaField,
  SchemaFieldType,
  SchemaFieldUpdate,
  ValidationError,
  VisualSchema,
} from './types.js';
import {
  jsonSchemaToVisualSchema,
  saysNothing,
  visualSchemaToJsonSchema,
} from './schema/conversion.js';
import { validateSchemaFields } from './schema/field-validation.js';
import type { SchemaCommand } from './schema/commands.js';
import { SchemaCommandHistory } from './schema/command-history.js';
import {
  fieldTargetAncestorIds,
  findFieldPath,
  reconcileFieldSelection,
} from './schema/field-location.js';
import { SnapshotHistory } from './schema/snapshot-history.js';
import {
  applyExampleEffect,
  ExampleEffectHistory,
  revertExampleEffect,
  type ExampleDataEffect,
} from './schema/example-effects.js';
import {
  detectMigrations,
  applyAllMigrations,
  type MigrationSuggestion,
} from './schema/migration.js';
import { validateDataAgainstSchema } from './schema/validation.js';
import type { CompatibilityIssue } from './schema/compatibility.js';
import {
  normalizeSchemaForVisualEditor,
  type SchemaNormalizationChange,
} from './schema/normalization.js';
import { validateDataContractSchema } from './schema/contract-schema.js';
import {
  renderSchemaSection,
  type SchemaUiState,
  type SchemaSectionCallbacks,
} from './sections/SchemaSection.js';
import {
  renderExamplesSection,
  type ExamplesUiState,
  type ExamplesSectionCallbacks,
} from './sections/ExamplesSection.js';
import { renderMigrationDialog, migrationKey } from './sections/MigrationAssistant.js';
import { renderJsonSchemaView } from './sections/JsonSchemaView.js';
import { renderImportSchemaDialog } from './sections/ImportSchemaDialog.js';
import { setNestedValue } from './sections/ExampleForm.js';
import { buildFieldErrorMap, countDistinctErrorPaths } from './validation-display.js';
import { renderContractSaveControls } from './sections/ContractSaveBar.js';
import {
  renderClientValidationBanner,
  renderValidationErrorsAlert,
} from './sections/ValidationErrorsAlert.js';
import { applySchemaDefaults, completeExampleFromSchema } from './examples/example-generation.js';

/** How long schema edits pause before the editor asks what saving would break. */
export const BREAKING_CHANGES_CHECK_DELAY_MS = 300;

/** A note on a breaking change the check cannot be certain of, such as a changed pattern. */
function renderUncertain(change: BreakingChange) {
  return change.certain === false
    ? html` <span class="dc-breaking-change-uncertain">(counted to be safe)</span>`
    : nothing;
}

/** The schema as it would be saved, and how it is shown. */
interface SchemaDocument {
  schema: JsonSchema | null;
  mode: SchemaEditMode;
  compatibilityIssues: CompatibilityIssue[];
  normalizationChanges: SchemaNormalizationChange[];
  normalizationSource: 'import' | 'load';
}

/** The fields of data types among [fields], outside any list, each by its path from them. */
function dataTypeFieldsIn(
  fields: SchemaField[],
  prefix: string[] = [],
): Array<{ ref: string; path: string[] }> {
  return fields.flatMap((field) =>
    field.type === 'dataType'
      ? [{ ref: field.ref, path: [...prefix, field.name] }]
      : field.type === 'object'
        ? dataTypeFieldsIn(field.nestedFields ?? [], [...prefix, field.name])
        : [],
  );
}

/** Where the field [fieldId] sits: the fields of the object holding it, their path, and whether a list holds them. */
function holderOf(
  fields: SchemaField[],
  fieldId: string,
  path: string[] = [],
  inList = false,
): { fields: SchemaField[]; path: string[]; inList: boolean } | null {
  for (const field of fields) {
    if (field.id === fieldId) return { fields, path, inList };
    if ((field.type === 'object' || field.type === 'array') && field.nestedFields) {
      const found =
        field.type === 'object'
          ? holderOf(field.nestedFields, fieldId, [...path, field.name], inList)
          : // An item of a list starts again: its fields are read from the item.
            holderOf(field.nestedFields, fieldId, [], true);
      if (found) return found;
    }
  }
  return null;
}

const jsonataName = (name: string) =>
  /^[A-Za-z_][A-Za-z0-9_]*$/.test(name) ? name : `\`${name}\``;

/**
 * Where a role of the rich-text field [fieldId] can be bound (ADR 0059): each object of a data type
 * the field reaches outside a list, as the binding that reads it from the object holding the field —
 * by name within that object, through `$$` from the whole of the data — and the data type the
 * schema is based on, which is the data itself.
 */
export function bindingCandidatesOf(schema: VisualSchema, fieldId: string): BindingCandidate[] {
  const holder = holderOf(schema.fields, fieldId);
  if (!holder) return [];
  const atRoot = holder.path.length === 0 && !holder.inList;
  const out: BindingCandidate[] = [];
  const seen = new Set<string>();
  const add = (ref: string, binding: string) => {
    if (seen.has(binding)) return;
    seen.add(binding);
    out.push({ ref, binding });
  };
  for (const { ref, path } of dataTypeFieldsIn(holder.fields))
    add(ref, path.map(jsonataName).join('.'));
  if (!atRoot) {
    for (const { ref, path } of dataTypeFieldsIn(schema.fields)) {
      // Reached already from the holder, by a shorter name.
      const within =
        !holder.inList &&
        holder.path.every((name, i) => path[i] === name) &&
        path.length > holder.path.length;
      if (!within) add(ref, `$$.${path.map(jsonataName).join('.')}`);
    }
  }
  if (schema.basedOn) add(schema.basedOn, atRoot ? '$' : '$$');
  return out;
}

@customElement('epistola-schema-editor')
export class EpistolaSchemaEditor extends LitElement {
  override createRenderRoot() {
    return this;
  }

  // ---------------------------------------------------------------------------
  // External state (injected via init())
  // ---------------------------------------------------------------------------

  contractState?: SchemaEditorState;

  // ---------------------------------------------------------------------------
  // Schema editing state (VisualSchema is the primary editing state)
  // ---------------------------------------------------------------------------

  @state() private _visualSchema: VisualSchema = { fields: [] };
  /** How the text names what holds the schema, such as "data contract" or "data type". */
  private _subject = 'data contract';

  /** Whether the schema edited is a data type's, which is always 2020-12 (contract ADR 0009 part 2). */
  private _dataType = false;
  private _commandHistory = new SchemaCommandHistory();
  /**
   * What each schema command did to the examples, in step with [_commandHistory]: a rename moves
   * example values and a removal takes them out, so undoing the command has to put them back.
   */
  private _exampleEffects = new ExampleEffectHistory();
  /**
   * The schema as it would be saved and how it was shown before each schema change, in step with
   * [_commandHistory]. The visual schema alone cannot bring back a schema shown read-only, or one
   * stored with the references it is shown without.
   */
  private _schemaDocuments = new SnapshotHistory<SchemaDocument>();

  // ---------------------------------------------------------------------------
  // UI state (reactive via @state())
  // ---------------------------------------------------------------------------

  // Schema tab UI state
  @state() private _schemaWarnings: ValidationError[] = [];
  @state() private _schemaFieldErrors: ValidationError[] = [];
  @state() private _expandedFields = new Set<string>();
  @state() private _selectedFieldId: string | null = null;
  private _pendingFieldNameFocus: { fieldId: string; selectAll: boolean } | null = null;
  @state() private _jsonPanelOpen = false;
  @state() private _compatibilityIssues: CompatibilityIssue[] = [];
  @state() private _normalizationChanges: SchemaNormalizationChange[] = [];
  /** Whether the shown conversions came from an import or from opening a stored schema. */
  private _normalizationSource: 'import' | 'load' = 'load';

  // Import dialog state
  @state() private _showImportDialog = false;
  @state() private _importParseError: string | null = null;

  // Copy feedback
  @state() private _copySuccess = false;

  // Examples tab UI state
  @state() private _editingExampleId: string | null = null;

  // Read-only mode (disables all editing controls)
  @state() private _readOnly = false;

  // Unified save state
  @state() private _saving = false;
  @state() private _saveSuccess = false;
  @state() private _saveError: string | null = null;
  @state() private _saveValidationErrors: ValidationError[] = [];
  @state() private _canForceSave = false;
  private _saveControlsContainer: HTMLElement | null = null;
  private _validationAlertContainer: HTMLElement | null = null;

  // Per-example undo/redo stacks
  private _exampleHistories = new Map<string, SnapshotHistory<JsonObject>>();
  private _generatingExampleIds = new Set<string>();
  @state() private _exampleCanUndo = false;
  @state() private _exampleCanRedo = false;

  // Validation errors for all examples (keyed by example ID)
  @state() private _exampleValidationErrors = new Map<string, ValidationError[]>();

  // Migration dialog state
  @state() private _showMigrationDialog = false;
  @state() private _pendingMigrations: MigrationSuggestion[] = [];
  @state() private _selectedMigrations = new Set<string>();

  // Breaking changes (live banner + confirmation dialog)
  /** What saving the schema would break, as the server last answered for it. */
  @state() private _breakingChanges: BreakingChange[] = [];
  /** What the host measured [_breakingChanges] against, to show; absent when it names nothing. */
  @state() private _breakingChangesBaseline: string | undefined;
  @state() private _showBreakingChangesDialog = false;
  private _breakingChangesAcknowledged = false;
  /** The pending check after a schema edit, run once edits pause. */
  private _breakingChangesTimer: ReturnType<typeof setTimeout> | null = null;
  /** Counts checks, so an answer that arrives after a later check's is dropped. */
  private _breakingChangesRun = 0;

  // Timers
  private _successTimer?: ReturnType<typeof setTimeout>;

  // Event listener refs
  private _boundBeforeUnload = this._handleBeforeUnload.bind(this);
  private _boundKeyDown = this._handleKeyDown.bind(this);

  // ---------------------------------------------------------------------------
  // Initialization
  // ---------------------------------------------------------------------------

  init(
    initialSchema: JsonSchema | null,
    initialExamples: DataExample[],
    callbacks: SaveCallbacks,
    readOnly = false,
    rules: SchemaRules = {},
    subject = 'data contract',
    references: SchemaReferences = {},
  ): void {
    this._readOnly = readOnly;
    this._subject = subject;
    this._dataType = (references.self ?? null) !== null;
    this._normalizationChanges = [];
    const rootTypes = rules.rootTypes ?? OBJECT_ROOT;
    const dataTypes = new DataTypeResolver(references.dataTypes ?? null, references.self ?? null);
    // A root other than an object, where the rules allow one, is edited as the one field that
    // holds it, when the visual editor can show that field; the examples are wrapped to match.
    const valueRoot =
      initialSchema !== null &&
      allowsValueRoot(rootTypes) &&
      this._holdsValue(initialSchema, dataTypes) &&
      normalizeSchemaForVisualEditor(wrapSchema(initialSchema)).schema !== null;
    const loadedSchema = valueRoot ? wrapSchema(initialSchema) : initialSchema;
    this.contractState = new SchemaEditorState(
      loadedSchema,
      valueRoot ? wrapExamples(initialExamples) : initialExamples,
      this._hostCallbacks(callbacks, rootTypes),
      rules,
    );
    this.contractState.setDataTypes(dataTypes);

    this.contractState.addEventListener('change', () => {
      this.requestUpdate();
    });

    // A schema supplied through REST or a catalog is shown the way an import
    // would show it, but stays stored as it is until the author saves a change.
    // A schema that cannot be shown as fields uses JSON-only schema mode while
    // its examples stay editable.
    let editableSchema: JsonSchema | null = loadedSchema;
    this._normalizationSource = 'load';
    if (loadedSchema) {
      const normalization = normalizeSchemaForVisualEditor(loadedSchema);
      this._compatibilityIssues = normalization.issues;
      if (normalization.schema) {
        editableSchema = normalization.schema;
        this._normalizationChanges = normalization.changes;
      } else {
        this.contractState.setRawJsonSchema(loadedSchema, 'json-only', true);
      }
    }

    // Convert initial JSON Schema to VisualSchema once — this is now the primary editing state
    this._visualSchema = jsonSchemaToVisualSchema(editableSchema);
    if (valueRoot) this._visualSchema.valueRoot = true;
    this._commandHistory.clear();
    this._exampleEffects.clear();
    this._schemaDocuments.clear();
    this._clearBreakingChanges();
    // What the stored schema already breaks of the host's baseline shows from the start.
    if (this.contractState.canCheckCompatibility) void this._checkBreakingChanges();

    // Pre-select first field if available
    if (this._visualSchema.fields.length > 0) {
      this._selectedFieldId = this._visualSchema.fields[0].id;
    }

    // Pre-select first example if available
    if (initialExamples.length > 0) {
      this._editingExampleId = initialExamples[0].id;
    }

    // Validate all examples on init
    this._revalidate();
  }

  /**
   * Whether [schema]'s root is a value: not an object, nor only an object data type, which is
   * based on, as a contract's root can be.
   */
  private _holdsValue(schema: JsonSchema | JsonObject, dataTypes: DataTypeResolver): boolean {
    if (!isValueRoot(schema)) return false;
    const ref = basedOnOf(schema);
    return ref === null || !dataTypes.isObject(ref);
  }

  /** Whether the schema's root is a value the one field {@link VALUE_FIELD_ID} holds. */
  private get _valueRoot(): boolean {
    return this._visualSchema.valueRoot === true;
  }

  /**
   * The host's callbacks as the editor calls them: under a value root the host is given the
   * value's schema and data, and what it returns is wrapped again. Unchanged where the rules
   * allow only an object root.
   */
  private _hostCallbacks(callbacks: SaveCallbacks, rootTypes: RootTypes): SaveCallbacks {
    if (!allowsValueRoot(rootTypes)) return callbacks;
    const schemaOut = (schema: JsonSchema | null) =>
      this._valueRoot ? unwrapSchema(schema) : schema;
    const examplesOut = (examples: DataExample[]) =>
      this._valueRoot ? unwrapExamples(examples) : examples;
    const examplesIn = (examples: DataExample[] | undefined) =>
      examples && this._valueRoot ? wrapExamples(examples) : examples;
    const wrapped: SaveCallbacks = { ...callbacks };
    const { checkCompatibility, onSaveSchema, onSaveDataExamples, onUpdateDataExample } = callbacks;
    if (checkCompatibility) {
      wrapped.checkCompatibility = async (next, options) => {
        const valueRoot = this._valueRoot;
        const result = await (options === undefined
          ? checkCompatibility(schemaOut(next))
          : checkCompatibility(schemaOut(next), options));
        if (!valueRoot) return result;
        return {
          ...result,
          breakingChanges: result.breakingChanges.map((change) => ({
            ...change,
            path: wrapDataPath(change.path),
          })),
        };
      };
    }
    if (onSaveSchema) {
      wrapped.onSaveSchema = async (schema, forceUpdate, dataExamples, checkFormats) => {
        const args = [
          schemaOut(schema),
          forceUpdate,
          dataExamples && examplesOut(dataExamples),
        ] as const;
        const result = await (checkFormats === undefined
          ? onSaveSchema(...args)
          : onSaveSchema(...args, checkFormats));
        return { ...result, dataExamples: examplesIn(result.dataExamples) };
      };
    }
    if (onSaveDataExamples) {
      wrapped.onSaveDataExamples = async (examples) => {
        const result = await onSaveDataExamples(examplesOut(examples));
        return { ...result, dataExamples: examplesIn(result.dataExamples) };
      };
    }
    if (onUpdateDataExample) {
      wrapped.onUpdateDataExample = async (exampleId, updates, forceUpdate) => {
        const valueRoot = this._valueRoot;
        const data =
          valueRoot && updates.data !== undefined
            ? (unwrapData(updates.data) as unknown as JsonObject)
            : updates.data;
        const result = await onUpdateDataExample(exampleId, { ...updates, data }, forceUpdate);
        if (!valueRoot || !result.example) return result;
        return {
          ...result,
          example: { ...result.example, data: wrapData(result.example.data as JsonValue) },
        };
      };
    }
    return wrapped;
  }

  /** The schema as stored, to show or copy: a value root's own schema. */
  private _storedForm(schema: JsonSchema | null): JsonSchema | null {
    return this._valueRoot ? unwrapSchema(schema) : schema;
  }

  /**
   * Changes what the schema's root is: an object's fields, or a value of [type], the one field
   * holding it. The examples stay as they are, so what no longer fits shows as an error, and an
   * undo brings the schema back.
   */
  private _changeRootType(type: SchemaFieldType): void {
    if (type === 'object' && !this._valueRoot) return;
    if (type !== 'object' && this._valueRoot) {
      const updates: SchemaFieldUpdate = { type };
      if (type === 'array') updates.arrayItemType = 'string';
      this._executeCommand({ type: 'updateField', fieldId: VALUE_FIELD_ID, updates });
      return;
    }
    this._snapshotSchema();
    if (type === 'object') {
      this._visualSchema = toObjectRoot(this._visualSchema);
    } else {
      // A value is not based on a data type: the value's field may be one.
      const { basedOn: _basedOn, ...unbased } = this._visualSchema;
      this._visualSchema = toValueRoot(unbased, type);
    }
    this._selectedFieldId = this._visualSchema.fields[0]?.id ?? null;
    this._syncVisualSchemaToState();
    this._clearSaveStatus();
    this._revalidate();
    this._updateBreakingChanges();
  }

  /**
   * Bases the schema on the data type [ref], or on none: its own fields stay as they are, and the
   * examples too, so what no longer fits shows as an error, and an undo brings the schema back.
   */
  private _changeBasedOn(ref: string | null): void {
    if ((this._visualSchema.basedOn ?? null) === ref) return;
    this._snapshotSchema();
    const { basedOn: _previous, ...rest } = this._visualSchema;
    this._visualSchema = ref === null ? rest : { ...rest, basedOn: ref };
    this._syncVisualSchemaToState();
    this._clearSaveStatus();
    this._revalidate();
    this._updateBreakingChanges();
  }

  // ---------------------------------------------------------------------------
  // Lifecycle
  // ---------------------------------------------------------------------------

  override connectedCallback() {
    super.connectedCallback();
    window.addEventListener('beforeunload', this._boundBeforeUnload);
    window.addEventListener('keydown', this._boundKeyDown);
  }

  override updated(): void {
    this._renderExternalSaveControls();
    this._renderExternalValidationAlert();
    this._applyPendingFieldNameFocus();
  }

  override disconnectedCallback() {
    super.disconnectedCallback();
    window.removeEventListener('beforeunload', this._boundBeforeUnload);
    window.removeEventListener('keydown', this._boundKeyDown);
    if (this._successTimer) clearTimeout(this._successTimer);
    this._clearBreakingChanges();
    this._clearExternalSaveControls();
    this._clearExternalValidationAlert();
  }

  setSaveControlsContainer(container: HTMLElement | null): void {
    if (this._saveControlsContainer === container) return;

    this._clearExternalSaveControls();
    this._saveControlsContainer = container;
    this._renderExternalSaveControls();
    this.requestUpdate();
  }

  /** Host element for the save-validation-errors alert, rendered above the save bar. */
  setValidationAlertContainer(container: HTMLElement | null): void {
    if (this._validationAlertContainer === container) return;

    this._clearExternalValidationAlert();
    this._validationAlertContainer = container;
    this._renderExternalValidationAlert();
    this.requestUpdate();
  }

  // ---------------------------------------------------------------------------
  // Render
  // ---------------------------------------------------------------------------

  private get _hasExampleErrors(): boolean {
    for (const errors of this._exampleValidationErrors.values()) {
      if (errors.length > 0) return true;
    }
    return false;
  }

  private get _totalExampleErrorCount(): number {
    let total = 0;
    for (const errors of this._exampleValidationErrors.values()) {
      total += countDistinctErrorPaths(errors);
    }
    return total;
  }

  /** Whether there is an example, where the schema's rules require one. */
  private get _hasRequiredExample(): boolean {
    const state = this.contractState;
    return state !== undefined && (!state.examplesRequired || state.dataExamples.length > 0);
  }

  private get _hasSchemaFieldErrors(): boolean {
    return this._schemaFieldErrors.length > 0;
  }

  private get _saveBlocked(): boolean {
    return (
      !this._hasRequiredExample ||
      this._hasSchemaFieldErrors ||
      this._hasExampleErrors ||
      this._dialectProblems.length > 0
    );
  }

  /**
   * What keeps the schema being saved out of 2020-12 while a data type is involved (contract ADR
   * 0009 part 2): keywords that would mean something else there, or a `$schema` to set by hand.
   */
  private get _dialectProblems() {
    return dialectProblems(this.contractState?.schemaToSave ?? null, this._dataType);
  }

  /**
   * Generic, non-repeating summary lines for the top validation banner —
   * client-side issues are already pinpointed inline next to their field
   * (schema constraints) or in the Examples tab, so this only says how many,
   * not what each one is.
   */
  private get _clientValidationMessages(): string[] {
    const messages: string[] = [];
    // Only once there is something to save: a contract just opened for editing has nothing to warn about.
    if (!this._hasRequiredExample && (this.contractState?.isDirty ?? false)) {
      messages.push('Add at least one test data example before saving.');
    }
    const dialect = this._dialectProblems;
    if (dialect.length > 0) {
      const keywords = dialect.filter(
        (problem) => problem.code === SCHEMA_FINDING_CODES.KEYWORD_CHANGES_MEANING,
      );
      const other = dialect.filter(
        (problem) => problem.code !== SCHEMA_FINDING_CODES.KEYWORD_CHANGES_MEANING,
      );
      const parts = [`With a data type this ${this._subject} must be JSON Schema 2020-12.`];
      if (keywords.length > 0) {
        const named = keywords.map((problem) => `${problem.pointer} (${problem.message})`);
        parts.push(`Declaring it so would change what it accepts: rewrite ${named.join('; ')}.`);
      }
      other.forEach((problem) =>
        parts.push(`${problem.message.charAt(0).toUpperCase()}${problem.message.slice(1)}.`),
      );
      messages.push(parts.join(' '));
    }
    const issueCount =
      countDistinctErrorPaths(this._schemaFieldErrors) + this._totalExampleErrorCount;
    if (issueCount > 0) {
      messages.push(
        `${issueCount} validation issue${issueCount === 1 ? '' : 's'} — fix the highlighted fields below.`,
      );
    }
    return messages;
  }

  private _saveControlsState() {
    return {
      schemaDirty: this.contractState?.isSchemaDirty ?? false,
      examplesDirty: this.contractState?.isExamplesDirty ?? false,
      saving: this._saving,
      saveSuccess: this._saveSuccess,
      saveError: this._saveError,
      canForceSave: this._canForceSave,
      blocked: this._saveBlocked,
    };
  }

  private _saveControlsCallbacks() {
    return {
      onSave: () => this._saveAll(),
      onForceSave: () => this._executeForceSave(),
    };
  }

  private _renderExternalSaveControls(): void {
    if (!this._saveControlsContainer) return;

    renderLit(
      this._readOnly
        ? nothing
        : renderContractSaveControls(this._saveControlsState(), this._saveControlsCallbacks()),
      this._saveControlsContainer,
    );
  }

  private _clearExternalSaveControls(): void {
    if (this._saveControlsContainer) {
      renderLit(nothing, this._saveControlsContainer);
    }
  }

  private _renderExternalValidationAlert(): void {
    if (!this._validationAlertContainer) return;

    renderLit(
      renderValidationErrorsAlert(this._saveValidationErrors),
      this._validationAlertContainer,
    );
  }

  private _clearExternalValidationAlert(): void {
    if (this._validationAlertContainer) {
      renderLit(nothing, this._validationAlertContainer);
    }
  }

  override render() {
    if (!this.contractState) {
      return html`<div class="dc-empty-state">No data contract loaded.</div>`;
    }

    return html`
      <div class="dc-editor-layout">
        ${renderClientValidationBanner(this._clientValidationMessages, this._schemaWarnings)}
        <!-- Breaking changes banner -->
        ${
          this._breakingChanges.length > 0
            ? html`
                <div class="dc-breaking-changes-banner">
                  <div class="dc-breaking-changes-banner-title">
                    ${this._breakingChanges.length} breaking
                    change${this._breakingChanges.length === 1 ? '' : 's'}${
                      this._breakingChangesBaseline
                        ? ` compared with ${this._breakingChangesBaseline}`
                        : ''
                    }
                  </div>
                  ${this._breakingChanges.map(
                    (c) => html`
                      <span
                        class="dc-breaking-change-chip dc-breaking-change-chip-${c.type.toLowerCase()}"
                      >
                        ${c.description}${renderUncertain(c)}
                      </span>
                    `,
                  )}
                </div>
              `
            : nothing
        }
        <!-- Page content: schema then examples -->
        <div class="dc-page-content">
          ${this._renderNormalizationNotice()} ${this._renderFormatChecks()}
          ${this._renderSchemaSection()} ${this._renderExamplesSection()}
        </div>
      </div>

      <!-- Breaking changes confirmation dialog -->
      ${
        this._showBreakingChangesDialog
          ? html`
              <dialog class="dc-dialog" open @close=${() => this._dismissBreakingChanges()}>
                <div class="dc-dialog-content">
                  <h3 class="dc-dialog-title">Breaking Changes</h3>
                  <p class="dc-dialog-description">
                    Saving adds changes that reject data
                    ${
                      this._breakingChangesBaseline
                        ? `${this._breakingChangesBaseline} accepts`
                        : 'accepted before'
                    },
                    which may affect the systems that send it. Are you sure you want to save?
                  </p>
                  <ul class="dc-breaking-changes-list">
                    ${this._breakingChanges
                      .filter((c) => !c.alreadySaved)
                      .map(
                        (c) => html`
                          <li class="dc-breaking-change dc-breaking-change-${c.type.toLowerCase()}">
                            <span class="dc-breaking-change-badge"
                              >${c.type.toLowerCase().replaceAll('_', ' ')}</span
                            >
                            ${c.description}${renderUncertain(c)}
                          </li>
                        `,
                      )}
                  </ul>
                  <div class="dc-dialog-actions">
                    <button
                      class="ep-btn ep-btn-outline ep-btn-sm"
                      @click=${() => this._dismissBreakingChanges()}
                    >
                      Cancel
                    </button>
                    <button
                      class="ep-btn ep-btn-primary ep-btn-sm"
                      @click=${() => this._confirmBreakingChanges()}
                    >
                      Save Anyway
                    </button>
                  </div>
                </div>
              </dialog>
            `
          : nothing
      }

      <!-- Migration dialog -->
      ${
        this._showMigrationDialog
          ? html`
              <dialog class="dc-dialog" open @close=${() => this._closeMigrationDialog()}>
                ${renderMigrationDialog(this._pendingMigrations, this._selectedMigrations, {
                  onApply: (selected) => this._applyMigrations(selected),
                  onForceSave: () => this._forceSave(),
                  onCancel: () => this._closeMigrationDialog(),
                  onToggleMigration: (m) => this._toggleMigration(m),
                  onSelectAll: () => this._selectAllMigrations(),
                  onSelectNone: () => this._selectNoneMigrations(),
                })}
              </dialog>
            `
          : nothing
      }

      <!-- Import schema dialog -->
      ${
        this._showImportDialog
          ? html`
              <dialog class="dc-dialog" open @close=${() => this._closeImportDialog()}>
                ${renderImportSchemaDialog(this._importParseError, {
                  onImportFromText: (text) => this._handleImportFromText(text),
                  onImportFromFile: (file) => this._handleImportFromFile(file),
                  onCancel: () => this._closeImportDialog(),
                })}
              </dialog>
            `
          : nothing
      }
    `;
  }

  // ---------------------------------------------------------------------------
  // Schema section
  // ---------------------------------------------------------------------------

  private _normalizationHeader(): string {
    const count = this._normalizationChanges.length;
    const conversions = `${count} conversion${count === 1 ? '' : 's'}`;
    return this._normalizationSource === 'import'
      ? `Schema normalized for visual editing — ${conversions} applied`
      : `References and compositions are shown inlined (${conversions}). A saved change stores them inlined.`;
  }

  private _renderNormalizationNotice(): unknown {
    if (this._normalizationChanges.length === 0) return nothing;

    return html`
      <div class="dc-compat-banner" role="status">
        <div class="dc-compat-banner-header">${this._normalizationHeader()}</div>
        <details class="dc-compat-details">
          <summary class="dc-compat-details-summary">Show conversion details</summary>
          <ul class="dc-compat-issue-list">
            ${this._normalizationChanges.map(
              (change) => html`
                <li>
                  <code>${change.path}</code>
                  ${change.description}
                </li>
              `,
            )}
          </ul>
        </details>
      </div>
    `;
  }

  /**
   * The switch for whether the contract's formats are checked (contract ADR 0009 part 2), where
   * the host offers the setting. Locked on, and saying why, where the contract includes a data type.
   */
  private _renderFormatChecks(): unknown {
    const state = this.contractState!;
    if (!state.offersFormatChecks) return nothing;
    const locked = state.formatChecksLocked;
    return html`
      <div class="dc-format-checks">
        <label class="ep-toggle">
          <input
            type="checkbox"
            data-testid="check-formats"
            aria-describedby="dc-format-checks-hint"
            .checked=${state.checkFormats}
            ?disabled=${this._readOnly || locked}
            @change=${(e: Event) => this._changeCheckFormats((e.target as HTMLInputElement).checked)}
          />
          <span class="ep-toggle-slider"></span>
        </label>
        <div>
          <div class="dc-format-checks-label">Check formats</div>
          <div class="dc-format-checks-hint" id="dc-format-checks-hint">
            ${
              locked
                ? 'Formats are always checked because the contract includes a data type.'
                : 'Values must match the format a field names, such as an email address or a date.'
            }
          </div>
        </div>
      </div>
    `;
  }

  private _changeCheckFormats(checkFormats: boolean): void {
    this.contractState!.setCheckFormats(checkFormats);
    this._revalidate();
    if (this.contractState!.canCheckCompatibility) this._updateBreakingChanges();
  }

  private _renderSchemaSection(): unknown {
    const state = this.contractState!;
    const isJsonOnly = state.schemaEditMode === 'json-only';

    const jsonSchemaViewCallbacks = {
      onCopyToClipboard: () => this._copyJsonSchemaToClipboard(),
      onImportSchema: () => this._openImportDialog(),
    };

    // JSON-only mode: no visual editor, just JSON view
    if (isJsonOnly) {
      return renderJsonSchemaView(
        state.rawJsonSchema,
        this._compatibilityIssues,
        this._copySuccess,
        jsonSchemaViewCallbacks,
      );
    }

    // Visual mode: schema editor + collapsible JSON panel
    const uiState: SchemaUiState = {
      fieldErrors: buildFieldErrorMap(this._schemaFieldErrors),
      canUndo: this._commandHistory.canUndo,
      canRedo: this._commandHistory.canRedo,
      selectedFieldId: this._selectedFieldId,
      readOnly: this._readOnly,
      jsonPanelOpen: this._jsonPanelOpen,
      rootTypes: state.rootTypes,
      textFields: state.textFields,
      texts: state.texts,
      textCatalogs: state.textCatalogs,
      bindingCandidates: (fieldId: string) => bindingCandidatesOf(this._visualSchema, fieldId),
      valueRoot: this._valueRoot,
      subject: this._subject,
      dataTypes: state.dataTypes,
    };

    const callbacks: SchemaSectionCallbacks = {
      onCommand: (command) => this._executeCommand(command),
      onToggleFieldExpand: (fieldId) => this._toggleFieldExpand(fieldId),
      onSelectField: (fieldId) => this._selectField(fieldId),
      onUndo: () => this._undo(),
      onRedo: () => this._redo(),
      onAddField: (parentFieldId) => this._addSchemaField(parentFieldId),
      onRequestFieldNameFocus: (fieldId, selectAll) =>
        this._queueFieldNameFocus(fieldId, selectAll),
      onImport: () => this._openImportDialog(),
      onToggleJson: () => {
        this._jsonPanelOpen = !this._jsonPanelOpen;
      },
      onChangeRootType: (type) => this._changeRootType(type),
      onChangeBasedOn: (ref) => this._changeBasedOn(ref),
    };

    return html`
      ${renderSchemaSection(this._visualSchema, uiState, callbacks, this._expandedFields)}
      ${
        this._jsonPanelOpen
          ? html`
              <div class="dc-json-panel">
                ${renderJsonSchemaView(
                  // The schema a save stores: the stored one until an edit rewrites it.
                  this._storedForm(state.schema),
                  [],
                  this._copySuccess,
                  jsonSchemaViewCallbacks,
                )}
              </div>
            `
          : nothing
      }
    `;
  }

  // ---------------------------------------------------------------------------
  // Examples tab
  // ---------------------------------------------------------------------------

  private _renderExamplesSection(): unknown {
    const state = this.contractState!;

    // Derive errors for selected example
    const errorsForSelected = this._editingExampleId
      ? (this._exampleValidationErrors.get(this._editingExampleId) ?? [])
      : [];
    const fieldErrorMap = buildFieldErrorMap(errorsForSelected);

    // Derive error counts per example for chip badges
    const exampleErrorCounts: Record<string, number> = {};
    for (const ex of state.dataExamples) {
      exampleErrorCounts[ex.id] = countDistinctErrorPaths(
        this._exampleValidationErrors.get(ex.id) ?? [],
      );
    }

    const uiState: ExamplesUiState = {
      editingId: this._editingExampleId,
      fieldErrorMap,
      validationErrorCount: fieldErrorMap.size,
      exampleErrorCounts,
      canUndo: this._exampleCanUndo,
      canRedo: this._exampleCanRedo,
      canGenerate: Boolean(
        state.examplesSchema?.properties && Object.keys(state.examplesSchema.properties).length > 0,
      ),
      readOnly: this._readOnly,
    };

    const callbacks: ExamplesSectionCallbacks = {
      onSelectExample: (id) => this._selectExample(id),
      onAddExample: () => this._addExample(),
      onDeleteExample: (id) => this._deleteExample(id),
      onUpdateExampleName: (id, name) => this._updateExampleName(id, name),
      onUpdateExampleData: (id, path, value) => this._updateExampleData(id, path, value),
      onGenerateExample: (id) => void this._generateExampleData(id),
      onUndo: () => this._undoExampleData(),
      onRedo: () => this._redoExampleData(),
    };

    return renderExamplesSection(state, uiState, callbacks);
  }

  // ---------------------------------------------------------------------------
  // Schema operations (command-based)
  // ---------------------------------------------------------------------------

  private _executeCommand(command: SchemaCommand): string | null {
    const prevSchema = this._visualSchema;
    const previousSelection = this._selectedFieldId;
    this._schemaDocuments.push(this._schemaDocument());
    this._visualSchema = this._commandHistory.execute(command, this._visualSchema);
    const effect = this._exampleEffectOf(command, prevSchema.fields);
    this._exampleEffects.push(effect);
    if (effect) this._applyExampleEffect(effect);
    this._syncVisualSchemaToState();
    this._clearSaveStatus();

    // Auto-select newly added fields
    if (command.type === 'addField') {
      const newFieldId = this._findNewFieldId(prevSchema.fields, this._visualSchema.fields);
      if (newFieldId) this._selectedFieldId = newFieldId;
      this._revalidate();
      this._updateBreakingChanges();
      return newFieldId;
    }

    if (command.type === 'deleteField') {
      this._selectedFieldId = reconcileFieldSelection(
        prevSchema.fields,
        this._visualSchema.fields,
        previousSelection,
      );
    }

    // Re-validate examples and recompute breaking changes
    this._revalidate();
    this._updateBreakingChanges();
    return null;
  }

  private _addSchemaField(parentFieldId: string | null): void {
    const expandedIds =
      parentFieldId === null
        ? []
        : fieldTargetAncestorIds(this._visualSchema.fields, parentFieldId);
    if (expandedIds.length > 0) {
      this._expandedFields = new Set([...this._expandedFields, ...expandedIds]);
    }

    const newFieldId = this._executeCommand({ type: 'addField', parentFieldId });
    if (newFieldId) this._queueFieldNameFocus(newFieldId, true);
  }

  /**
   * Asks again what saving the schema would break, once edits pause. The host's check answers
   * (`SaveCallbacks.checkCompatibility`): the editor keeps no rules of its own.
   */
  private _updateBreakingChanges(): void {
    if (this._breakingChangesTimer) clearTimeout(this._breakingChangesTimer);
    this._breakingChangesTimer = setTimeout(() => {
      this._breakingChangesTimer = null;
      void this._checkBreakingChanges();
    }, BREAKING_CHANGES_CHECK_DELAY_MS);
  }

  /** The check's answer for the schema as it is now, kept unless a later check has started. */
  private async _checkBreakingChanges(): Promise<BreakingChange[]> {
    if (this._breakingChangesTimer) {
      clearTimeout(this._breakingChangesTimer);
      this._breakingChangesTimer = null;
    }
    const run = ++this._breakingChangesRun;
    let result: CompatibilityResult;
    try {
      result = (await this.contractState?.checkBreakingChanges()) ?? { breakingChanges: [] };
    } catch {
      // Saving a draft reaches no caller, and the release measures the change again: a check
      // that fails warns about nothing rather than blocking the save.
      result = { breakingChanges: [] };
    }
    if (run === this._breakingChangesRun) {
      this._breakingChanges = result.breakingChanges;
      this._breakingChangesBaseline = result.baseline;
    }
    return result.breakingChanges;
  }

  /** Forgets the last answer, and any check still to come or under way. */
  private _clearBreakingChanges(): void {
    if (this._breakingChangesTimer) clearTimeout(this._breakingChangesTimer);
    this._breakingChangesTimer = null;
    this._breakingChangesRun++;
    this._breakingChanges = [];
    this._breakingChangesBaseline = undefined;
  }

  /**
   * What [command] does to the examples. A rename moves the field's values to the new name. A
   * removal takes them out: left in, they were invisible in the example editor, which shows only
   * what the schema knows, so nothing could remove them (#1519). Undo takes either back.
   */
  private _exampleEffectOf(
    command: SchemaCommand,
    prevFields: readonly SchemaField[],
  ): ExampleDataEffect | null {
    if (command.type === 'deleteField') {
      const removed = findFieldPath(prevFields, command.fieldId);
      return removed
        ? {
            type: 'remove',
            path: removed.path,
            name: removed.field.name,
            before: this._currentExampleData(),
          }
        : null;
    }
    if (command.type === 'updateField' && command.updates.name) {
      const renamed = findFieldPath(prevFields, command.fieldId);
      return renamed && renamed.field.name !== command.updates.name
        ? { type: 'rename', path: renamed.path, from: renamed.field.name, to: command.updates.name }
        : null;
    }
    return null;
  }

  /** Every example's data by id. */
  private _currentExampleData(): Record<string, JsonObject> {
    return Object.fromEntries(
      this.contractState!.dataExamples.map((example) => [example.id, example.data]),
    );
  }

  private _applyExampleEffect(effect: ExampleDataEffect): void {
    this._changeAllExampleData((data) => applyExampleEffect(data, effect));
  }

  private _revertExampleEffect(effect: ExampleDataEffect): void {
    this._changeAllExampleData((data, id) => revertExampleEffect(data, id, effect));
  }

  /** Changes every example's data and the snapshots of its own undo by [change]. */
  private _changeAllExampleData(change: (data: JsonObject, id: string) => JsonObject): void {
    const changeAndFollow = (data: JsonObject, id: string) => {
      const changed = change(data, id);
      this._exampleEffects.follow(data, changed);
      return changed;
    };
    for (const example of this.contractState!.dataExamples) {
      const updated = changeAndFollow(example.data, example.id);
      if (JSON.stringify(updated) !== JSON.stringify(example.data)) {
        this.contractState!.updateDraftExample(example.id, { data: updated });
      }
    }
    for (const [id, history] of this._exampleHistories) {
      history.map((snapshot) => changeAndFollow(snapshot, id));
    }
  }

  /** Replaces the data of [example] by [data], a change of the author's. */
  private _replaceExampleData(example: DataExample, data: JsonObject): void {
    this._exampleEffects.follow(example.data, data);
    this.contractState!.updateDraftExample(example.id, { data });
  }

  private _selectField(fieldId: string): void {
    this._selectedFieldId = fieldId;
  }

  /** Find a field ID that exists in newFields but not in oldFields (top-level or nested). */
  private _findNewFieldId(
    oldFields: readonly SchemaField[],
    newFields: readonly SchemaField[],
  ): string | null {
    const oldIds = new Set<string>();
    const collectIds = (fields: readonly SchemaField[]) => {
      for (const f of fields) {
        oldIds.add(f.id);
        if ((f.type === 'object' || f.type === 'array') && f.nestedFields) {
          collectIds(f.nestedFields);
        }
      }
    };
    collectIds(oldFields);

    const findNew = (fields: readonly SchemaField[]): string | null => {
      for (const f of fields) {
        if (!oldIds.has(f.id)) return f.id;
        if ((f.type === 'object' || f.type === 'array') && f.nestedFields) {
          const found = findNew(f.nestedFields);
          if (found) return found;
        }
      }
      return null;
    };
    return findNew(newFields);
  }

  /** Remembers the schema for undo before it is replaced as a whole, leaving the examples alone. */
  private _snapshotSchema(): void {
    this._commandHistory.snapshotForImport(this._visualSchema);
    this._schemaDocuments.push(this._schemaDocument());
    this._exampleEffects.push(null);
  }

  private _schemaDocument(): SchemaDocument {
    const state = this.contractState!;
    return {
      schema: state.schemaToSave,
      mode: state.schemaEditMode,
      compatibilityIssues: this._compatibilityIssues,
      normalizationChanges: this._normalizationChanges,
      normalizationSource: this._normalizationSource,
    };
  }

  private _restoreSchemaDocument(document: SchemaDocument | null): void {
    if (!document) return;
    const state = this.contractState!;
    if (document.mode === 'json-only') {
      state.setRawJsonSchema(document.schema, 'json-only');
    } else {
      state.setRawJsonSchema(null, 'visual');
      state.setDraftSchema(document.schema);
    }
    this._compatibilityIssues = document.compatibilityIssues;
    this._normalizationChanges = document.normalizationChanges;
    this._normalizationSource = document.normalizationSource;
  }

  private _undo(): void {
    const current = this._visualSchema;
    const prev = this._commandHistory.undo(current);
    if (prev) {
      const effect = this._exampleEffects.undo();
      if (effect) this._revertExampleEffect(effect);
      this._restoreSchemaDocument(this._schemaDocuments.undo(this._schemaDocument()));
      this._visualSchema = prev;
      this._selectedFieldId = reconcileFieldSelection(
        current.fields,
        prev.fields,
        this._selectedFieldId,
      );
      this._clearSaveStatus();
      this._revalidate();
      this._updateBreakingChanges();
    }
  }

  private _redo(): void {
    const current = this._visualSchema;
    const next = this._commandHistory.redo(current);
    if (next) {
      const effect = this._exampleEffects.redo();
      if (effect?.type === 'remove') effect.before = this._currentExampleData();
      if (effect) this._applyExampleEffect(effect);
      this._restoreSchemaDocument(this._schemaDocuments.redo(this._schemaDocument()));
      this._visualSchema = next;
      this._selectedFieldId = reconcileFieldSelection(
        current.fields,
        next.fields,
        this._selectedFieldId,
      );
      this._clearSaveStatus();
      this._revalidate();
      this._updateBreakingChanges();
    }
  }

  /**
   * Sync the current VisualSchema to SchemaEditorState for dirty tracking and persistence.
   * Skipped when in json-only mode (raw schema is managed separately).
   */
  private _syncVisualSchemaToState(): void {
    const state = this.contractState!;
    if (state.schemaEditMode === 'json-only') return;

    state.setDraftSchema(
      saysNothing(this._visualSchema)
        ? null
        : inWrittenDialect(visualSchemaToJsonSchema(this._visualSchema), this._dataType),
    );
  }

  private _toggleFieldExpand(fieldId: string): void {
    const newSet = new Set(this._expandedFields);
    if (newSet.has(fieldId)) {
      newSet.delete(fieldId);
    } else {
      newSet.add(fieldId);
    }
    this._expandedFields = newSet;
  }

  private _queueFieldNameFocus(fieldId: string, selectAll: boolean): void {
    this._pendingFieldNameFocus = { fieldId, selectAll };
    this.requestUpdate();
  }

  private _applyPendingFieldNameFocus(): void {
    const pending = this._pendingFieldNameFocus;
    if (!pending) return;
    this._pendingFieldNameFocus = null;

    const input = this.querySelector<HTMLInputElement>(`#dc-schema-field-name-${pending.fieldId}`);
    if (!input) return;

    input.focus();
    if (pending.selectAll) {
      input.select();
    } else {
      const end = input.value.length;
      input.setSelectionRange(end, end);
    }
  }

  private async _saveAll(): Promise<void> {
    const state = this.contractState!;
    if (this._saving) return;
    if (!this._hasRequiredExample) return;
    if (this._hasSchemaFieldErrors) return;
    if (this._hasExampleErrors) return;

    // Confirm breaking changes before saving, asking afresh for the schema as it is saved.
    if (state.isSchemaDirty && !this._breakingChangesAcknowledged) {
      this._saving = true;
      let changes: BreakingChange[];
      try {
        changes = await this._checkBreakingChanges();
      } finally {
        this._saving = false;
      }
      // Only what this save adds asks to confirm: a break saved before was confirmed then.
      if (changes.some((change) => !change.alreadySaved)) {
        this._showBreakingChangesDialog = true;
        return;
      }
    }

    // Check for pending migrations before saving
    if (state.isSchemaDirty) {
      const schemaForMigration =
        state.schemaEditMode === 'json-only'
          ? (state.rawJsonSchema as unknown as JsonSchema | null)
          : state.examplesSchema;
      // As in _revalidate: a required field with a default needs no migration when omitted, and a
      // value taken from a data type's example is the data it stands for.
      const examples = schemaForMigration
        ? state.dataExamples.map((example) => ({
            ...example,
            data: applySchemaDefaults(
              schemaForMigration,
              state.dataTypes.resolveData(example.data),
            ),
          }))
        : state.dataExamples;
      const detected = detectMigrations(schemaForMigration, examples);
      // A fix inside a taken value would replace the reference: that value is detached to change it.
      const stored = new Map(state.dataExamples.map((example) => [example.id, example.data]));
      const migrations = {
        ...detected,
        migrations: detected.migrations.map((m) =>
          insideTakenValue(stored.get(m.exampleId), m.path) ? { ...m, autoMigratable: false } : m,
        ),
      };
      if (!migrations.compatible) {
        this._pendingMigrations = migrations.migrations;
        this._selectedMigrations = new Set(
          migrations.migrations.filter((m) => m.autoMigratable).map((m) => migrationKey(m)),
        );
        this._showMigrationDialog = true;
        return;
      }
    }

    await this._executeSave(false);
  }

  private async _forceSave(): Promise<void> {
    this._closeMigrationDialog();
    await this._executeSave(true);
  }

  private async _executeForceSave(): Promise<void> {
    this._canForceSave = false;
    await this._executeSave(true);
  }

  private async _executeSave(forceUpdate: boolean): Promise<void> {
    const state = this.contractState!;
    if (!this._hasRequiredExample) return;
    if (this._hasSchemaFieldErrors) return;
    this._saving = true;
    this._saveSuccess = false;
    this._saveError = null;
    this._saveValidationErrors = [];
    this._canForceSave = false;

    try {
      const schemaDirty = state.isSchemaDirty;
      const examplesDirty = state.isExamplesDirty;

      // Save schema (include examples in the same request when both are dirty,
      // so the backend validates the updated examples against the new schema)
      if (schemaDirty) {
        const schemaResult = await state.saveSchema(forceUpdate, examplesDirty);
        if (!schemaResult.success) {
          this._saveError = schemaResult.error ?? 'Failed to save schema';
          if (schemaResult.warnings) {
            this._schemaWarnings = Object.values(schemaResult.warnings).flat();
            // Offer force save when backend rejects with warnings
            this._canForceSave = true;
          }
          if (schemaResult.errors) {
            this._saveValidationErrors = Object.values(schemaResult.errors).flat();
            this._mergeBackendExampleErrors(schemaResult.errors);
          }
          return;
        }
        // A change made while the save was under way is still unsaved, and can still be undone.
        if (!state.isSchemaDirty) {
          this._commandHistory.clear();
          this._exampleEffects.clear();
          this._schemaDocuments.clear();
        }
        // What the saved schema breaks of the baseline stays, now marked as saved: ask again.
        if (schemaDirty && state.canCheckCompatibility) void this._checkBreakingChanges();
        this._revalidate();
        if (schemaResult.warnings) {
          this._schemaWarnings = Object.values(schemaResult.warnings).flat();
        } else {
          this._schemaWarnings = [];
        }
      }

      // Save examples separately only if schema wasn't dirty (otherwise already saved above)
      if (!schemaDirty && examplesDirty) {
        const examplesResult = await state.saveExamples();
        if (!examplesResult.success) {
          this._saveError = examplesResult.error ?? 'Failed to save examples';
          if (examplesResult.errors) {
            this._saveValidationErrors = Object.values(examplesResult.errors).flat();
            this._mergeBackendExampleErrors(examplesResult.errors);
          }
          return;
        }
      }

      if (examplesDirty) this._followSavedExamples();

      this._saveSuccess = !state.isDirty;
      this._scheduleSuccessClear(() => {
        this._saveSuccess = false;
      });
    } catch (err) {
      this._saveError = err instanceof Error ? err.message : 'Failed to save';
    } finally {
      this._saving = false;
      this.requestUpdate();
    }
  }

  /**
   * After the examples were saved: their undo history goes, unless one was changed while the save
   * was under way. The server addresses examples by key, so what the editor holds by an example's
   * id follows its new one.
   */
  private _followSavedExamples(): void {
    const state = this.contractState!;
    const ids = state.storedIds;
    if (this._editingExampleId) {
      this._editingExampleId = ids.get(this._editingExampleId) ?? this._editingExampleId;
    }
    this._exampleEffects.renameExamples(ids);
    this._exampleHistories = state.isExamplesDirty
      ? new Map([...this._exampleHistories].map(([id, history]) => [ids.get(id) ?? id, history]))
      : new Map();
    this._revalidate();
    this._syncExampleUndoRedoState();
  }

  /**
   * Merge a backend validation-errors map (keyed by example *name*, per the
   * backend contract) into `_exampleValidationErrors` (keyed by example id)
   * so a save-rejection also highlights the offending example inline, not
   * just in the external banner.
   */
  private _mergeBackendExampleErrors(errors: Record<string, ValidationError[]>): void {
    const state = this.contractState!;
    const idByName = new Map(state.dataExamples.map((ex) => [ex.name, ex.id]));
    const newErrors = new Map(this._exampleValidationErrors);
    for (const [exampleName, exampleErrors] of Object.entries(errors)) {
      const exampleId = idByName.get(exampleName);
      if (!exampleId) continue;
      newErrors.set(exampleId, [...(newErrors.get(exampleId) ?? []), ...exampleErrors]);
    }
    this._exampleValidationErrors = newErrors;
  }

  private _clearSaveStatus(): void {
    this._saveSuccess = false;
    this._saveError = null;
    this._canForceSave = false;
    // Backend warnings/errors are only meaningful until the next edit — otherwise
    // the top banner keeps showing a stale rejection after the author has already
    // started fixing it.
    this._schemaWarnings = [];
    this._saveValidationErrors = [];
  }

  // ---------------------------------------------------------------------------
  // Migration dialog operations
  // ---------------------------------------------------------------------------

  private _toggleMigration(migration: MigrationSuggestion): void {
    const key = migrationKey(migration);
    const newSet = new Set(this._selectedMigrations);
    if (newSet.has(key)) {
      newSet.delete(key);
    } else {
      newSet.add(key);
    }
    this._selectedMigrations = newSet;
  }

  private _selectAllMigrations(): void {
    this._selectedMigrations = new Set(
      this._pendingMigrations.filter((m) => m.autoMigratable).map((m) => migrationKey(m)),
    );
  }

  private _selectNoneMigrations(): void {
    this._selectedMigrations = new Set();
  }

  private async _applyMigrations(selected: MigrationSuggestion[]): Promise<void> {
    const state = this.contractState!;

    // Group migrations by example
    const byExample = new Map<string, MigrationSuggestion[]>();
    for (const m of selected) {
      const existing = byExample.get(m.exampleId) ?? [];
      existing.push(m);
      byExample.set(m.exampleId, existing);
    }

    // Apply migrations to each example
    for (const [exampleId, migrations] of byExample) {
      const example = state.dataExamples.find((e) => e.id === exampleId);
      if (example) {
        const updatedData = applyAllMigrations(example.data, migrations);
        this._replaceExampleData(example, updatedData);
      }
    }

    this._closeMigrationDialog();

    // Now save schema + examples (migrations have been applied to examples)
    await this._executeSave(false);
  }

  private _closeMigrationDialog(): void {
    this._showMigrationDialog = false;
    this._pendingMigrations = [];
    this._selectedMigrations = new Set();
  }

  // ---------------------------------------------------------------------------
  // Example operations
  // ---------------------------------------------------------------------------

  // ---------------------------------------------------------------------------
  // Breaking changes dialog
  // ---------------------------------------------------------------------------

  private async _confirmBreakingChanges(): Promise<void> {
    this._showBreakingChangesDialog = false;
    this._breakingChangesAcknowledged = true;
    await this._saveAll();
    this._breakingChangesAcknowledged = false;
  }

  private _dismissBreakingChanges(): void {
    this._showBreakingChangesDialog = false;
  }

  // ---------------------------------------------------------------------------
  // Example operations
  // ---------------------------------------------------------------------------

  private _selectExample(id: string): void {
    this._editingExampleId = id;
    this._clearSaveStatus();
    this._clearExampleHistory();
    this._syncExampleUndoRedoState();
  }

  private _addExample(): void {
    const state = this.contractState!;
    const newExample: DataExample = {
      id: nanoid(),
      name: `Example ${state.dataExamples.length + 1}`,
      data: state.examplesSchema ? applySchemaDefaults(state.examplesSchema, {}) : {},
    };
    state.addDraftExample(newExample);
    this._editingExampleId = newExample.id;
    this._clearSaveStatus();
    this._clearExampleHistory();
    this._revalidate();
    this._syncExampleUndoRedoState();
  }

  private async _deleteExample(id: string): Promise<void> {
    const state = this.contractState!;
    if (!state.canDeleteExample(id)) return;

    const result = await state.deleteSingleExample(id);
    if (result.success) {
      // Clean up history for deleted example
      this._exampleHistories.delete(id);

      if (this._editingExampleId === id) {
        const remaining = state.dataExamples;
        this._editingExampleId = remaining.length > 0 ? remaining[0].id : null;
        this._clearExampleHistory();
      }

      this._revalidate();
    }
    this._clearSaveStatus();
    this._syncExampleUndoRedoState();
  }

  private _updateExampleName(id: string, name: string): void {
    const state = this.contractState!;
    state.updateDraftExample(id, { name });
    this._clearSaveStatus();
  }

  private _updateExampleData(id: string, path: string, value: JsonValue | undefined): void {
    const state = this.contractState!;
    const example = state.dataExamples.find((e) => e.id === id);
    if (!example) return;

    // Push current data to undo history before mutation
    this._getExampleHistory(id).push(example.data);

    // The empty path is the whole example: one taken from a data type's example, or detached.
    const updatedData =
      path === ''
        ? value !== null && typeof value === 'object' && !Array.isArray(value)
          ? value
          : example.data
        : setNestedValue(example.data, path, value);
    this._replaceExampleData(example, updatedData);
    this._clearSaveStatus();
    this._revalidate();
    this._syncExampleUndoRedoState();
  }

  private async _generateExampleData(id: string): Promise<void> {
    const state = this.contractState!;
    if (
      this._generatingExampleIds.has(id) ||
      !state.examplesSchema ||
      !state.dataExamples.some((candidate) => candidate.id === id)
    ) {
      return;
    }

    this._generatingExampleIds.add(id);
    try {
      const { createSemanticExampleValues } = await import('./examples/semantic-example-values.js');
      if (this.contractState !== state) return;

      const example = state.dataExamples.find((candidate) => candidate.id === id);
      const schema = state.examplesSchema;
      if (!example || !schema) return;

      // A value taken from a data type's example stays as it is: it stands for all of its data.
      const completedData = keepExampleReferences(
        example.data,
        completeExampleFromSchema(schema, example.data, createSemanticExampleValues(id)),
      ) as JsonObject;
      if (JSON.stringify(completedData) === JSON.stringify(example.data)) return;

      this._getExampleHistory(id).push(example.data);
      this._replaceExampleData(example, completedData);
      this._clearSaveStatus();
      this._revalidate();
      this._syncExampleUndoRedoState();
    } finally {
      this._generatingExampleIds.delete(id);
    }
  }

  private _undoExampleData(): void {
    if (!this._editingExampleId) return;
    const state = this.contractState!;
    const example = state.dataExamples.find((e) => e.id === this._editingExampleId);
    if (!example) return;

    const history = this._getExampleHistory(this._editingExampleId);
    const prev = history.undo(example.data);
    if (prev) {
      state.updateDraftExample(this._editingExampleId, { data: prev });
      this._revalidate();
      this._syncExampleUndoRedoState();
    }
  }

  private _redoExampleData(): void {
    if (!this._editingExampleId) return;
    const state = this.contractState!;
    const example = state.dataExamples.find((e) => e.id === this._editingExampleId);
    if (!example) return;

    const history = this._getExampleHistory(this._editingExampleId);
    const next = history.redo(example.data);
    if (next) {
      state.updateDraftExample(this._editingExampleId, { data: next });
      this._revalidate();
      this._syncExampleUndoRedoState();
    }
  }

  // ---------------------------------------------------------------------------
  // Example undo/redo helpers
  // ---------------------------------------------------------------------------

  private _getExampleHistory(exampleId: string): SnapshotHistory<JsonObject> {
    let history = this._exampleHistories.get(exampleId);
    if (!history) {
      history = new SnapshotHistory<JsonObject>((data, copy) =>
        this._exampleEffects.follow(data, copy),
      );
      this._exampleHistories.set(exampleId, history);
    }
    return history;
  }

  private _clearExampleHistory(): void {
    if (this._editingExampleId) {
      this._getExampleHistory(this._editingExampleId).clear();
    }
  }

  private _syncExampleUndoRedoState(): void {
    if (this._editingExampleId) {
      const history = this._getExampleHistory(this._editingExampleId);
      this._exampleCanUndo = history.canUndo;
      this._exampleCanRedo = history.canRedo;
    } else {
      this._exampleCanUndo = false;
      this._exampleCanRedo = false;
    }
  }

  // ---------------------------------------------------------------------------
  // Validation (examples + schema fields)
  // ---------------------------------------------------------------------------

  private _revalidate(): void {
    const state = this.contractState!;
    const newErrors = new Map<string, ValidationError[]>();

    const schema = state.examplesSchema;
    if (schema) {
      for (const example of state.dataExamples) {
        // Required defaults stand in for omitted fields, as they do in generation and
        // preview. A missing optional field is never an error, so filling those is moot.
        // A value taken from a data type's example is checked as the data it stands for.
        const data = applySchemaDefaults(schema, state.dataTypes.resolveData(example.data));
        const result = validateDataAgainstSchema(data, schema, {
          checkFormats: state.checkFormats,
        });
        newErrors.set(example.id, result.errors);
      }
    }

    this._exampleValidationErrors = newErrors;
    // A schema shown read-only has no fields to mark: what they would mean is not what it says.
    this._schemaFieldErrors =
      state.schemaEditMode === 'json-only'
        ? []
        : validateSchemaFields(this._visualSchema.fields, { checkFormats: state.checkFormats });
  }

  // ---------------------------------------------------------------------------
  // Event handlers
  // ---------------------------------------------------------------------------

  private _handleBeforeUnload(e: BeforeUnloadEvent): void {
    if (this.contractState?.isDirty) {
      e.preventDefault();
    }
  }

  private _handleKeyDown(e: KeyboardEvent): void {
    if (this._readOnly) return;
    const isMod = e.metaKey || e.ctrlKey;
    if (!isMod) return;

    // Ctrl+S: save
    if (e.key === 's') {
      e.preventDefault();
      if (
        !this._saving &&
        this.contractState?.isDirty &&
        this._hasRequiredExample &&
        !this._hasSchemaFieldErrors &&
        !this._hasExampleErrors
      ) {
        this._saveAll();
      }
      return;
    }

    // The import dialog changes nothing until it imports: undo there is its text's own.
    if ((e.target as Element)?.closest?.('.dc-import-dialog')) return;

    // Undo/redo: dispatch based on focus context
    const isInExamples = !!(e.target as Element)?.closest?.('.dc-examples-section');

    if (isInExamples) {
      if (e.key === 'z' && !e.shiftKey) {
        e.preventDefault();
        this._undoExampleData();
      } else if ((e.key === 'z' && e.shiftKey) || e.key === 'y') {
        e.preventDefault();
        this._redoExampleData();
      }
    } else {
      if (e.key === 'z' && !e.shiftKey) {
        e.preventDefault();
        this._undo();
      } else if ((e.key === 'z' && e.shiftKey) || e.key === 'y') {
        e.preventDefault();
        this._redo();
      }
    }
  }

  // ---------------------------------------------------------------------------
  // Import schema operations
  // ---------------------------------------------------------------------------

  private _openImportDialog(): void {
    this._showImportDialog = true;
    this._importParseError = null;
  }

  private _closeImportDialog(): void {
    this._showImportDialog = false;
    this._importParseError = null;
  }

  private _handleImportFromText(jsonText: string): void {
    let parsed: unknown;
    try {
      parsed = JSON.parse(jsonText);
    } catch {
      this._importParseError = 'Invalid JSON syntax';
      return;
    }

    if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
      this._importParseError = 'JSON Schema must be a JSON object';
      return;
    }

    this._importSchema(parsed as Record<string, unknown>);
  }

  private async _handleImportFromFile(file: File): Promise<void> {
    try {
      const text = await file.text();
      this._handleImportFromText(text);
    } catch {
      this._importParseError = 'Failed to read file';
    }
  }

  private _importSchema(imported: Record<string, unknown>): void {
    const state = this.contractState!;
    // A root other than an object, where the rules allow one, is imported as the field holding it.
    const valueRoot =
      allowsValueRoot(state.rootTypes) &&
      this._holdsValue(imported as JsonObject, state.dataTypes) &&
      normalizeSchemaForVisualEditor(wrapSchema(imported as JsonObject)).schema !== null;
    const schema = valueRoot
      ? (wrapSchema(imported as JsonObject) as unknown as Record<string, unknown>)
      : imported;
    const validation = validateDataContractSchema(schema);
    if (!validation.valid) {
      this._importParseError = validation.error ?? 'Invalid data contract JSON Schema';
      return;
    }

    // Snapshot current state for undo before applying import
    this._snapshotSchema();

    const normalization = normalizeSchemaForVisualEditor(schema);
    this._compatibilityIssues = normalization.issues;
    this._normalizationChanges = normalization.schema ? normalization.changes : [];
    this._normalizationSource = 'import';

    if (normalization.schema) {
      // Convert the normalized schema to the canonical visual representation.
      const visualSchema = jsonSchemaToVisualSchema(normalization.schema);
      if (valueRoot) visualSchema.valueRoot = true;
      this._visualSchema = visualSchema;
      state.setRawJsonSchema(null, 'visual');
      this._syncVisualSchemaToState();
      this._selectedFieldId = visualSchema.fields.length > 0 ? visualSchema.fields[0].id : null;
    } else {
      // Preserve advanced schemas that cannot be normalized without changing
      // their semantics. Their examples remain editable in JSON-only mode. Whatever root the
      // editor held before is gone, so a value root no longer unwraps what is saved.
      this._visualSchema = { fields: [] };
      state.setRawJsonSchema(imported, 'json-only');
    }

    this._closeImportDialog();
    this._clearSaveStatus();
    this._revalidate();
    this._updateBreakingChanges();
  }

  // ---------------------------------------------------------------------------
  // Copy to clipboard
  // ---------------------------------------------------------------------------

  private async _copyJsonSchemaToClipboard(): Promise<void> {
    const state = this.contractState!;
    // Copy what the panel shows: the schema a save stores.
    const schema =
      state.schemaEditMode === 'json-only' ? state.rawJsonSchema : this._storedForm(state.schema);

    if (schema) {
      await navigator.clipboard.writeText(JSON.stringify(schema, null, 2));
      this._copySuccess = true;
      this._scheduleSuccessClear(() => {
        this._copySuccess = false;
      });
    }
  }

  // ---------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------

  private _scheduleSuccessClear(fn: () => void): void {
    if (this._successTimer) clearTimeout(this._successTimer);
    this._successTimer = setTimeout(() => {
      fn();
      this.requestUpdate();
    }, 3000);
  }
}

declare global {
  interface HTMLElementTagNameMap {
    'epistola-schema-editor': EpistolaSchemaEditor;
  }
}

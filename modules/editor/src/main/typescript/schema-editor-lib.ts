// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * @module @epistola/editor/schema-editor
 *
 * Epistola Data Contract Editor — Lit-based schema and example editor.
 *
 * Public API:
 *   mountSchemaEditor(options)  → SchemaEditorInstance
 */

import './schema-editor/schema-editor.css';
import './schema-editor/EpistolaSchemaEditor.js';
import type { DataExample, JsonSchema, SaveCallbacks } from './schema-editor/types.js';

export type { DataExample, JsonSchema, SaveCallbacks } from './schema-editor/types.js';
import type { SchemaRules } from './schema-editor/SchemaEditorState.js';
import type { ReachableDataTypes } from './schema-editor/data-types.js';
export type { ReachableDataTypes } from './schema-editor/data-types.js';
export type { SchemaRules } from './schema-editor/SchemaEditorState.js';
export type { RootTypes } from './schema-editor/schema/value-root.js';
export { ANY_ROOT } from './schema-editor/schema/value-root.js';

// ---------------------------------------------------------------------------
// Public mount API
// ---------------------------------------------------------------------------

export interface SchemaEditorOptions {
  /** DOM element to mount the editor into */
  container: HTMLElement;
  /** Template ID (for context); absent when the schema is not a template's, such as a data type's */
  templateId?: string;
  /** Initial JSON Schema from the backend (null if none defined) */
  initialSchema: JsonSchema | null;
  /** Initial data examples from the backend */
  initialExamples: DataExample[];
  /** Callbacks for saving schema, examples, etc. */
  callbacks: SaveCallbacks;
  /** When true, all editing controls are disabled */
  readonly?: boolean;
  /** Host element for contract-wide save controls, or null in read-only mode */
  saveControlsContainer: HTMLElement | null;
  /** Host element for the save-validation-errors alert, rendered above the save controls */
  validationAlertContainer: HTMLElement | null;
  /** The rules the schema follows; by default a template data contract's */
  rules?: SchemaRules;
  /** How the editor's text names what holds the schema; "data contract" by default. */
  subject?: string;
  /** The data types the page's catalog version reaches (ADR 0061 section 5). */
  dataTypes?: ReachableDataTypes | null;
  /** The key of the data type being edited, when it is one. */
  dataTypeKey?: string | null;
}

export interface SchemaEditorInstance {
  /** Tear down the editor and clean up */
  unmount(): void;
}

/**
 * Mount the schema editor into a DOM element.
 */
export function mountSchemaEditor(options: SchemaEditorOptions): SchemaEditorInstance {
  const {
    container,
    initialSchema,
    initialExamples,
    callbacks,
    readonly = false,
    saveControlsContainer,
    validationAlertContainer,
    rules,
    subject,
    dataTypes,
    dataTypeKey,
  } = options;

  const editorEl = document.createElement('epistola-schema-editor');
  editorEl.style.display = 'block';

  editorEl.init(initialSchema, initialExamples, callbacks, readonly, rules, subject, {
    dataTypes,
    self: dataTypeKey,
  });
  editorEl.setSaveControlsContainer(saveControlsContainer);
  editorEl.setValidationAlertContainer(validationAlertContainer);

  container.innerHTML = '';
  container.appendChild(editorEl);

  return {
    unmount() {
      editorEl.setSaveControlsContainer(null);
      editorEl.setValidationAlertContainer(null);
      editorEl.remove();
    },
  };
}

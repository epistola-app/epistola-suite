// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Callback types for stencil operations.
 *
 * The editor never calls endpoints directly — the hosting app provides
 * implementations via EditorOptions.stencilOptions, following the same
 * delegation pattern used for SaveFn, FetchPreviewFn, and AssetPickerCallbacks.
 *
 * A stencil has one working copy and no versions (contract ADRs 0002 and
 * 0006): a template uses it by reference, the editor shows the working copy
 * inlined, and editing a stencil saves its working copy, which every template
 * using it then shows. Marking it ready lets the next catalog release capture it.
 */

import type { TemplateDocument } from '../../types/index.js';
import type { JsonSchema } from '../../schema-editor/types.js';
import type { ReachableDataTypes } from '../../schema-editor/data-types.js';

/** Names a stencil within a tenant. */
export interface StencilRef {
  stencilKey: string;
  catalogKey: string;
}

/** Summary of a stencil for browse/search results. */
export interface StencilSummary {
  stencilKey: string;
  catalogKey: string;
  name: string;
  description?: string;
  tags: string[];
  /** The address of its catalog (`acme/shared`), which declaring it names. */
  catalog?: string;
  /**
   * False for a stencil of a catalog the document's catalog does not declare: offered apart, and
   * inserting it declares that catalog first (`declareCatalog`). Absent means declared.
   */
  declared?: boolean;
}

/** A stencil's working copy, as an instance inlines it. */
export interface StencilWorkingCopy {
  ref: StencilRef;
  name: string;
  /** False for a stencil of a catalog that cannot be changed here. */
  editable: boolean;
  /**
   * The stencil's content in stored form: instances of other stencils in it
   * name their stencil and carry their fills; the editor expands them.
   */
  content: TemplateDocument;
  /**
   * The parameter schema as stored, which Define parameters edits and saving writes; it may name
   * data types (ADR 0062). Absent when the stencil takes no parameters.
   */
  parameterSchema?: JsonSchema;
  /** The parameters an instance binds: [parameterSchema] with its data types resolved. Absent: [parameterSchema] itself. */
  parameters?: JsonSchema;
  /** The data types the stencil's own catalog version reaches, to resolve its schema while it is edited. */
  dataTypes?: ReachableDataTypes | null;
  /** The stencil's content also sees the using template's data (ADR 0006 part 5). */
  readsTemplateData: boolean;
  /** The revision this copy was read at, which a save of a change to it names (`expectedRevision`). */
  revision?: number;
}

/** What saving a stencil's working copy writes. */
export interface StencilContentUpdate {
  /** The stencil's content in stored form (nested instances by reference). */
  content: TemplateDocument;
  /** The stencil's parameters; null when it takes none (clears a stored schema). */
  parameterSchema: JsonSchema | null;
  /**
   * The revision the change was made to: the one editing started from, or the last one saved here.
   * Absent when the editor does not know it (a stencil just created in place).
   */
  expectedRevision?: number;
}

/** Search/browse available stencils. */
export type SearchStencilsFn = (query: string) => Promise<StencilSummary[]>;

/** Read a stencil's working copy; null when there is no such stencil. */
export type GetStencilFn = (ref: StencilRef) => Promise<StencilWorkingCopy | null>;

/** A stencil made here, and the [revision] of its empty working copy when the host knows it. */
export type CreatedStencil = StencilRef & { revision?: number };

/** Create a new stencil with an empty working copy, in the document's catalog. */
export type CreateStencilFn = (stencilKey: string, name: string) => Promise<CreatedStencil>;

/** Save a stencil's working copy; resolves with its new revision when the host knows it. */
export type SaveStencilFn = (
  ref: StencilRef,
  update: StencilContentUpdate,
) => Promise<number | void>;

/**
 * Mark a stencil's working copy ready, so the next catalog release captures
 * it. Rejects with an Error whose message says why when the stencil cannot be
 * marked ready.
 */
export type MarkStencilReadyFn = (ref: StencilRef) => Promise<void>;

/** All stencil-related callbacks provided by the hosting app. */
export interface StencilCallbacks {
  /**
   * The catalog of the document being edited: what an instance without a
   * `catalogKey` refers to, and where a new stencil is created.
   */
  catalogKey: string;
  searchStencils: SearchStencilsFn;
  getStencil: GetStencilFn;
  createStencil?: CreateStencilFn;
  saveStencil?: SaveStencilFn;
  markStencilReady?: MarkStencilReadyFn;
  /**
   * Makes the document's catalog depend on [catalog] (an address) once the author confirms:
   * resolves true when it was declared, false when the author declined or it was refused. Absent:
   * stencils of catalogs that are not declared are not offered.
   */
  declareCatalog?: DeclareCatalogFn;
}

/** Declares a catalog in the document's catalog once the author confirms; true when declared. */
export type DeclareCatalogFn = (catalog: string, catalogKey: string) => Promise<boolean>;

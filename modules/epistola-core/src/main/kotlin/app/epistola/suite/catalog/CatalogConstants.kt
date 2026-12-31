// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog

import app.epistola.catalog.migration.CatalogWireSchema

/*
 * The catalog exchange wire format carries a single, **catalog-wide** schema
 * version. It is stamped on the manifest (`catalog.json`) and — so each file is
 * self-describing — on every resource detail, but there is **one** version for
 * the whole bundle: resources are not versioned independently. The manifest's
 * `schemaVersion` is authoritative for the catalog.
 *
 * A migration upgrades a whole catalog from an older version to
 * [CATALOG_SCHEMA_VERSION] (manifest + every resource detail move together). See
 * `docs/adr/0007-catalog-wire-format-migrations.md` and `docs/exchange/`.
 *
 * Version 4 is retained as the explicit migration baseline.
 */

/** The wire schema version this instance emits, and upgrades older imports to. */
const val CATALOG_SCHEMA_VERSION: Int = CatalogWireSchema.CURRENT_VERSION

/** The oldest wire schema version this instance can still upgrade to current. */
const val CATALOG_BASELINE_SCHEMA_VERSION: Int = CatalogWireSchema.BASELINE_VERSION

/**
 * Installation order for catalog resources — dependencies must be installed
 * before dependents. `codeList` precedes `attribute` because an attribute can
 * bind to a code list (`AttributeResource.codeListBinding`), and the bound
 * list's row must exist when the FK is enforced by `attr_code_list_fk`.
 * `font` follows `image` only by habit: a font's faces are binaries of the font itself (ADR 0033),
 * not images, so nothing a font holds needs an image installed first.
 * `dataType` comes first: a stencil's parameter schema and a template's data contract include data
 * types, and a data type includes nothing but other data types (contract ADR 0009).
 * `text` precedes `template`: a template's data contract offers texts of its own catalog.
 */
val RESOURCE_INSTALL_ORDER: Map<String, Int> = mapOf(
    "dataType" to 0,
    "image" to 1,
    "codeList" to 2,
    "font" to 3,
    "attribute" to 4,
    "theme" to 5,
    "stencil" to 6,
    "text" to 7,
    "template" to 8,
)

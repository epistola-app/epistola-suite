// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.types

import app.epistola.suite.catalog.releases.ContentVersion

/**
 * What a change is judged in (ADR 0061 section 7): how the content [before] and [after] the change
 * read a schema that includes data types. Each gives a schema's fields, references followed, so a
 * template's contract and a stencil's parameters are judged as they resolve, and a data type's change
 * reaches them (contract ADR 0009 part 6).
 */
class ChangeContext(
    val before: (Map<String, Any?>) -> Map<String, Any?>,
    val after: (Map<String, Any?>) -> Map<String, Any?>,
) {
    companion object {
        /** Schemas read as stored: for content whose versions are not at hand. */
        val AS_STORED = ChangeContext({ it }, { it })
    }
}

/**
 * Reads a schema's fields as a version resolves its data type references. The catalog owns the
 * interface and the data types domain implements it, so the catalog depends on no domain (ADR 0039).
 */
interface SchemaResolution {
    /** A schema in version [at] as a change to it is judged, its fields and what else it includes: itself when it includes no data type. */
    fun fieldsIn(at: ContentVersion): (Map<String, Any?>) -> Map<String, Any?>
}

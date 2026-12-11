// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.validation

import app.epistola.catalog.protocol.TextFields

/**
 * The part of checking data against a data contract that JSON Schema cannot say (ADR 0059, "What is
 * checked"): each placeholder in supplied rich text (`richtext-block-v2`) names, by its path, a simple
 * field of the contract that its rich-text field can reach: one outside any list, or one in the list
 * item the field is in. Another would print nothing, so the data is refused, naming the place and the
 * path. A blank names no path; a document refuses one left when it renders.
 */
internal object RichTextPlaceholders {
    /** A keyword for a violation of this check, in the place of a JSON Schema keyword. */
    const val KEYWORD = "placeholder"

    /** One placeholder naming [path] that its field at [dataPath] (`decisions[1].note`) cannot use. */
    data class Unknown(val dataPath: String, val path: String) {
        val message: String get() = "'$path' is not a field of this data contract that this rich text can use"

        /** Where it is, as JSON Schema validation reports a place (`$.decisions[1].note`). */
        val location: String get() = "$.$dataPath"

        /** Where it is, as a JSON Pointer (`/decisions/1/note`). */
        val pointer: String get() = "/" + dataPath.replace("[", ".").replace("]", "").split('.').joinToString("/") { it.replace("~", "~0").replace("/", "~1") }
    }

    /** Every placeholder in [data] whose path [fieldView], a data contract's field view, does not let it use. */
    fun unknown(fieldView: Map<String, Any?>, data: Map<String, Any?>): List<Unknown> {
        val fields = TextFields.inSchema(fieldView).filter { it.isRichTextWithFields }
        if (fields.isEmpty()) return emptyList()
        val simple = TextFields.simpleFields(fieldView).map { it.path }.toSet()
        return fields.flatMap { field ->
            TextFields.valuesAt(data, field.dataPath).flatMap { (at, value) ->
                TextFields.pathsIn(value)
                    .filterNot { it in simple && TextFields.reaches(field.dataPath, it) }
                    .map { Unknown(at, it) }
            }
        }
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.catalog.schema.DataContracts
import app.epistola.suite.validation.SchemaKeywords

/**
 * Whether a template's contract checks its formats differently after a change (contract ADR 0009
 * part 2): checked now that were not is breaking, since values that do not match are refused; no
 * longer checked accepts more. Only where the contract has a `format` to check, and judged on the
 * contract as checked, so that setting `checkFormats` on a draft 7 contract, which checked them
 * already, changes nothing. What a release counts and what the contract editor warns about.
 */
enum class FormatCheckChange(val description: String) {
    TURNED_ON("its data contract's formats are checked now, which rejects values that do not match them"),
    TURNED_OFF("its data contract's formats are no longer checked, so values need not match them"),
    ;

    /**
     * A contract as [stored], which with [checkFormats] decides whether its formats are checked (they
     * are where it includes a data type), and its [fields] as it resolves, where its formats are: one
     * may be in a data type it includes.
     */
    data class Contract(val stored: Map<String, Any?>, val fields: Map<String, Any?>, val checkFormats: Boolean?) {
        internal val checked get() = DataContracts.checksFormats(checkFormats, stored)
    }

    companion object {
        /** How checking formats changes from [old] to [new]; null when it does not. */
        fun of(old: Contract?, new: Contract?): FormatCheckChange? {
            if (old == null || new == null) return null
            return when {
                // A format on a field that had none is the field's own change, which the schemas' comparison judges.
                !old.checked && new.checked && hasFormat(old.fields) && hasFormat(new.fields) -> TURNED_ON

                old.checked && !new.checked && hasFormat(old.fields) -> TURNED_OFF

                else -> null
            }
        }

        /** The one format always checked, whatever a contract's formats are ([app.epistola.suite.templates.validation.JsonSchemaValidator]). */
        private const val ALWAYS_CHECKED = "date-time"

        /** Whether [node], a schema, has a `format` anywhere that is checked only when its formats are. */
        private fun hasFormat(node: Any?): Boolean = when (node) {
            is Map<*, *> -> node.entries.any { (key, value) ->
                when (key) {
                    "format" -> value is String && value != ALWAYS_CHECKED
                    in SchemaKeywords.DATA -> false
                    in SchemaKeywords.NAMED_SCHEMAS -> (value as? Map<*, *>)?.values?.any(::hasFormat) ?: false
                    else -> hasFormat(value)
                }
            }

            is List<*> -> node.any(::hasFormat)

            else -> false
        }
    }
}

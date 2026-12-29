// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker.BreakingChange
import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker.BreakingChangeType
import tools.jackson.databind.node.ObjectNode

/**
 * What saving a schema would break for callers, measured against the draft's base release: the
 * release its number is measured against, because only releases have callers. A schema saved in the
 * draft before is no baseline: a field added since the release and changed again breaks nobody.
 *
 * Not tied to one kind of resource: anything callers send data to by a schema (a template's data
 * contract now, a shared data type later) reads its schema in the base and in the draft, and measures
 * the next one here.
 *
 * @property base the release compared with; null when there is none, and then nothing breaks.
 * @property breakingChanges what the schema about to be saved rejects of the data [base] accepts.
 * @property added those of [breakingChanges] the stored schema does not make yet, by type and path:
 *   what this save adds.
 */
data class SchemaChangeCheck(
    val base: String?,
    val breakingChanges: List<BreakingChange>,
    val added: List<BreakingChange>,
) {
    companion object {
        private val checker = SchemaCompatibilityChecker()

        /** Nothing to measure against: no base release, or the resource is not in it. */
        fun unmeasured(base: String?): SchemaChangeCheck = SchemaChangeCheck(base, emptyList(), emptyList())

        /**
         * [next] measured against [released], the schema in release [base] (null for none, which a
         * release counts as accepting anything); [stored] is the draft's schema as saved now.
         * Formats checked in [next] that [released] did not check break too ([FormatCheckChange]).
         */
        fun measure(base: String, released: JudgedSchema?, stored: JudgedSchema?, next: JudgedSchema?): SchemaChangeCheck {
            val breaking = breaking(released, next)
            if (breaking.isEmpty()) return SchemaChangeCheck(base, breaking, emptyList())
            val saved = breaking(released, stored).map { it.type to it.path }.toSet()
            return SchemaChangeCheck(base, breaking, breaking.filter { (it.type to it.path) !in saved })
        }

        private fun breaking(old: JudgedSchema?, new: JudgedSchema?): List<BreakingChange> {
            val changes = checker.checkCompatibility(old?.fields, new?.fields).breakingChanges
            val formats = FormatCheckChange.of(old?.contract, new?.contract)
            return if (formats == FormatCheckChange.TURNED_ON) changes + BreakingChange(BreakingChangeType.CONSTRAINT_NARROWED, "", formats.description) else changes
        }
    }

    /**
     * A schema as a change to it is judged: its [fields] as its version resolves them, the data types
     * it includes followed (ADR 0061 section 7), and the same as a [contract] with its formats.
     */
    class JudgedSchema(val contract: FormatCheckChange.Contract, val fields: ObjectNode)
}

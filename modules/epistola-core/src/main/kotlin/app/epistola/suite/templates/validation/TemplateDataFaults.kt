// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.validation

import app.epistola.generation.marking.DataFault
import app.epistola.generation.marking.DataFault.Kind.INVALID
import app.epistola.generation.marking.DataFault.Kind.MISSING
import app.epistola.generation.marking.DataFault.Lacking
import app.epistola.suite.templates.validation.TemplateDataAnalyzer.Companion.escapePointerToken
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode

/**
 * Tells what the data does not supply *yet* from what it supplies *wrongly*, as a preview that marks
 * both has to (contract ADR 0013). Every violation of the data contract is one or the other.
 *
 * - **Missing**: an absent required value; a null or an empty text the contract refuses, which is what
 *   a form sends for a field nobody filled in; a list or an object with too few entries.
 * - **Invalid**: everything else.
 * - **A choice** (`anyOf`, `oneOf`) is judged by the option the data comes closest to: missing when
 *   supplying more would satisfy one of them.
 *
 * This is not [TemplateDataAnalysis]: that lists fields to ask someone for, optional ones the template
 * reads among them, and counts an empty value as a wrong one.
 */
@Component
class TemplateDataFaults(private val schemaValidator: JsonSchemaValidator) {

    /** @param data The data after its defaults are applied, so a value with a default is not missing */
    fun find(contract: ResolvedContract, data: ObjectNode): List<DataFault> {
        val violations = schemaValidator.validateDetailed(contract.schema, data)
        return Classification(ContractSchemas(contract.schema.node), data).of(violations, depth = 0).distinct()
    }

    private class Classification(private val schemas: ContractSchemas, private val data: ObjectNode) {

        /** The faults behind [violations], which share the first [depth] steps of their evaluation path. */
        fun of(violations: List<SchemaViolation>, depth: Int): List<DataFault> {
            val (ofChoices, direct) = violations.partition { it.choiceAt(depth) != null }
            return direct.flatMap(::fault) + ofChoices.groupBy { it.choiceAt(depth)!! }.flatMap { (choice, group) -> ofChoice(choice, group) }
        }

        /** The faults of the option the data comes closest to. */
        private fun ofChoice(choice: Choice, violations: List<SchemaViolation>): List<DataFault> {
            // The data satisfies more of the options than it may; what is wrong with the others does not matter.
            val tooMany = violations.any { it.evaluationPath.size == choice.depth && (it.arguments.firstOrNull()?.toString()?.toIntOrNull() ?: 0) > 1 }
            if (tooMany) return listOf(DataFault(choice.pointer, INVALID))
            val options = violations
                .filter { it.evaluationPath.size > choice.depth + 1 }
                .groupBy { it.evaluationPath[choice.depth] }
                .values.map { option ->
                    Option(of(option, choice.depth + 1), mismatch = option.any { it.keyword == "type" && it.pointer == choice.pointer })
                }
            val closest = options.minWithOrNull(compareBy({ !it.onlyMissing }, { it.mismatch }, { it.faults.size }))
                ?: return listOf(DataFault(choice.pointer, INVALID))
            return closest.faults
        }

        private fun fault(violation: SchemaViolation): List<DataFault> {
            val pointer = violation.pointer
            val property = violation.property?.let { "$pointer/${escapePointerToken(it)}" }
            return when (violation.keyword) {
                "required" -> listOf(absent(property ?: pointer))

                "dependentRequired" -> listOf(absent(violation.arguments.firstOrNull()?.let { "$pointer/${escapePointerToken(it.toString())}" } ?: pointer))

                "dependencies" -> dependencies(violation)

                "minItems" -> listOf(DataFault(pointer, MISSING, Lacking.Items(tooFew(violation))))

                "contains", "minContains" -> listOf(DataFault(pointer, MISSING, Lacking.Items(1)))

                "minProperties" -> listOf(DataFault(pointer, MISSING, Lacking.Members))

                // The member that should not be there, which a template that follows the contract never uses.
                "additionalProperties", "unevaluatedProperties", "propertyNames" -> listOf(DataFault(property ?: pointer, INVALID))

                else -> listOf(DataFault(pointer, if (isEmpty(data.at(pointer))) MISSING else INVALID))
            }
        }

        /** The older `dependencies` reports the member that is there, not the ones it asks for. */
        private fun dependencies(violation: SchemaViolation): List<DataFault> {
            val pointer = violation.pointer
            val rules = schemas.along(violation.evaluationPath.subList(0, violation.evaluationPath.lastIndexOf("dependencies") + 1))
            val asked = violation.property?.let { rules?.get(it) }?.takeIf { it.isArray } ?: return listOf(DataFault(pointer, MISSING, Lacking.Members))
            return asked.values().map { it.asString() }
                .filter { data.at(pointer).get(it) == null }
                .map { absent("$pointer/${escapePointerToken(it)}") }
        }

        private fun absent(pointer: String): DataFault {
            val leastItems = schemas.schemaAt(pointer)?.get("minItems")?.takeIf { it.isNumber }?.asInt() ?: 0
            return DataFault(pointer, MISSING, if (leastItems > 0) Lacking.Items(leastItems) else null)
        }

        private fun tooFew(violation: SchemaViolation): Int {
            val least = violation.arguments.firstOrNull()?.toString()?.toIntOrNull() ?: return 1
            return (least - data.at(violation.pointer).size()).coerceAtLeast(1)
        }

        private fun isEmpty(value: JsonNode): Boolean = value.isNull || (value.isString && value.asString().isEmpty())
    }

    private class Option(val faults: List<DataFault>, val mismatch: Boolean) {
        val onlyMissing: Boolean = faults.all { it.kind == MISSING }
    }

    /** A choice in the contract as it applies to one place in the data; its options start at [depth] of the path. */
    private data class Choice(val path: List<String>, val pointer: String) {
        val depth: Int get() = path.size
    }

    private companion object {
        val CHOICES = setOf("anyOf", "oneOf")

        /** Keywords followed in the path by a name or an index, and how many steps into the data the pair takes. */
        val WITH_NAME = mapOf("properties" to 1, "patternProperties" to 1, "prefixItems" to 1, "allOf" to 0, "anyOf" to 0, "oneOf" to 0, "dependentSchemas" to 0, "\$defs" to 0)

        /** Keywords that step into the data on their own. */
        val INTO_DATA = setOf("items", "additionalItems", "additionalProperties", "unevaluatedProperties", "unevaluatedItems", "contains")

        /** The first choice this violation was found under, from [from] on in its path; null when under none. */
        fun SchemaViolation.choiceAt(from: Int): Choice? {
            var at = 0
            var steps = 0
            while (at < evaluationPath.size) {
                val keyword = evaluationPath[at]
                if (keyword in CHOICES && at >= from) {
                    return Choice(evaluationPath.subList(0, at + 1), pointer.split('/').take(steps + 1).joinToString("/"))
                }
                val named = WITH_NAME[keyword]
                steps += named ?: if (keyword in INTO_DATA && at < evaluationPath.lastIndex) 1 else 0
                at += if (named != null) 2 else 1
            }
            return null
        }
    }
}

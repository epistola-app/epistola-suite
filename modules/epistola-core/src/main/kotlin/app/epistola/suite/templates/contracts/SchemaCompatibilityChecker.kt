// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode

/**
 * Checks backwards compatibility between two JSON Schema versions.
 * A new schema is backwards compatible when all data valid under the old schema
 * remains valid under the new schema.
 *
 * What a breaking data-contract change is when a draft is compared with its base release
 * (`ChangeKindEvaluator`, contract ADR 0001). This is a stateless utility — instantiate directly, no
 * Spring injection needed.
 */
class SchemaCompatibilityChecker {

    data class CompatibilityResult(
        val compatible: Boolean,
        val breakingChanges: List<BreakingChange>,
    )

    data class BreakingChange(
        val type: BreakingChangeType,
        val path: String,
        val description: String,
    )

    enum class BreakingChangeType {
        FIELD_REMOVED,
        TYPE_CHANGED,
        REQUIRED_ADDED,
        MADE_REQUIRED,
        CONSTRAINT_NARROWED,
    }

    fun checkCompatibility(oldSchema: ObjectNode?, newSchema: ObjectNode?): CompatibilityResult {
        if (oldSchema == null && newSchema == null) {
            return CompatibilityResult(compatible = true, breakingChanges = emptyList())
        }
        if (oldSchema != null && newSchema == null) {
            return CompatibilityResult(
                compatible = false,
                breakingChanges = listOf(BreakingChange(BreakingChangeType.FIELD_REMOVED, "", "Schema removed entirely")),
            )
        }
        if (oldSchema == null) {
            return CompatibilityResult(compatible = true, breakingChanges = emptyList())
        }

        val changes = mutableListOf<BreakingChange>()
        compareProperties(oldSchema, newSchema!!, "", changes)
        return CompatibilityResult(compatible = changes.isEmpty(), breakingChanges = changes)
    }

    private fun compareProperties(oldSchema: ObjectNode, newSchema: ObjectNode, basePath: String, changes: MutableList<BreakingChange>) {
        val oldProperties = oldSchema.get("properties") as? ObjectNode
        val newProperties = newSchema.get("properties") as? ObjectNode

        val oldRequired: Set<String> = extractRequired(oldSchema)
        val newRequired: Set<String> = extractRequired(newSchema)

        if (basePath.isEmpty()) checkUnknownFields(oldSchema, newSchema, basePath, "The data", changes)

        if (oldProperties != null) {
            val oldFields = fieldNames(oldProperties)
            val newFields = if (newProperties != null) fieldNames(newProperties) else emptySet()

            for (fieldName in oldFields) {
                val path = if (basePath.isEmpty()) fieldName else "$basePath.$fieldName"

                if (!newFields.contains(fieldName)) {
                    changes.add(BreakingChange(BreakingChangeType.FIELD_REMOVED, path, "\"$fieldName\" removed"))
                    continue
                }

                val oldField = oldProperties.get(fieldName) as? ObjectNode ?: continue
                val newField = newProperties!!.get(fieldName) as? ObjectNode ?: continue

                // A change of type, unless the new type still includes the old one: `null` joining
                // a type accepts more, it does not change it.
                val oldType = effectiveType(oldField)
                val newType = effectiveType(newField)
                val typeChanged = oldType != null && newType != null && !newType.includes(oldType)
                if (typeChanged) {
                    changes.add(BreakingChange(BreakingChangeType.TYPE_CHANGED, path, "\"$fieldName\" type changed from $oldType to $newType"))
                }

                // Check a field callers may omit becoming one they must send. A field
                // may be omitted while it is optional or has a `default` for generation
                // to fall back to, so both optional → required and a required field
                // losing its default break data that leaves it out.
                val wasOmittable = !oldRequired.contains(fieldName) || oldField.has("default")
                val isOmittable = !newRequired.contains(fieldName) || newField.has("default")
                if (wasOmittable && !isOmittable) {
                    val description = if (oldRequired.contains(fieldName)) {
                        "\"$fieldName\" no longer has a default, so it is now required"
                    } else {
                        "\"$fieldName\" is now required"
                    }
                    changes.add(BreakingChange(BreakingChangeType.MADE_REQUIRED, path, description))
                }

                // A changed type already says existing values may no longer fit.
                if (!typeChanged) checkConstraintNarrowing(oldField, newField, path, "\"$fieldName\"", changes)

                // Recurse into nested objects
                if (oldField.schemaTypes().contains("object") && newField.schemaTypes().contains("object")) {
                    checkUnknownFields(oldField, newField, path, "\"$fieldName\"", changes)
                    compareProperties(oldField, newField, path, changes)
                } else if (oldField.schemaTypes().contains("array") && newField.schemaTypes().contains("array")) {
                    val oldItems = oldField.get("items") as? ObjectNode
                    val newItems = newField.get("items") as? ObjectNode
                    if (oldItems != null && newItems != null) {
                        val items = "each item of \"$fieldName\""
                        if (oldItems.schemaTypes().contains("object") && newItems.schemaTypes().contains("object")) {
                            checkUnknownFields(oldItems, newItems, "$path[]", items, changes)
                            compareProperties(oldItems, newItems, "$path[]", changes)
                        }
                        checkConstraintNarrowing(oldItems, newItems, "$path[]", items, changes)
                    }
                }
            }
        }

        // Check for new required fields (not in old schema at all). A `default` is exempt:
        // existing data missing the field still renders, since generation falls back to it.
        if (newProperties != null) {
            val oldFields = if (oldProperties != null) fieldNames(oldProperties) else emptySet()
            for (fieldName in newRequired) {
                if (!oldFields.contains(fieldName)) {
                    val newField = newProperties.get(fieldName) as? ObjectNode
                    if (newField?.has("default") == true) continue
                    val path = if (basePath.isEmpty()) fieldName else "$basePath.$fieldName"
                    changes.add(BreakingChange(BreakingChangeType.REQUIRED_ADDED, path, "\"$fieldName\" added as required"))
                }
            }
        }
    }

    /**
     * Detects constraint narrowing: when a new schema adds or tightens constraints
     * that would reject data previously accepted by the old schema. [subject] names
     * what the description is about, such as `"amount"` or `each item of "lines"`.
     * A pattern or format that changed counts as narrowed: whether the new one accepts
     * everything the old one did is not decided here.
     */
    private fun checkConstraintNarrowing(oldField: ObjectNode, newField: ObjectNode, path: String, subject: String, changes: MutableList<BreakingChange>) {
        fun narrowed(description: String) = changes.add(BreakingChange(BreakingChangeType.CONSTRAINT_NARROWED, path, "$subject $description"))

        // Null: the type no longer lists it
        if (oldField.schemaTypes().contains("null") && !newField.schemaTypes().contains("null") && newField.has("type")) {
            narrowed("no longer accepts null")
        }

        // Enum: values removed from the allowed set, compared as JSON values
        val oldEnum = (oldField.get("enum") as? ArrayNode)?.toList()
        val newEnum = (newField.get("enum") as? ArrayNode)?.toList()
        if (oldEnum != null && newEnum != null) {
            val removed = oldEnum.filter { it !in newEnum }
            if (removed.isNotEmpty()) narrowed("no longer accepts: ${removed.joinToString { describe(it) }}")
        } else if (oldEnum == null && newEnum != null) {
            narrowed("now accepts only: ${newEnum.joinToString { describe(it) }}")
        }

        // Const: a fixed value set or changed
        val newConst = newField.get("const")
        if (newConst != null && newConst != oldField.get("const")) narrowed("must now be ${describe(newConst)}")

        // Numeric: lower bounds raised, upper bounds lowered
        checkBound(oldField, newField, "minimum", raises = true) { narrowed("must now be at least $it") }
        checkBound(oldField, newField, "exclusiveMinimum", raises = true) { narrowed("must now be more than $it") }
        checkBound(oldField, newField, "maximum", raises = false) { narrowed("must now be at most $it") }
        checkBound(oldField, newField, "exclusiveMaximum", raises = false) { narrowed("must now be less than $it") }

        // String lengths
        checkBound(oldField, newField, "minLength", raises = true) { narrowed("must now be at least $it characters") }
        checkBound(oldField, newField, "maxLength", raises = false) { narrowed("must now be at most $it characters") }

        // Array sizes and uniqueness
        checkBound(oldField, newField, "minItems", raises = true) { narrowed("must now hold at least $it ${items(it)}") }
        checkBound(oldField, newField, "maxItems", raises = false) { narrowed("must now hold at most $it ${items(it)}") }
        if (newField.get("uniqueItems")?.asBoolean() == true && oldField.get("uniqueItems")?.asBoolean() != true) {
            narrowed("must now hold unique items")
        }

        // Pattern and format: added or changed
        val newPattern = newField.get("pattern")?.takeIf { it.isString }?.asString()
        if (newPattern != null && newPattern != oldField.get("pattern")?.takeIf { it.isString }?.asString()) {
            narrowed("must now match $newPattern")
        }
        val newFormat = newField.get("format")?.takeIf { it.isString }?.asString()
        if (newFormat != null && newFormat != oldField.get("format")?.takeIf { it.isString }?.asString()) {
            narrowed("must now be formatted as $newFormat")
        }
    }

    /**
     * An object that starts to reject the fields its schema does not name
     * (`additionalProperties: false`), or to check them against a schema where it
     * accepted any, narrows what it accepts.
     */
    private fun checkUnknownFields(oldSchema: ObjectNode, newSchema: ObjectNode, path: String, subject: String, changes: MutableList<BreakingChange>) {
        val old = oldSchema.get("additionalProperties")
        val new = newSchema.get("additionalProperties") ?: return
        val oldAcceptsAny = old == null || (old.isBoolean && old.asBoolean())
        val description = when {
            new.isBoolean && !new.asBoolean() && !(old?.isBoolean == true && !old.asBoolean()) ->
                "no longer accepts fields the contract does not name"

            new.isObject && oldAcceptsAny -> "now checks the fields the contract does not name against a schema"

            else -> return
        }
        changes.add(BreakingChange(BreakingChangeType.CONSTRAINT_NARROWED, path, "$subject $description"))
    }

    /**
     * Reports [keyword] when the new bound is set where there was none, or moved past
     * the old one: up for a lower bound ([raises]), down for an upper one. The bound is
     * named as the schema writes it.
     */
    private fun checkBound(oldField: ObjectNode, newField: ObjectNode, keyword: String, raises: Boolean, report: (String) -> Unit) {
        val newNode = newField.get(keyword)?.takeIf { it.isNumber } ?: return
        val oldNode = oldField.get(keyword)?.takeIf { it.isNumber }
        val stricter = oldNode == null ||
            if (raises) newNode.decimalValue() > oldNode.decimalValue() else newNode.decimalValue() < oldNode.decimalValue()
        if (stricter) report(newNode.toString())
    }

    private fun items(count: String) = if (count == "1") "item" else "items"

    /** A value as the description names it: text as it is, anything else as JSON. */
    private fun describe(value: JsonNode): String = if (value.isString) value.asString() else value.toString()

    private fun extractRequired(schema: ObjectNode): Set<String> {
        val requiredNode = schema.get("required") ?: return emptySet()
        val result = mutableSetOf<String>()
        for (element in requiredNode) {
            result.add(element.asString())
        }
        return result
    }

    private fun fieldNames(node: ObjectNode): Set<String> {
        val result = mutableSetOf<String>()
        for ((key, _) in node.properties()) {
            result.add(key)
        }
        return result
    }

    /** A field's type without `null`, with a list's item type: what a change of type compares. */
    private data class EffectiveType(val types: Set<String>, val items: EffectiveType?) {
        /** True when every value of [other]'s type is also of this one. */
        fun includes(other: EffectiveType): Boolean = types.containsAll(other.types) && (other.items == null || items == null || items.includes(other.items))

        override fun toString(): String {
            val name = types.sorted().joinToString("|")
            return if (items != null) "$name<$items>" else name
        }
    }

    private fun effectiveType(node: JsonNode?): EffectiveType? {
        if (node == null) return null
        val types = node.schemaTypes() - "null"
        if (types.isEmpty()) return null
        val items = if ("array" in types) effectiveType(node.get("items")) else null
        return EffectiveType(types, items)
    }
}

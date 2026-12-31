// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.catalog.protocol.TextFields
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.JsonNodeFactory
import tools.jackson.databind.node.ObjectNode
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Checks backwards compatibility between two JSON Schema versions: a new schema is backwards
 * compatible when all data valid under the old schema remains valid under the new one. Two policies
 * add to that. A field removed is breaking, though no data is refused: the template no longer reads
 * what callers send. A field newly named is not, though data could hold it before with any value: a
 * field the contract did not name was never promised.
 *
 * What a breaking data-contract change is when a draft is compared with its base release
 * (`ChangeKindEvaluator`, contract ADR 0001), and what the contract editor warns about before a save
 * ([app.epistola.suite.templates.contracts.queries.CheckDataContractChange]). Stateless —
 * instantiate directly, no Spring injection needed.
 *
 * Two schema nodes are compared as a whole, recursively. Local `$ref`s are followed (a cycle once)
 * and an `allOf` whose members do not conflict is merged first. A field with few possible values
 * (`enum`, `const`, yes/no, null) has each value judged against the new rules; other fields are
 * compared rule by rule, for the kinds of value the old schema accepted, so a new `minimum` narrows
 * a field only if it took numbers. Bounds are compared as bounds (`exclusiveMinimum: 0` against
 * `minimum: 1`), on whole numbers for an integer field, and a `default` excuses a missing field only
 * where generation fills it in. A rule this check cannot decide — a new or changed `pattern` or
 * `format`, a keyword it does not compare such as `anyOf` — counts as breaking, to be safe, with
 * [BreakingChange.certain] false. `SchemaCompatibilityOracleTest` holds all of this to the JSON
 * Schema validator itself.
 */
class SchemaCompatibilityChecker {

    data class CompatibilityResult(
        val compatible: Boolean,
        val breakingChanges: List<BreakingChange>,
    )

    /**
     * @property certain false when the change may refuse no data the old schema accepts: it involves a
     *   pattern, a format, or a keyword this check does not compare. It counts as breaking all the same.
     */
    data class BreakingChange(
        val type: BreakingChangeType,
        val path: String,
        val description: String,
        val certain: Boolean = true,
    )

    enum class BreakingChangeType {
        FIELD_REMOVED,
        TYPE_CHANGED,
        REQUIRED_ADDED,
        MADE_REQUIRED,
        CONSTRAINT_NARROWED,
    }

    /**
     * Null stands for no data contract, which accepts any input, as a release reads it
     * (`TemplateResourceType`): adding a contract is breaking, removing one is not.
     */
    fun checkCompatibility(oldSchema: ObjectNode?, newSchema: ObjectNode?): CompatibilityResult {
        if (newSchema == null) {
            return CompatibilityResult(compatible = true, breakingChanges = emptyList())
        }
        if (oldSchema == null) {
            return CompatibilityResult(
                compatible = false,
                breakingChanges = listOf(BreakingChange(BreakingChangeType.CONSTRAINT_NARROWED, "", "A data contract was added, which rejects input accepted before")),
            )
        }

        val changes = mutableListOf<BreakingChange>()
        Comparison(oldSchema, newSchema, changes).compare(oldSchema, newSchema, At(path = "", subject = DATA, data = true))
        return CompatibilityResult(compatible = changes.isEmpty(), breakingChanges = changes)
    }

    /**
     * Where a comparison is: the [path] a change is reported at, the [subject] its description names,
     * whether generation fills in a missing field's `default` here in the old and the new contract,
     * and the pairs of `$ref`s already being compared on the way down.
     */
    private data class At(
        val path: String,
        val subject: String,
        val depth: Int = 0,
        val oldDefaults: Boolean = true,
        val newDefaults: Boolean = true,
        val refs: Set<Pair<String, String>> = emptySet(),
        /** The data as a whole, which is always an object. */
        val data: Boolean = false,
        /** An old schema around this one holds a rule this check does not compare, which may already refuse what a change here does. */
        val uncertain: Boolean = false,
    ) {
        fun field(name: String, oldDefaults: Boolean, newDefaults: Boolean) = At(if (path.isEmpty()) name else "$path.$name", "\"$name\"", depth + 1, oldDefaults, newDefaults, refs, uncertain = uncertain)

        // Generation fills in defaults only along `properties`, not in list items or unnamed fields.
        fun items() = At("$path[]", "each item of $subject", depth + 1, oldDefaults = false, newDefaults = false, refs = refs, uncertain = uncertain)

        fun others() = At(
            path,
            if (data) "a field the contract does not name" else "a field of $subject the contract does not name",
            depth + 1,
            oldDefaults = false,
            newDefaults = false,
            refs = refs,
            uncertain = uncertain,
        )
    }

    /** One comparison: the two contracts' roots, which their `$ref`s point into, and what it found. */
    private class Comparison(
        private val oldRoot: ObjectNode,
        private val newRoot: ObjectNode,
        private val changes: MutableList<BreakingChange>,
    ) {
        private fun narrowed(at: At, description: String, certain: Boolean) {
            changes += BreakingChange(BreakingChangeType.CONSTRAINT_NARROWED, at.path, "${at.subject} $description", certain)
        }

        fun compare(old: JsonNode?, new: JsonNode?, start: At) {
            var at = start
            val oldRef = old?.get("\$ref")?.takeIf { it.isString }?.asString()
            val newRef = new?.get("\$ref")?.takeIf { it.isString }?.asString()
            if (oldRef != null && newRef != null) {
                // A recursive definition: compared once on the way down, a difference shows there.
                if (oldRef to newRef in at.refs) return
                at = at.copy(refs = at.refs + (oldRef to newRef))
            }
            val o = view(old, oldRoot) ?: return
            val oldTypes = o.schemaTypes()
            // The data as a whole is an object, so only the object an old schema accepts is promised.
            val oTypes = if (at.data) (oldTypes.ifEmpty { setOf(OBJECT) } intersect setOf(OBJECT)).ifEmpty { return } else oldTypes
            if (at.data && finiteValues(o)?.none { it.isObject } == true) return
            val n = view(new, newRoot) ?: return narrowed(at, "no longer accepts any value", certain = !at.uncertain && !isOpaque(o))
            if (o == n && !containsRef(o)) return
            if (at.depth > MAX_DEPTH) {
                narrowed(at, "changes deeper than this check compares", certain = false)
                return
            }
            // What an old schema with a keyword this check does not compare accepts is not known, so
            // no change on it, or within it, is certain to refuse a value.
            val opaque = at.uncertain || isOpaque(o)
            at = at.copy(uncertain = opaque)

            val previousTexts = o.get(TextFields.TEXTS)
            if (previousTexts != null && previousTexts != n.get(TextFields.TEXTS)) {
                fun offer(raw: JsonNode?): TextFields.Offer? {
                    if (raw == null) return null
                    val value = JsonMapper.builder().build().convertValue(raw, Any::class.java)
                    return TextFields.at(mapOf("\$ref" to TextFields.FIELD_SCHEMA, TextFields.TEXTS to value), "")?.offer
                }
                val previous = offer(previousTexts)
                val next = offer(n.get(TextFields.TEXTS))
                if (previous == null || next == null || !next.covers(previous)) narrowed(at, "permits fewer standard text selections", certain = previous != null && next != null)
                // A value of a role the field no longer binds cannot be filled in, so a letter holding one is
                // refused; one bound to other data still fills in, unless that data is not there.
                if (previous != null && next != null) {
                    previous.roles.forEach { (role, binding) ->
                        when (next.roles[role]) {
                            null -> narrowed(at, "no longer binds the standard texts' role '$role'", certain = true)
                            binding -> Unit
                            else -> narrowed(at, "binds the standard texts' role '$role' to other data", certain = false)
                        }
                    }
                }
            }

            var uncomparedChanged = false
            for (keyword in UNCOMPARED) {
                val value = n.get(keyword) ?: continue
                if (value != o.get(keyword)) {
                    narrowed(at, "has a new or changed $keyword, which this check does not compare", certain = false)
                    uncomparedChanged = true
                }
            }

            val finite = finiteValues(o)
            if (finite != null) {
                compareValues(o, n, oTypes, if (at.data) finite.filter { it.isObject } else finite, at, opaque, uncomparedChanged)
                return
            }

            val oBase = baseTypes(o, oTypes)
            val nTypes = n.schemaTypes()
            if (nTypes.isNotEmpty()) {
                if (oTypes.isEmpty()) {
                    narrowed(at, "must now be of type ${describeTypes(nTypes)}", certain = !opaque)
                } else {
                    if (oBase.isNotEmpty() && !covers(nTypes - NULL, oBase)) {
                        changes += BreakingChange(
                            BreakingChangeType.TYPE_CHANGED,
                            at.path,
                            "${at.subject} type changed from ${describeTypes(oTypes - NULL)} to ${describeTypes((nTypes - NULL).ifEmpty { nTypes })}",
                            certain = !opaque,
                        )
                        return
                    }
                    if (NULL in oTypes && NULL !in nTypes) narrowed(at, "no longer accepts null", certain = !opaque)
                }
            }

            (n.get("enum") as? ArrayNode)?.let { values -> narrowed(at, "now accepts only: ${values.joinToString { describe(it) }}", certain = !opaque) }
            n.get("const")?.let { narrowed(at, "must now be ${describe(it)}", certain = !opaque) }

            if (admits(oTypes, NUMBER) && admits(nTypes, NUMBER)) compareNumbers(o, n, oBase == setOf(INTEGER), at, opaque)
            if (admits(oTypes, STRING) && admits(nTypes, STRING)) compareText(o, n, at, opaque)
            if (admits(oTypes, ARRAY) && admits(nTypes, ARRAY)) compareLists(o, n, at, opaque)
            if (admits(oTypes, OBJECT) && admits(nTypes, OBJECT)) {
                compareObjects(o, n, at, opaque, oldDirect = at.oldDefaults && o === old, newDirect = at.newDefaults && n === new)
            }
        }

        /** An old schema with few possible values: each one the new rules refuse is named. */
        private fun compareValues(o: ObjectNode, n: ObjectNode, oTypes: Set<String>, values: List<JsonNode>, at: At, opaque: Boolean, uncomparedChanged: Boolean) {
            // A rule the two share holds for every old value already, and may be one judged only by the validator.
            val judged = withoutShared(n, o)
            val refused = mutableListOf<JsonNode>()
            var undecided = false
            for (value in values) {
                when (accepts(value, judged, newRoot)) {
                    false -> refused.add(value)
                    null -> undecided = true
                    true -> Unit
                }
            }
            if (refused.isNotEmpty()) {
                val certain = !opaque && refused.any { accepts(it, o, oldRoot) == true }
                val nTypes = n.schemaTypes()
                val oBase = oTypes - NULL
                when {
                    nTypes.isNotEmpty() && oBase.isNotEmpty() && !covers(nTypes - NULL, oBase) && refused.any { value -> valueTypes(value).none { it in nTypes } } ->
                        changes += BreakingChange(
                            BreakingChangeType.TYPE_CHANGED,
                            at.path,
                            "${at.subject} type changed from ${describeTypes(oBase)} to ${describeTypes((nTypes - NULL).ifEmpty { nTypes })}",
                            certain,
                        )

                    refused.singleOrNull()?.isNull == true -> narrowed(at, "no longer accepts null", certain)

                    else -> narrowed(at, "no longer accepts: ${refused.joinToString { describe(it) }}", certain)
                }
            }
            if (undecided) {
                var named = uncomparedChanged
                newPattern(o, n)?.let {
                    narrowed(at, "must now match $it", certain = false)
                    named = true
                }
                newFormat(o, n)?.let {
                    narrowed(at, "must now be formatted as $it", certain = false)
                    named = true
                }
                if (!named) narrowed(at, "has new or changed rules this check cannot apply to its values", certain = false)
            }
        }

        private fun compareNumbers(o: ObjectNode, n: ObjectNode, integers: Boolean, at: At, opaque: Boolean) {
            val oldStep = o.get("multipleOf")?.takeIf { it.isNumber }?.decimalValue()
            // A step on the old field may already keep out the values between two bounds.
            val certain = !opaque && (oldStep == null || (integers && oldStep.compareTo(BigDecimal.ONE) == 0))
            for (lower in listOf(true, false)) {
                val before = bound(o, lower, integers)
                val after = bound(n, lower, integers) ?: continue
                if (before == null || after.stricterThan(before, lower)) narrowed(at, "must now be ${after.label}", certain)
            }
            val step = n.get("multipleOf")?.takeIf { it.isNumber } ?: return
            val stepBefore = oldStep ?: if (integers) BigDecimal.ONE else null
            if (stepBefore == null || stepBefore.remainder(step.decimalValue()).signum() != 0) {
                narrowed(at, "must now be a multiple of $step", certain = !opaque)
            }
        }

        private fun compareText(o: ObjectNode, n: ObjectNode, at: At, opaque: Boolean) {
            // A pattern or format on the old field may already keep out what a new length refuses.
            val certain = !opaque && !o.has("pattern") && !o.has("format")
            raised(o, n, "minLength") { narrowed(at, "must now be at least $it ${plural(it, "character")}", certain) }
            lowered(o, n, "maxLength") { narrowed(at, "must now be at most $it ${plural(it, "character")}", certain) }
            newPattern(o, n)?.let { narrowed(at, "must now match $it", certain = false) }
            newFormat(o, n)?.let { narrowed(at, "must now be formatted as $it", certain = false) }
        }

        private fun compareLists(o: ObjectNode, n: ObjectNode, at: At, opaque: Boolean) {
            val oldItems = o.get("items")
            val newItems = n.get("items")
            val tuple = oldItems is ArrayNode || newItems is ArrayNode
            raised(o, n, "minItems") { narrowed(at, "must now hold at least $it ${plural(it, "item")}", !opaque) }
            // `items: false`: only an empty list was accepted, which nothing but a minimum refuses.
            if (!tuple && view(oldItems, oldRoot) == null) return
            lowered(o, n, "maxItems") { narrowed(at, "must now hold at most $it ${plural(it, "item")}", !opaque) }
            val atMostOne = (o.int("maxItems") ?: Int.MAX_VALUE) <= 1
            if (n.get("uniqueItems")?.asBoolean() == true && o.get("uniqueItems")?.asBoolean() != true && !atMostOne) {
                narrowed(at, "must now hold unique items", !opaque)
            }
            if (tuple) {
                // Tuple validation, `items` as a list: not compared.
                if (newItems != null && newItems != oldItems) narrowed(at, "has new or changed items, which this check does not compare", certain = false)
                return
            }
            compare(oldItems, newItems, at.items())
        }

        /**
         * [oldDirect] and [newDirect]: whether generation fills in this object's fields' defaults —
         * along `properties` only, and not through a `$ref` or an `allOf`.
         */
        private fun compareObjects(o: ObjectNode, n: ObjectNode, at: At, opaque: Boolean, oldDirect: Boolean, newDirect: Boolean) {
            val certain = !opaque
            val oldProperties = o.get("properties") as? ObjectNode
            val newProperties = n.get("properties") as? ObjectNode
            val oldNames = oldProperties?.properties()?.map { it.key }?.toSet().orEmpty()
            val newNames = newProperties?.properties()?.map { it.key }?.toSet().orEmpty()
            val oldRequired = required(o)
            val newRequired = required(n)
            val closed = view(o.get("additionalProperties"), oldRoot) == null && !o.has("patternProperties")

            val fewestBefore = maxOf(o.int("minProperties") ?: 0, oldRequired.size)
            n.int("minProperties")?.let { if (it > fewestBefore) narrowed(at, "must now have at least $it ${plural(it, "field")}", certain) }
            val mostBefore = minOf(o.int("maxProperties") ?: Int.MAX_VALUE, if (closed) oldNames.size else Int.MAX_VALUE)
            n.int("maxProperties")?.let { if (it < mostBefore) narrowed(at, "must now have at most $it ${plural(it, "field")}", certain) }

            for (name in oldNames) {
                val newField = newProperties?.get(name)
                if (newField == null) {
                    changes += BreakingChange(BreakingChangeType.FIELD_REMOVED, at.field(name, false, false).path, "\"$name\" removed")
                    continue
                }
                val oldField = oldProperties!!.get(name)
                // A field callers may omit becoming one they must send. A field may be omitted while
                // it is optional or has a `default` for generation to fall back to, so both
                // optional → required and a required field losing its default break data that
                // leaves it out.
                val wasOmittable = name !in oldRequired || (oldDirect && hasDefault(oldField))
                val isOmittable = name !in newRequired || (newDirect && hasDefault(newField))
                if (wasOmittable && !isOmittable) {
                    val description = if (name in oldRequired) "\"$name\" no longer has a default, so it is now required" else "\"$name\" is now required"
                    changes += BreakingChange(BreakingChangeType.MADE_REQUIRED, at.field(name, false, false).path, description, certain)
                }
                compare(oldField, newField, at.field(name, oldDirect, newDirect))
            }

            val oldOthers = o.get("additionalProperties")
            for (name in newNames - oldNames) {
                val newField = newProperties!!.get(name)
                // A `default` is exempt where generation falls back to it for data missing the field.
                if (name in newRequired && name !in oldRequired && !(newDirect && hasDefault(newField))) {
                    changes += BreakingChange(BreakingChangeType.REQUIRED_ADDED, at.field(name, false, false).path, "\"$name\" added as required", certain)
                }
                // Data could hold the field before, but the contract promised something about it
                // only if it said what fields it did not name may hold.
                if (oldOthers != null && !(oldOthers.isBoolean && oldOthers.asBoolean())) compare(oldOthers, newField, at.field(name, false, newDirect))
            }

            for (name in newRequired - oldRequired - oldNames - newNames) {
                changes += BreakingChange(BreakingChangeType.REQUIRED_ADDED, at.field(name, false, false).path, "\"$name\" added as required", certain)
            }

            if (view(n.get("additionalProperties"), newRoot) == null) {
                if (!closed) narrowed(at, "no longer accepts fields the contract does not name", certain)
            } else {
                compare(oldOthers, n.get("additionalProperties"), at.others())
            }
        }

        /** The values [o] can take when they are few: its `enum` or `const`, or yes/no and null. Null otherwise. */
        private fun finiteValues(o: ObjectNode): List<JsonNode>? {
            val enum = (o.get("enum") as? ArrayNode)?.toList()
            val const = o.get("const")
            val candidates = when {
                enum != null && const != null -> enum.filter { same(it, const) }

                enum != null -> enum

                const != null -> listOf(const)

                else -> {
                    val types = o.schemaTypes()
                    if (types.isEmpty() || !FINITE_TYPES.containsAll(types)) return null
                    buildList {
                        if (BOOLEAN in types) addAll(listOf(FACTORY.booleanNode(true), FACTORY.booleanNode(false)))
                        if (NULL in types) add(FACTORY.nullNode())
                    }
                }
            }
            // A value the old schema's own rules refuse was never accepted.
            return candidates.filter { accepts(it, o, oldRoot) != false }
        }

        /**
         * Whether [schema] accepts [value] by the rules this check knows: true or false when it can
         * tell, null when a pattern, a format or a keyword it does not compare decides.
         */
        private fun accepts(value: JsonNode, schema: ObjectNode?, root: ObjectNode, depth: Int = 0): Boolean? {
            if (schema == null) return false
            if (depth > MAX_DEPTH) return null
            val types = schema.schemaTypes()
            if (types.isNotEmpty() && valueTypes(value).none { it in types }) return false
            (schema.get("enum") as? ArrayNode)?.let { values -> if (values.none { same(it, value) }) return false }
            schema.get("const")?.let { if (!same(it, value)) return false }
            var undecided = isOpaque(schema)
            fun member(result: Boolean?): Boolean {
                if (result == null) undecided = true
                return result == false
            }
            when {
                value.isString -> {
                    val length = value.asString().let { it.codePointCount(0, it.length) }
                    schema.int("minLength")?.let { if (length < it) return false }
                    schema.int("maxLength")?.let { if (length > it) return false }
                    if (schema.has("pattern") || schema.has("format")) undecided = true
                }

                value.isNumber -> {
                    val number = value.decimalValue()
                    for (lower in listOf(true, false)) {
                        bound(schema, lower, integers = false)?.let { if (!it.admits(number, lower)) return false }
                    }
                    schema.get("multipleOf")?.takeIf { it.isNumber }?.let { if (number.remainder(it.decimalValue()).signum() != 0) return false }
                }

                value.isArray -> {
                    schema.int("minItems")?.let { if (value.size() < it) return false }
                    schema.int("maxItems")?.let { if (value.size() > it) return false }
                    val items = value.toList()
                    if (schema.get("uniqueItems")?.asBoolean() == true && items.distinct().size != items.size) return false
                    when (val itemSchema = schema.get("items")) {
                        null -> Unit
                        is ArrayNode -> undecided = true
                        else -> for (item in items) if (member(accepts(item, view(itemSchema, root), root, depth + 1))) return false
                    }
                }

                value.isObject -> {
                    schema.int("minProperties")?.let { if (value.size() < it) return false }
                    schema.int("maxProperties")?.let { if (value.size() > it) return false }
                    if (required(schema).any { !value.has(it) }) return false
                    val properties = schema.get("properties") as? ObjectNode
                    for ((name, member) in value.properties()) {
                        val memberSchema = properties?.get(name) ?: schema.get("additionalProperties")
                        if (member(accepts(member, view(memberSchema, root), root, depth + 1))) return false
                    }
                }
            }
            return if (undecided) null else true
        }

        /**
         * [node] as the rules it stands for. `true` or absent is the empty schema, anything; `false`
         * and `not: {}` are null, nothing. A local `$ref` is followed and an `allOf` whose members do
         * not conflict is merged in; one that cannot be stays as it is, a keyword this check does not
         * compare. Returns [node] itself when there is nothing to resolve.
         */
        private fun view(node: JsonNode?, root: ObjectNode, seen: Set<String> = emptySet()): ObjectNode? {
            if (node == null || node.isMissingNode) return EMPTY
            if (node.isBoolean) return if (node.asBoolean()) EMPTY else null
            if (node !is ObjectNode) return EMPTY
            var result: ObjectNode = node
            val reference = node.get("\$ref")?.takeIf { it.isString }?.asString()
            if (reference != null && reference.startsWith("#") && reference !in seen) {
                val target = root.at(reference.removePrefix("#"))
                if (!target.isMissingNode) {
                    val resolved = view(target, root, seen + reference) ?: return null
                    merge(resolved, node.deepCopy().apply { remove("\$ref") })?.let { result = it }
                }
            }
            val allOf = result.get("allOf") as? ArrayNode
            if (allOf != null) {
                var merged: ObjectNode? = result.deepCopy().apply { remove("allOf") }
                for (member in allOf) {
                    val memberView = view(member, root, seen) ?: return null
                    merged = merged?.let { merge(it, memberView) }
                }
                if (merged != null) result = merged
            }
            val negated = result.get("not")
            if (negated != null && ((negated is ObjectNode && negated.size() == 0) || (negated.isBoolean && negated.asBoolean()))) return null
            return result
        }
    }

    /** A lower or upper bound on a number, and how a description names it ("at least 0", "less than 100"). */
    private data class Bound(val value: BigDecimal, val exclusive: Boolean, val label: String) {
        fun stricterThan(other: Bound, lower: Boolean): Boolean {
            val order = value.compareTo(other.value)
            return (if (lower) order > 0 else order < 0) || (order == 0 && exclusive && !other.exclusive)
        }

        fun admits(number: BigDecimal, lower: Boolean): Boolean {
            val order = number.compareTo(value)
            return (if (lower) order > 0 else order < 0) || (order == 0 && !exclusive)
        }
    }

    private companion object {
        const val DATA = "The data"
        const val MAX_DEPTH = 32
        const val STRING = "string"
        const val NUMBER = "number"
        const val INTEGER = "integer"
        const val BOOLEAN = "boolean"
        const val ARRAY = "array"
        const val OBJECT = "object"
        const val NULL = "null"
        val FINITE_TYPES = setOf(BOOLEAN, NULL)
        val FACTORY: JsonNodeFactory = JsonNodeFactory.instance
        val EMPTY: ObjectNode = FACTORY.objectNode()

        /** Keywords that restrict values in ways this check does not compare. */
        val UNCOMPARED = listOf(
            "\$ref", "\$dynamicRef", "\$recursiveRef", "allOf", "anyOf", "oneOf", "not", "if", "then", "else",
            "dependentRequired", "dependentSchemas", "dependencies", "patternProperties", "propertyNames",
            "prefixItems", "additionalItems", "contains", "minContains", "maxContains", "unevaluatedItems", "unevaluatedProperties",
        )

        /** Keywords judged on a value alone, which hold for every old value when both schemas share them. */
        val SELF_CONTAINED = listOf("pattern", "format", "\$ref", "anyOf", "oneOf", "allOf", "not", "dependentRequired", "propertyNames")

        /** Keywords that change no value's validity, and merge without conflict. */
        val ANNOTATIONS = setOf(
            "title", "description", "default", "examples", "\$comment", "deprecated", "readOnly", "writeOnly",
            "\$id", "\$schema", "\$anchor", "\$defs", "definitions", "contentMediaType", "contentEncoding",
        )

        fun isOpaque(schema: ObjectNode) = UNCOMPARED.any { schema.has(it) } || schema.get("items") is ArrayNode

        fun containsRef(node: JsonNode): Boolean {
            if (node.has("\$ref")) return true
            for (child in node) if (containsRef(child)) return true
            return false
        }

        /**
         * [a] and [b] as one schema, as both apply: their keywords joined, `properties` with no name in
         * both and `required` united. Null when they set the same rule differently.
         */
        fun merge(a: ObjectNode, b: ObjectNode): ObjectNode? {
            val result = a.deepCopy()
            for ((keyword, value) in b.properties()) {
                val existing = result.get(keyword)
                when {
                    existing == null -> result.set(keyword, value.deepCopy())

                    existing == value || keyword in ANNOTATIONS || keyword.startsWith("x-") -> Unit

                    keyword == "properties" && existing is ObjectNode && value is ObjectNode -> {
                        for ((name, schema) in value.properties()) {
                            val mine = existing.get(name)
                            if (mine != null && mine != schema) return null
                            existing.set(name, schema.deepCopy())
                        }
                    }

                    keyword == "required" && existing is ArrayNode && value is ArrayNode -> {
                        for (name in value) if (existing.none { it == name }) existing.add(name)
                    }

                    else -> return null
                }
            }
            return result
        }

        /** [n] without the self-contained keywords it shares with [o]. */
        fun withoutShared(n: ObjectNode, o: ObjectNode): ObjectNode {
            val shared = SELF_CONTAINED.filter { n.has(it) && n.get(it) == o.get(it) }
            return if (shared.isEmpty()) n else n.deepCopy().apply { shared.forEach { remove(it) } }
        }

        /** [types] without null, and a number field stepping by whole numbers as the integer it is. */
        fun baseTypes(schema: ObjectNode, types: Set<String>): Set<String> {
            val base = types - NULL
            val step = schema.get("multipleOf")?.takeIf { it.isNumber }?.decimalValue()
            val wholeSteps = step != null && step.signum() > 0 && step.stripTrailingZeros().scale() <= 0
            return if (NUMBER in base && wholeSteps) base - NUMBER + INTEGER else base
        }

        fun admits(types: Set<String>, kind: String) = types.isEmpty() || kind in types || (kind == NUMBER && INTEGER in types)

        /** True when every value of the types [old] is also of the types [new]: an integer is a number. */
        fun covers(new: Set<String>, old: Set<String>) = old.all { it in new || (it == INTEGER && NUMBER in new) }

        fun valueTypes(value: JsonNode): Set<String> = when {
            value.isString -> setOf(STRING)
            value.isNumber -> if (value.isIntegralNumber || value.decimalValue().stripTrailingZeros().scale() <= 0) setOf(INTEGER, NUMBER) else setOf(NUMBER)
            value.isBoolean -> setOf(BOOLEAN)
            value.isNull -> setOf(NULL)
            value.isArray -> setOf(ARRAY)
            else -> setOf(OBJECT)
        }

        /** Equal as JSON values, numbers by value: `1` and `1.0` alike. */
        fun same(a: JsonNode, b: JsonNode): Boolean = if (a.isNumber && b.isNumber) a.decimalValue().compareTo(b.decimalValue()) == 0 else a == b

        /** The strictest lower (or upper) bound [schema] sets, as a whole number when [integers]. */
        fun bound(schema: ObjectNode, lower: Boolean, integers: Boolean): Bound? {
            val inclusive = schema.get(if (lower) "minimum" else "maximum")?.takeIf { it.isNumber }
            val exclusive = schema.get(if (lower) "exclusiveMinimum" else "exclusiveMaximum")
            val candidates = buildList {
                if (inclusive != null) {
                    // Draft 4 writes an exclusive bound as `minimum` with `exclusiveMinimum: true`.
                    val draft4Exclusive = exclusive?.isBoolean == true && exclusive.asBoolean()
                    add(Bound(inclusive.decimalValue(), draft4Exclusive, "${words(lower, draft4Exclusive)} $inclusive"))
                }
                if (exclusive != null && exclusive.isNumber) add(Bound(exclusive.decimalValue(), true, "${words(lower, true)} $exclusive"))
            }.map { if (integers) it.onWholeNumbers(lower) else it }
            return candidates.reduceOrNull { a, b -> if (b.stricterThan(a, lower)) b else a }
        }

        fun words(lower: Boolean, exclusive: Boolean) = when {
            lower && exclusive -> "more than"
            lower -> "at least"
            exclusive -> "less than"
            else -> "at most"
        }

        /** The same bound as the inclusive whole number it comes to on an integer field, named as written. */
        fun Bound.onWholeNumbers(lower: Boolean): Bound {
            val whole = when {
                lower && exclusive -> value.setScale(0, RoundingMode.FLOOR).add(BigDecimal.ONE)
                lower -> value.setScale(0, RoundingMode.CEILING)
                exclusive -> value.setScale(0, RoundingMode.CEILING).subtract(BigDecimal.ONE)
                else -> value.setScale(0, RoundingMode.FLOOR)
            }
            return copy(value = whole, exclusive = false)
        }

        fun ObjectNode.int(keyword: String): Int? = get(keyword)?.takeIf { it.isNumber }?.asInt()

        /** Reports [keyword] when [new] sets it above [old], or above zero where [old] had none. */
        fun raised(old: ObjectNode, new: ObjectNode, keyword: String, report: (Int) -> Unit) {
            val value = new.int(keyword) ?: return
            if (value > (old.int(keyword) ?: 0)) report(value)
        }

        /** Reports [keyword] when [new] sets it below [old], or where [old] had none. */
        fun lowered(old: ObjectNode, new: ObjectNode, keyword: String, report: (Int) -> Unit) {
            val value = new.int(keyword) ?: return
            val before = old.int(keyword)
            if (before == null || value < before) report(value)
        }

        fun newPattern(old: ObjectNode, new: ObjectNode): String? = new.text("pattern")?.takeIf { it != old.text("pattern") }

        fun newFormat(old: ObjectNode, new: ObjectNode): String? = new.text("format")?.takeIf { it != old.text("format") }

        fun ObjectNode.text(keyword: String): String? = get(keyword)?.takeIf { it.isString }?.asString()

        fun hasDefault(field: JsonNode?) = field is ObjectNode && field.has("default")

        fun required(schema: ObjectNode): Set<String> = (schema.get("required") as? ArrayNode)?.filter { it.isString }?.map { it.asString() }?.toSet().orEmpty()

        fun plural(count: Int, noun: String) = if (count == 1) noun else "${noun}s"

        fun describeTypes(types: Set<String>) = types.sorted().joinToString(" or ")

        /** A value as a description names it: text as it is, anything else as JSON. */
        fun describe(value: JsonNode): String = if (value.isString) value.asString() else value.toString()
    }
}

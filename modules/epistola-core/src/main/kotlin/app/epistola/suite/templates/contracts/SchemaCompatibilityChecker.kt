// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.catalog.protocol.TextFields
import app.epistola.suite.templates.validation.BoundedRegularExpressionFactory
import app.epistola.suite.validation.SchemaKeywords
import org.slf4j.LoggerFactory
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.JsonNodeFactory
import tools.jackson.databind.node.ObjectNode
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URLDecoder
import java.util.IdentityHashMap
import java.util.regex.PatternSyntaxException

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
 * Two schema nodes are compared as a whole, recursively, each pair once: recursion ends there, and
 * [MAX_STEPS] bounds what remains. Local `$ref`s are followed and an `allOf` whose members do not
 * conflict is merged first. A field with few possible values (`enum`, `const`, yes/no, null) has
 * each value judged against the new rules; other fields are compared rule by rule, for the kinds of
 * value the old schema accepted, so a new `minimum` narrows a field only if it took numbers. Bounds
 * are compared as bounds (`exclusiveMinimum: 0` against `minimum: 1`), on whole numbers for an
 * integer field, and a `default` excuses a missing field only where generation fills it in. A rule
 * this check cannot decide — a new or changed `pattern` or `format`, a keyword it does not compare
 * such as `anyOf`, or a definition one refers to — counts as breaking, to be safe, with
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
     *
     * [data]: the schemas are of a letter's data as a whole, which is always an object, so what they
     * say of any other value is no promise. False for a schema a value of any kind may have, a data type.
     */
    fun checkCompatibility(oldSchema: ObjectNode?, newSchema: ObjectNode?, data: Boolean = true): CompatibilityResult {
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
        try {
            Comparison(oldSchema, newSchema, changes).compare(oldSchema, newSchema, At(path = "", subject = if (data) DATA else VALUE, data = data))
        } catch (_: TooComplexException) {
            changes.clear()
            changes += BreakingChange(BreakingChangeType.CONSTRAINT_NARROWED, "", "The schema is too complex to compare, so it may reject data accepted before", certain = false)
        } catch (e: Exception) {
            changes += notCompared(e)
        } catch (e: StackOverflowError) {
            changes += notCompared(e)
        }
        return CompatibilityResult(compatible = changes.isEmpty(), breakingChanges = changes)
    }

    /** A schema the comparison fails on must not keep its catalog from being released: it counts as breaking, to be safe. */
    private fun notCompared(cause: Throwable): BreakingChange {
        log.warn("Schemas could not be compared, counted as breaking exception={} reason=\"{}\"", cause.javaClass.simpleName, cause.message)
        return BreakingChange(BreakingChangeType.CONSTRAINT_NARROWED, "", "The schema could not be compared, so it may reject data accepted before", certain = false)
    }

    /**
     * Where a comparison is: the [path] a change is reported at, the [subject] its description names,
     * and whether generation fills in a missing field's `default` here in the old and the new contract.
     */
    private data class At(
        val path: String,
        val subject: String,
        val oldDefaults: Boolean = true,
        val newDefaults: Boolean = true,
        /** The data as a whole, which is always an object. */
        val data: Boolean = false,
        /** An old schema around this one holds a rule this check does not compare, which may already refuse what a change here does. */
        val uncertain: Boolean = false,
    ) {
        fun field(name: String, oldDefaults: Boolean, newDefaults: Boolean) = At(if (path.isEmpty()) name else "$path.$name", "\"$name\"", oldDefaults, newDefaults, uncertain = uncertain)

        // Generation fills in defaults only along `properties`, not in list items or unnamed fields.
        fun items() = At("$path[]", "each item of $subject", oldDefaults = false, newDefaults = false, uncertain = uncertain)

        fun others() = At(
            path,
            if (subject == DATA) "a field the contract does not name" else "a field of $subject the contract does not name",
            oldDefaults = false,
            newDefaults = false,
            uncertain = uncertain,
        )
    }

    /** Two schemas and all that decides what comparing them finds, but where they are. */
    private data class Compared(val old: JsonNode?, val new: JsonNode?, val oldDefaults: Boolean, val newDefaults: Boolean, val data: Boolean, val uncertain: Boolean)

    /** Ends a comparison that takes more than [MAX_STEPS]. */
    private class TooComplexException : RuntimeException("more than $MAX_STEPS steps", null, false, false)

    /** One comparison: the two contracts' roots, which their `$ref`s point into, and what it found. */
    private class Comparison(
        private val oldRoot: ObjectNode,
        private val newRoot: ObjectNode,
        private val changes: MutableList<BreakingChange>,
    ) {
        private val oldAnchors by lazy { anchors(oldRoot) }
        private val newAnchors by lazy { anchors(newRoot) }

        /** The pairs compared or being compared, and whether anything was found in them. */
        private val compared = HashMap<Compared, Boolean>()
        private var steps = 0

        private fun spend(count: Int) {
            steps += count
            if (steps > MAX_STEPS) throw TooComplexException()
        }

        private fun narrowed(at: At, description: String, certain: Boolean) {
            changes += BreakingChange(BreakingChangeType.CONSTRAINT_NARROWED, at.path, "${at.subject} $description", certain)
        }

        /** No default is filled in through a `$ref`, whatever is around it. An `allOf` that stays leaves the fields beside it their own. */
        private fun direct(node: JsonNode?) = node == null || !node.has("\$ref")

        /**
         * Compares a pair once. One already compared, or a recursive definition being compared, has
         * been reported; what was found in it is reported again where it is used again, until there
         * are [MAX_REPEATED] changes to read.
         */
        fun compare(old: JsonNode?, new: JsonNode?, at: At) {
            val pair = Compared(old, new, at.oldDefaults && direct(old), at.newDefaults && direct(new), at.data, at.uncertain)
            val changed = compared[pair]
            if (changed != null && (!changed || changes.size >= MAX_REPEATED)) return
            spend(1)
            compared[pair] = false
            val before = changes.size
            compareRules(old, new, at)
            compared[pair] = changes.size > before
        }

        private fun compareRules(old: JsonNode?, new: JsonNode?, start: At) {
            var at = start
            val o = view(old, oldRoot) ?: return
            val oldTypes = o.schemaTypes()
            // The data as a whole is an object, so only the object an old schema accepts is promised.
            val oTypes = if (at.data) (oldTypes.ifEmpty { setOf(OBJECT) } intersect setOf(OBJECT)).ifEmpty { return } else oldTypes
            if (at.data && finiteValues(o)?.none { it.isObject } == true) return
            val n = view(new, newRoot) ?: return narrowed(at, "no longer accepts any value", certain = !at.uncertain && !isOpaque(o))
            if (o == n && !containsRef(o)) return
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
                if (value != o.get(keyword) || refersToChanged(value, reference = keyword in REFERENCES)) {
                    narrowed(at, "has a new or changed $keyword, which this check does not compare", certain = false)
                    uncomparedChanged = true
                }
            }

            val finite = finiteValues(o)
            if (finite != null) {
                compareValues(o, n, oTypes, if (at.data) finite.filter { it.isObject } else finite, at, opaque, uncomparedChanged)
                return
            }
            for (keyword in letThrough(o, n)) narrowed(at, "no longer has $keyword, so its other rules may now reject more", certain = false)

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
                compareObjects(o, n, at, opaque, oldDirect = at.oldDefaults && direct(old) && o === old, newDirect = at.newDefaults && direct(new) && n === new)
            }
        }

        /** An old schema with few possible values: each one the new rules refuse is named. */
        private fun compareValues(o: ObjectNode, n: ObjectNode, oTypes: Set<String>, values: List<JsonNode>, at: At, opaque: Boolean, uncomparedChanged: Boolean) {
            // A rule the two share holds for every old value already, and may be one judged only by the validator.
            val judged = withoutShared(n, o) { keyword -> refersToChanged(n.get(keyword), reference = keyword in REFERENCES) }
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
            val atMostOne = (o.count("maxItems") ?: Long.MAX_VALUE) <= 1
            if (n.get("uniqueItems")?.asBoolean() == true && o.get("uniqueItems")?.asBoolean() != true && !atMostOne) {
                narrowed(at, "must now hold unique items", !opaque)
            }
            if (tuple) {
                // Tuple validation, `items` as a list: not compared.
                if (newItems != null && (newItems != oldItems || refersToChanged(newItems))) narrowed(at, "has new or changed items, which this check does not compare", certain = false)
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

            val fewestBefore = maxOf(o.count("minProperties") ?: 0, oldRequired.size.toLong())
            n.count("minProperties")?.let { if (it > fewestBefore) narrowed(at, "must now have at least $it ${plural(it, "field")}", certain) }
            val mostBefore = minOf(o.count("maxProperties") ?: Long.MAX_VALUE, if (closed) oldNames.size.toLong() else Long.MAX_VALUE)
            n.count("maxProperties")?.let { if (it < mostBefore) narrowed(at, "must now have at most $it ${plural(it, "field")}", certain) }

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
                // An old pattern that matches its name promised something about it.
                val patterns = (o.get("patternProperties") as? ObjectNode)?.properties()?.map { (pattern, promised) -> matches(pattern, name) to promised }.orEmpty()
                for ((matched, promised) in patterns) if (matched != false) compare(promised, newField, at.field(name, false, newDirect))
                // Data could hold the field before, but the contract promised something about it
                // only if it said what fields it did not name may hold: neither by name nor by pattern.
                val named = patterns.any { (matched, _) -> matched == true }
                if (!named && oldOthers != null && !(oldOthers.isBoolean && oldOthers.asBoolean())) compare(oldOthers, newField, at.field(name, false, newDirect))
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

        /** Whether [pattern] matches somewhere in [name], read as the validator reads it; null when it cannot be read. Every character it looks at is a step. */
        private fun matches(pattern: String, name: String): Boolean? {
            val regex = try {
                BoundedRegularExpressionFactory.compile(pattern)
            } catch (_: PatternSyntaxException) {
                return null
            }
            return regex.matcher(object : CharSequence by name {
                override fun get(index: Int): Char {
                    spend(1)
                    return name[index]
                }
            }).find()
        }

        /** The values each `enum` lists, as [identity] tells them apart: looked through once for all that are looked up in it. */
        private val listed = IdentityHashMap<ArrayNode, Set<Any>>()

        private fun lists(enum: ArrayNode, value: JsonNode): Boolean = identity(value) in listed.getOrPut(enum) {
            spend(size(enum))
            enum.mapTo(HashSet(), ::identity)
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
            spend(1)
            val types = schema.schemaTypes()
            if (types.isNotEmpty() && valueTypes(value).none { it in types }) return false
            (schema.get("enum") as? ArrayNode)?.let { values -> if (!lists(values, value)) return false }
            schema.get("const")?.let { if (!same(it, value)) return false }
            var undecided = isOpaque(schema)
            fun member(result: Boolean?): Boolean {
                if (result == null) undecided = true
                return result == false
            }
            when {
                value.isString -> {
                    val length = value.asString().let { it.codePointCount(0, it.length) }
                    schema.count("minLength")?.let { if (length < it) return false }
                    schema.count("maxLength")?.let { if (length > it) return false }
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
                    schema.count("minItems")?.let { if (value.size() < it) return false }
                    schema.count("maxItems")?.let { if (value.size() > it) return false }
                    val items = value.toList()
                    if (schema.get("uniqueItems")?.asBoolean() == true && items.distinct().size != items.size) return false
                    when (val itemSchema = schema.get("items")) {
                        null -> Unit
                        is ArrayNode -> undecided = true
                        else -> for (item in items) if (member(accepts(item, view(itemSchema, root), root, depth + 1))) return false
                    }
                }

                value.isObject -> {
                    schema.count("minProperties")?.let { if (value.size() < it) return false }
                    schema.count("maxProperties")?.let { if (value.size() > it) return false }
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

        /** [SchemaCompatibilityChecker.merge], which copies both, paid for by their size. */
        private fun merged(a: ObjectNode, b: ObjectNode): ObjectNode? {
            spend(size(a) + size(b))
            return merge(a, b)
        }

        /**
         * The references that name something else in the new contract than in the old, or reach what
         * does: a keyword this check does not compare may hold one, its own text the same.
         */
        private val changedReferences: Set<String> by lazy {
            val names = references(oldRoot) + references(newRoot)
            val reached = names.associateWith { reference ->
                val old = definition(reference, oldRoot)
                val new = definition(reference, newRoot)
                spend(1 + (old?.let(::size) ?: 0) + (new?.let(::size) ?: 0))
                if (old != new) null else old?.let(::references).orEmpty()
            }
            val changed = names.filterTo(mutableSetOf()) { reached[it] == null }
            do {
                spend(names.size)
                val more = reached.filter { (name, into) -> name !in changed && into != null && into.any { it in changed } }.keys
                changed += more
            } while (more.isNotEmpty())
            changed
        }

        /** Whether [value], what a keyword holds or a [reference] itself, stands for something else in the new contract. */
        private fun refersToChanged(value: JsonNode, reference: Boolean = false): Boolean = if (reference) value.isString && value.asString() in changedReferences else references(value).any { it in changedReferences }

        /** What a local [reference] names in [root], by JSON Pointer or by anchor. Null when nothing is there, or it is not local. */
        private fun definition(reference: String, root: ObjectNode): JsonNode? {
            if (!reference.startsWith("#")) return null
            val fragment = reference.removePrefix("#")
            if (fragment.isNotEmpty() && !fragment.startsWith("/")) return (if (root === oldRoot) oldAnchors else newAnchors)[fragment]
            return root.at(decoded(fragment)).takeUnless { it.isMissingNode }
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
            spend(1)
            var result: ObjectNode = node
            val reference = node.get("\$ref")?.takeIf { it.isString }?.asString()
            var following = seen
            if (reference != null && reference !in seen) {
                definition(reference, root)?.let { target ->
                    following = seen + reference
                    val resolved = view(target, root, following) ?: return null
                    merged(resolved, node.deepCopy().apply { remove("\$ref") })?.let { result = it }
                }
            }
            val allOf = result.get("allOf") as? ArrayNode
            if (allOf != null) {
                var all: ObjectNode? = result.deepCopy().apply { remove("allOf") }
                for (member in allOf) {
                    val memberView = view(member, root, following) ?: return null
                    all = all?.let { merged(it, memberView) }
                }
                if (all != null) result = all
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
        val log = LoggerFactory.getLogger(SchemaCompatibilityChecker::class.java)
        const val DATA = "The data"
        const val VALUE = "The value"
        const val MAX_DEPTH = 32

        /** Steps one comparison may take, a schema read or a keyword copied: far more than any contract written by hand needs. */
        const val MAX_STEPS = 500_000

        /** Changes found before those in a definition compared already are no longer listed at every use of it. */
        const val MAX_REPEATED = 100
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
        val SMALLEST_COUNT: BigDecimal = BigDecimal.valueOf(Long.MIN_VALUE)
        val LARGEST_COUNT: BigDecimal = BigDecimal.valueOf(Long.MAX_VALUE)

        /** Keywords that restrict values in ways this check does not compare. */
        val UNCOMPARED = listOf(
            "\$ref", "\$dynamicRef", "\$recursiveRef", "allOf", "anyOf", "oneOf", "not", "if", "then", "else",
            "dependentRequired", "dependentSchemas", "dependencies", "patternProperties", "propertyNames",
            "prefixItems", "additionalItems", "contains", "minContains", "maxContains", "unevaluatedItems", "unevaluatedProperties",
        )

        /** Keywords whose value names a schema elsewhere. */
        val REFERENCES = setOf("\$ref", "\$dynamicRef", "\$recursiveRef")

        /** Keywords that give a schema a name to refer to it by. */
        val ANCHORS = listOf("\$anchor", "\$dynamicAnchor")

        /** Keywords that apply schemas to the value itself, whose fields and items `unevaluated…` then leaves alone. */
        val IN_PLACE = setOf("allOf", "anyOf", "oneOf", "if", "then", "else", "dependentSchemas") + REFERENCES

        /**
         * The keywords [n] lacks that kept some values of [o] from a rule [n] does have: a field one
         * of them matched was not an additional one, an item not one of the rest.
         */
        fun letThrough(o: ObjectNode, n: ObjectNode): List<String> {
            fun judges(vararg keywords: String) = keywords.any { keyword -> n.get(keyword)?.let { !(it.isBoolean && it.asBoolean()) && !(it is ObjectNode && it.isEmpty) } ?: false }
            return o.propertyNames().filter { keyword ->
                !n.has(keyword) &&
                    when (keyword) {
                        "patternProperties" -> judges("additionalProperties", "unevaluatedProperties")

                        "additionalProperties" -> judges("unevaluatedProperties")

                        "prefixItems" -> judges("items", "unevaluatedItems")

                        "items", "contains" -> judges("unevaluatedItems")

                        // Without it, one item must match.
                        "minContains" -> n.has("contains") && (o.count(keyword) ?: 1) < 1

                        in IN_PLACE -> judges("unevaluatedProperties", "unevaluatedItems")

                        else -> false
                    }
            }
        }

        /** Every reference in [node], at any depth. */
        fun references(node: JsonNode): Set<String> = buildSet {
            fun collect(node: JsonNode) {
                for (keyword in REFERENCES) node.text(keyword)?.let(::add)
                node.forEach(::collect)
            }
            collect(node)
        }

        /** A URI fragment as the text it stands for; as it is when it is not one. */
        fun decoded(fragment: String): String = try {
            URLDecoder.decode(fragment.replace("+", "%2B"), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            fragment
        }

        /** Keywords judged on a value alone, which hold for every old value when both schemas share them. */
        val SELF_CONTAINED = listOf("pattern", "format", "\$ref", "anyOf", "oneOf", "allOf", "not", "dependentRequired", "propertyNames")

        /** Keywords that change no value's validity, and merge without conflict. */
        val ANNOTATIONS = setOf(
            "title", "description", "default", "examples", "\$comment", "deprecated", "readOnly", "writeOnly",
            "\$id", "\$schema", "\$anchor", "\$defs", "definitions", "contentMediaType", "contentEncoding",
        )

        /**
         * What each anchor in [root] names, for a reference such as `#address`; draft 7 and earlier write
         * one as `"$id": "#address"`. Only a schema has one: a default value may hold a member of that name.
         */
        fun anchors(root: ObjectNode): Map<String, JsonNode> = buildMap {
            fun collect(node: JsonNode) {
                for (keyword in ANCHORS) node.text(keyword)?.let { putIfAbsent(it, node) }
                node.text("\$id")?.takeIf { it.startsWith("#") }?.let { putIfAbsent(it.removePrefix("#"), node) }
                if (node !is ObjectNode) return node.forEach(::collect)
                for ((keyword, value) in node.properties()) {
                    when (keyword) {
                        in SchemaKeywords.DATA -> Unit
                        in SchemaKeywords.NAMED_SCHEMAS -> value.forEach(::collect)
                        else -> collect(value)
                    }
                }
            }
            collect(root)
        }

        fun isOpaque(schema: ObjectNode) = UNCOMPARED.any { schema.has(it) } || schema.get("items") is ArrayNode

        fun size(node: JsonNode): Int = 1 + node.sumOf { size(it) }

        fun containsRef(node: JsonNode): Boolean {
            if (REFERENCES.any(node::has)) return true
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

        /** [n] without the self-contained keywords it shares with [o], unless one [refersToChanged]. */
        fun withoutShared(n: ObjectNode, o: ObjectNode, refersToChanged: (String) -> Boolean): ObjectNode {
            val shared = SELF_CONTAINED.filter { n.has(it) && n.get(it) == o.get(it) && !refersToChanged(it) }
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

        /** What makes [value] the [same] as another, to look it up by. */
        fun identity(value: JsonNode): Any = if (value.isNumber) value.decimalValue().stripTrailingZeros() else value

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

        /** A length or number of items a keyword sets; one past what a `Long` holds stands for the largest. */
        fun ObjectNode.count(keyword: String): Long? = get(keyword)?.takeIf { it.isNumber }?.decimalValue()?.coerceIn(SMALLEST_COUNT, LARGEST_COUNT)?.toLong()

        /** Reports [keyword] when [new] sets it above [old], or above zero where [old] had none. */
        fun raised(old: ObjectNode, new: ObjectNode, keyword: String, report: (Long) -> Unit) {
            val value = new.count(keyword) ?: return
            if (value > (old.count(keyword) ?: 0)) report(value)
        }

        /** Reports [keyword] when [new] sets it below [old], or where [old] had none. */
        fun lowered(old: ObjectNode, new: ObjectNode, keyword: String, report: (Long) -> Unit) {
            val value = new.count(keyword) ?: return
            val before = old.count(keyword)
            if (before == null || value < before) report(value)
        }

        fun newPattern(old: ObjectNode, new: ObjectNode): String? = new.text("pattern")?.takeIf { it != old.text("pattern") }

        fun newFormat(old: ObjectNode, new: ObjectNode): String? = new.text("format")?.takeIf { it != old.text("format") }

        fun JsonNode.text(keyword: String): String? = get(keyword)?.takeIf { it.isString }?.asString()

        fun hasDefault(field: JsonNode?) = field is ObjectNode && field.has("default")

        fun required(schema: ObjectNode): Set<String> = (schema.get("required") as? ArrayNode)?.filter { it.isString }?.map { it.asString() }?.toSet().orEmpty()

        fun plural(count: Long, noun: String) = if (count == 1L) noun else "${noun}s"

        fun describeTypes(types: Set<String>) = types.sorted().joinToString(" or ")

        /** A value as a description names it: text as it is, anything else as JSON. */
        fun describe(value: JsonNode): String = if (value.isString) value.asString() else value.toString()
    }
}

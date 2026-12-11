// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation

import app.epistola.generation.expression.DateFormatting
import app.epistola.generation.expression.ExpressionEvaluator
import app.epistola.generation.expression.NumberFormatting

/**
 * What the data contract says of one simple field a placeholder may name: its JSON [type] and
 * [format] (`date`, `date-time`), whether its object [requires][required] it, and its [label]: the
 * property's title, else its name.
 */
data class PlaceholderField(
    val type: String?,
    val format: String?,
    val required: Boolean,
    val label: String,
)

/**
 * The simple fields of a template's data contract, by path (names separated by dots, `[]` for a
 * list's items, as a placeholder writes them): what rendering formats a placeholder's value by.
 */
data class PlaceholderFields(val byPath: Map<String, PlaceholderField>) {
    companion object {
        val NONE: PlaceholderFields = PlaceholderFields(emptyMap())
    }
}

/** What becomes of a placeholder that has no value to print where its field requires one, and of a blank. */
enum class MissingValues {
    /** A preview: a visible marker, `[label]`, in its place. */
    MARK,

    /** A final document: refused ([PlaceholderMissingException]). */
    REFUSE,
}

/** A final document still holds a blank, or a placeholder without a value its field requires. */
class PlaceholderMissingException(message: String) : RuntimeException(message)

/**
 * A placeholder a final document is refused for, in the rich-text value at [at]
 * (`decisions[1].note`): a blank ([path] null), or one naming [path] whose field requires a value the
 * data does not have. [label] is what a person knows it by.
 */
data class UnfilledPlaceholder(val at: String, val path: String?, val label: String)

/**
 * Fills in the placeholders of rich text supplied as data (`richtext-block-v2`, standard texts) before
 * a document is drawn: each `field` node becomes a text node holding its value, in the marks of the
 * node it replaces.
 *
 * A placeholder names a value by its path from the data's root (`case.applicant.name`). Empty brackets
 * step into the item of the list the rich-text value itself is in: in the value at
 * `decisions[1].note`, `decisions[].term` reads `decisions[1].term`. The value is written by its
 * type in the contract and the document's culture: a `date` as `2 October 2026` in English and
 * `2 oktober 2026` in Dutch, a `date-time` with its time, a number with the culture's decimal
 * separator. A placeholder's own `format` pattern wins: `$formatDate`'s tokens for a date,
 * `$formatLocaleNumber`'s picture for a number.
 *
 * Without a value (ADR 0059, "Rendering and missing values"): a placeholder whose field is not
 * required prints nothing; one whose field is required, and a blank (a placeholder without a path),
 * are marked in a preview and refused in a final document ([MissingValues]). The data check refuses a
 * path the contract does not have before a document is drawn, so only a preview meets one, and prints
 * nothing for it.
 *
 * Neither the text nor the data holds an expression (#1564).
 */
object RichTextFields {
    /** The pattern a `date` value is written with when its placeholder names none. */
    const val DATE_PATTERN: String = "d MMMM yyyy"

    /** The pattern a `date-time` value is written with when its placeholder names none. */
    const val DATE_TIME_PATTERN: String = "d MMMM yyyy HH:mm"

    /** The picture a number is written with when its placeholder names none: no grouping, the culture's decimal separator. */
    const val NUMBER_PICTURE: String = "0.##########"

    /** [data] with every placeholder of its rich-text values filled in; [data] itself when it has none. */
    fun fillIn(
        data: Map<String, Any?>,
        fields: PlaceholderFields,
        culture: RenderCulture,
        missing: MissingValues,
    ): Map<String, Any?> {
        @Suppress("UNCHECKED_CAST")
        return Walk(data, fields, culture) { _, _, why, label ->
            when (missing) {
                MissingValues.MARK -> "[$label]"
                MissingValues.REFUSE -> throw PlaceholderMissingException("Rich text in the data cannot be printed: $why ($label)")
            }
        }.fill(data, emptyList()) as Map<String, Any?>
    }

    /**
     * What a final document of [data] would be refused for ([MissingValues.REFUSE]), each with its
     * place, in the order of the data: for telling a person before they submit, by the same rule that
     * refuses the document.
     */
    fun unfilled(data: Map<String, Any?>, fields: PlaceholderFields): List<UnfilledPlaceholder> {
        val found = mutableListOf<UnfilledPlaceholder>()
        Walk(data, fields, RenderCulture.DEFAULT) { position, path, _, label ->
            found += UnfilledPlaceholder(written(position), path, label)
            ""
        }.fill(data, emptyList())
        return found
    }

    /**
     * What a placeholder naming [path] prints for [data], in the rich-text value at [at] (its concrete
     * place, `decisions[1].note`, from which a `[]` in [path] takes its item), as [fillIn] writes it;
     * null when the data has no value there. For showing a person the value before they write.
     */
    fun valueOf(data: Map<String, Any?>, path: String, at: String, fields: PlaceholderFields, culture: RenderCulture): String? {
        val steps = parse(path) ?: return null
        val position = POSITION.findAll(at).map { match -> match.groupValues[1].takeIf { it.isNotEmpty() }?.let { Step.Name(it) } ?: Step.Index(match.groupValues[2].toInt()) }.toList()
        val value = Walk(data, fields, culture) { _, _, _, _ -> "" }.resolve(steps, position) ?: return null
        return write(value, fields.byPath[path], null, culture).takeIf { it.isNotEmpty() }
    }

    /** [missing] is told of a blank and of a required value that is not there, and gives what is printed in its place. */
    private class Walk(
        val root: Map<String, Any?>,
        val fields: PlaceholderFields,
        val culture: RenderCulture,
        val missing: (position: List<Step>, path: String?, why: String, label: String) -> String,
    ) {
        /** [value], at [position] in the data, with its rich-text values' placeholders filled in: the same instance when it has none. */
        fun fill(value: Any?, position: List<Step>): Any? = when {
            isRichTextDoc(value) -> fillDoc(value as Map<*, *>, position)

            value is Map<*, *> -> {
                var changed = false
                val filled = LinkedHashMap<Any?, Any?>(value.size)
                value.forEach { (key, item) ->
                    val result = fill(item, position + Step.Name(key.toString()))
                    if (result !== item) changed = true
                    filled[key] = result
                }
                if (changed) filled else value
            }

            value is List<*> -> {
                var changed = false
                val filled = value.mapIndexed { index, item ->
                    fill(item, position + Step.Index(index)).also { if (it !== item) changed = true }
                }
                if (changed) filled else value
            }

            else -> value
        }

        private fun fillDoc(doc: Map<*, *>, position: List<Step>): Map<*, *> {
            val content = doc["content"] as List<*>
            val filled = fillNodes(content, position)
            return if (filled === content) doc else LinkedHashMap(doc).apply { put("content", filled) }
        }

        /** [nodes] with every placeholder among them, at any depth, replaced by a text node; the same list when there is none. */
        private fun fillNodes(nodes: List<*>, position: List<Step>): List<*> {
            var changed = false
            val filled = mutableListOf<Any?>()
            nodes.forEach { node ->
                val map = node as? Map<*, *>
                when {
                    map?.get("type") == FIELD -> {
                        changed = true
                        val text = text(map["attrs"] as? Map<*, *>, position)
                        if (text.isNotEmpty()) filled += textNode(text, map["marks"])
                    }

                    map?.get("content") is List<*> -> {
                        val children = map["content"] as List<*>
                        val result = fillNodes(children, position)
                        if (result === children) {
                            filled += node
                        } else {
                            changed = true
                            filled += LinkedHashMap(map).apply { put("content", result) }
                        }
                    }

                    else -> filled += node
                }
            }
            return if (changed) filled else nodes
        }

        /** The text a placeholder with [attrs] is replaced by, in the rich-text value at [position]. */
        private fun text(attrs: Map<*, *>?, position: List<Step>): String {
            val label = (attrs?.get("label") as? String)?.takeIf { it.isNotBlank() }
            val path = attrs?.get("path") as? String
            if (path == null) return missing(position, null, "a blank is left", label ?: "…")
            val field = fields.byPath[path]
            val value = parse(path)?.let { resolve(it, position) }
            if (value == null) {
                return if (field?.required == true) missing(position, path, "'$path' has no value", field.label) else ""
            }
            return write(value, field, (attrs["format"] as? String)?.takeIf { it.isNotEmpty() }, culture)
        }

        /**
         * The value [path] names, for the rich-text value at [position]: null when the data has none.
         * A `[]` takes the item of that list [position] is in.
         */
        fun resolve(path: List<PathStep>, position: List<Step>): Any? {
            var current: Any? = root
            val walked = mutableListOf<Step>()
            for (step in path) {
                val concrete = when (step) {
                    is PathStep.Name -> Step.Name(step.name)

                    // The item of this list the value itself is in: its position goes the same way so far, then names it.
                    PathStep.SameItem -> position.takeIf { it.size > walked.size && it.subList(0, walked.size) == walked }
                        ?.get(walked.size) as? Step.Index ?: return null
                }
                current = when (concrete) {
                    is Step.Name -> (current as? Map<*, *>)?.get(concrete.name)
                    is Step.Index -> (current as? List<*>)?.getOrNull(concrete.index)
                } ?: return null
                walked += concrete
            }
            return current
        }
    }

    /** [value] as text: by [pattern] when given, else by [field]'s type, in [culture]. */
    private fun write(value: Any, field: PlaceholderField?, pattern: String?, culture: RenderCulture): String = when (value) {
        is String -> {
            val datePattern = pattern ?: when (field?.format) {
                "date" -> DATE_PATTERN
                "date-time" -> DATE_TIME_PATTERN
                else -> null
            }
            when {
                datePattern != null -> DateFormatting.format(value, datePattern, culture.locale, culture.timeZone)
                field?.type == "number" || field?.type == "integer" -> NumberFormatting.format(value, NUMBER_PICTURE, culture.locale)
                else -> value
            }
        }

        is Number -> NumberFormatting.format(value, pattern ?: NUMBER_PICTURE, culture.locale)

        is Boolean -> ExpressionEvaluator.valueToString(value)

        // An object or a list is no value to print; the data check refuses such a path.
        else -> ""
    }

    /** [position] as a place in the data is written: `decisions[1].note`. */
    private fun written(position: List<Step>): String = buildString {
        position.forEach { step ->
            when (step) {
                is Step.Name -> append(if (isEmpty()) step.name else ".${step.name}")
                is Step.Index -> append("[${step.index}]")
            }
        }
    }

    /** [path] as steps, or null when it is not a plain path into the data (`sys` values are not data). */
    private fun parse(path: String): List<PathStep>? {
        if (path.length > MAX_PATH_LENGTH || !PLAIN_PATH.matches(path) || SYS.containsMatchIn(path)) return null
        return STEP.findAll(path).map { match ->
            val name = match.groupValues[1]
            if (name.isNotEmpty()) PathStep.Name(name) else PathStep.SameItem
        }.toList()
    }

    private fun isRichTextDoc(value: Any?): Boolean = value is Map<*, *> && value["type"] == "doc" && value["content"] is List<*>

    private fun textNode(text: String, marks: Any?): Map<String, Any?> = buildMap {
        put("type", "text")
        put("text", text)
        if (marks is List<*> && marks.isNotEmpty()) put("marks", marks)
    }

    /** A step of a place in the data. */
    private sealed interface Step {
        data class Name(val name: String) : Step

        data class Index(val index: Int) : Step
    }

    /** A step of a placeholder's path, which can also name the item the value is in. */
    private sealed interface PathStep {
        data class Name(val name: String) : PathStep

        data object SameItem : PathStep
    }

    private const val FIELD = "field"

    /** As `richtext-block-v2` has it: names separated by dots, `[]` for the item the value is in. */
    private const val MAX_PATH_LENGTH = 200
    private val PLAIN_PATH = Regex("""[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*|\[])*""")
    private val SYS = Regex("""^sys(\.|\[|$)""")
    private val STEP = Regex("""([A-Za-z_][A-Za-z0-9_]*)|\[]""")
    private val POSITION = Regex("""([A-Za-z_][A-Za-z0-9_]*)|\[(\d+)]""")
}

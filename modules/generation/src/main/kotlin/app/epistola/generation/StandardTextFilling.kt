// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation

import app.epistola.generation.expression.DateFormatting
import app.epistola.generation.expression.ExpressionEvaluator
import app.epistola.generation.expression.JsonataEvaluator
import app.epistola.generation.expression.NumberFormatting
import com.dashjoin.jsonata.Jsonata.jsonata

/**
 * What a text's data type says of one single value a placeholder may name: its JSON [type] and
 * [format] (`date`, `date-time`), whether its object [requires][required] it, and its [label]: the
 * property's title, else its name.
 */
data class PlaceholderField(
    val type: String?,
    val format: String?,
    val required: Boolean,
    val label: String,
)

/** The single values of a text's data type, by path (names separated by dots). */
data class PlaceholderFields(val byPath: Map<String, PlaceholderField>) {
    companion object {
        val NONE: PlaceholderFields = PlaceholderFields(emptyMap())
    }
}

/** Why a placeholder of a text is not filled in. */
enum class MissingReason {
    /** The data has no value for it, where it must have one. */
    VALUE,

    /** It is a blank: a person replaces it with words. */
    BLANK,

    /** A letter marks it, but its text has no placeholder by that id. */
    UNKNOWN,
}

/** One placeholder that is not filled in: its [id] in the text, what a person knows it by, and why. */
data class MissingPlaceholder(val id: String, val label: String, val reason: MissingReason)

/** The blocks of a text, filled in, and what could not be. A document is refused while [missing] is not empty. */
data class FilledText(val blocks: List<Any?>, val missing: List<MissingPlaceholder>)

/** What becomes of a placeholder when a text is filled in. */
enum class FillOutput {
    /**
     * For a screen: each placeholder stays a `field` node, a mark, with its `id`, its `label`, and its
     * `value` as the document would print it. A mark without a value is not filled in.
     */
    MARKED,

    /** For a document: each placeholder becomes text. One that is not filled in becomes `[label]`. */
    PRINTED,
}

/**
 * Fills in a standard text from a letter's data (ADR 0059, rules 1 and 5). It knows nothing of
 * catalogs or templates: it is given a text's content, the object of the text's data type, and what
 * that data type says of its values.
 *
 * A placeholder is a `field` node with an `id`. With a `path` it prints the value there, written by
 * its type and the document's culture, or by its own `format`. With an `expression` it prints what
 * that gives, read against the object. With neither it is a blank.
 *
 * | The placeholder | [FillOutput.MARKED] | [FillOutput.PRINTED] |
 * | --- | --- | --- |
 * | has a value | a mark with the value | the value |
 * | has none, and may be empty | a mark with an empty value | nothing |
 * | has none, and must have one | a mark without a value, [MissingReason.VALUE] | `[label]`, the same |
 * | is a blank | a mark without a value, [MissingReason.BLANK] | `[label]`, the same |
 *
 * A value "may be empty" when its field is not required in the data type; an expression when it says
 * `optional`.
 */
object StandardTextFilling {
    /** The pattern a `date` value is written with when its placeholder names none. */
    const val DATE_PATTERN: String = "d MMMM yyyy"

    /** The pattern a `date-time` value is written with when its placeholder names none. */
    const val DATE_TIME_PATTERN: String = "d MMMM yyyy HH:mm"

    /** The picture a number is written with when its placeholder names none: no grouping, the culture's decimal separator. */
    const val NUMBER_PICTURE: String = "0.##########"

    /** The formats of a value that is text. */
    const val UPPERCASE: String = "uppercase"
    const val LOWERCASE: String = "lowercase"
    const val CAPITALIZED: String = "capitalized"

    /**
     * [text], a text's content as it is, filled in from [source]: the object of the text's data type
     * in the letter's data, null when the text has none or the data lacks it.
     */
    fun fill(
        text: Map<String, Any?>,
        source: Map<String, Any?>?,
        fields: PlaceholderFields,
        culture: RenderCulture,
        output: FillOutput,
    ): FilledText = Filler(null, source, fields, culture, output).fill(text["content"] as? List<*> ?: emptyList<Any?>())

    /**
     * [blocks], a person's version of [text], with each mark in it filled in: a mark names a
     * placeholder of [text] by its id, and what the placeholder is comes from [text] alone.
     */
    fun fillEdited(
        blocks: List<*>,
        text: Map<String, Any?>,
        source: Map<String, Any?>?,
        fields: PlaceholderFields,
        culture: RenderCulture,
        output: FillOutput,
    ): FilledText = Filler(definitions(text), source, fields, culture, output).fill(blocks)

    /** Why [expression] cannot be read as an expression, or null when it can. */
    fun expressionProblem(expression: String): String? = try {
        jsonata(expression.trim())
        null
    } catch (e: Exception) {
        e.message ?: "it is not an expression"
    } catch (_: StackOverflowError) {
        "it is nested too deeply"
    }

    /** The placeholders of [text] by id: the attributes of each `field` node. */
    private fun definitions(text: Map<String, Any?>): Map<String, Map<*, *>> {
        val found = LinkedHashMap<String, Map<*, *>>()

        fun visit(node: Any?) {
            when (node) {
                is List<*> -> node.forEach(::visit)

                is Map<*, *> -> {
                    if (node["type"] == FIELD) {
                        val attrs = node["attrs"] as? Map<*, *>
                        (attrs?.get("id") as? String)?.let { found.putIfAbsent(it, attrs) }
                    }
                    visit(node["content"])
                }
            }
        }
        visit(text["content"])
        return found
    }

    /** [definitions] null: each `field` node says itself what it is, as in a text's own content. */
    private class Filler(
        val definitions: Map<String, Map<*, *>>?,
        val source: Map<String, Any?>?,
        val fields: PlaceholderFields,
        val culture: RenderCulture,
        val output: FillOutput,
    ) {
        private val evaluator: ExpressionEvaluator by lazy { JsonataEvaluator(culture.locale, culture.timeZone) }
        private val missing = mutableListOf<MissingPlaceholder>()

        fun fill(blocks: List<*>): FilledText = FilledText(nodes(blocks), missing)

        private fun nodes(nodes: List<*>): List<Any?> = buildList {
            nodes.forEach { node ->
                val map = node as? Map<*, *>
                when {
                    map?.get("type") == FIELD -> placeholder(map)?.let(::add)
                    map?.get("content") is List<*> -> add(LinkedHashMap(map).apply { put("content", nodes(map["content"] as List<*>)) })
                    else -> add(node)
                }
            }
        }

        /** What stands where [node], a placeholder, stood; null for nothing. */
        private fun placeholder(node: Map<*, *>): Map<String, Any?>? {
            val own = node["attrs"] as? Map<*, *>
            val id = own?.get("id") as? String ?: ""
            val attrs = if (definitions == null) own else definitions[id]
            val result = if (attrs == null) Result.Missing((own?.get("label") as? String)?.takeIf { it.isNotBlank() } ?: id, MissingReason.UNKNOWN) else resolve(attrs)
            if (result is Result.Missing) missing += MissingPlaceholder(id, result.label, result.reason)
            return when (output) {
                FillOutput.MARKED -> buildMap {
                    put("type", FIELD)
                    put(
                        "attrs",
                        buildMap {
                            put("id", id)
                            put("label", labelOf(attrs, own))
                            when (result) {
                                is Result.Value -> put("value", result.text)
                                Result.Nothing -> put("value", "")
                                is Result.Missing -> Unit
                            }
                        },
                    )
                    marks(node)?.let { put("marks", it) }
                }

                FillOutput.PRINTED -> when (result) {
                    is Result.Value -> textNode(result.text, marks(node))
                    Result.Nothing -> null
                    is Result.Missing -> textNode("[${result.label}]", marks(node))
                }
            }
        }

        private fun resolve(attrs: Map<*, *>): Result {
            val path = attrs["path"] as? String
            val expression = attrs["expression"] as? String
            return when {
                path != null -> {
                    val field = fields.byPath[path]
                    val text = valueAt(path)?.let { write(it, field, (attrs["format"] as? String)?.takeIf(String::isNotEmpty)) }.orEmpty()
                    when {
                        text.isNotEmpty() -> Result.Value(text)
                        field?.required == true -> Result.Missing(labelOf(attrs, null), MissingReason.VALUE)
                        else -> Result.Nothing
                    }
                }

                expression != null -> {
                    val text = ExpressionEvaluator.valueToString(evaluator.evaluate(expression, source.orEmpty()))
                    when {
                        text.isNotBlank() -> Result.Value(text)
                        attrs["optional"] == true -> Result.Nothing
                        else -> Result.Missing(labelOf(attrs, null), MissingReason.VALUE)
                    }
                }

                else -> Result.Missing(labelOf(attrs, null), MissingReason.BLANK)
            }
        }

        /** What a person knows the placeholder by: the data type's title for a value, else its own label. */
        private fun labelOf(attrs: Map<*, *>?, own: Map<*, *>?): String {
            val path = attrs?.get("path") as? String
            return path?.let { fields.byPath[it]?.label }
                ?: (attrs?.get("label") as? String)?.takeIf { it.isNotBlank() }
                ?: (own?.get("label") as? String)?.takeIf { it.isNotBlank() }
                ?: path?.substringAfterLast('.')
                ?: (attrs?.get("id") as? String ?: own?.get("id") as? String).orEmpty()
        }

        private fun valueAt(path: String): Any? {
            var current: Any? = source
            for (name in path.split('.')) current = (current as? Map<*, *>)?.get(name) ?: return null
            return current
        }

        /** [value] as text: by [format] when given, else by [field]'s type, in the culture. */
        private fun write(value: Any, field: PlaceholderField?, format: String?): String = when (value) {
            is String -> when {
                field?.format == "date" -> DateFormatting.format(value, format ?: DATE_PATTERN, culture.locale, culture.timeZone)
                field?.format == "date-time" -> DateFormatting.format(value, format ?: DATE_TIME_PATTERN, culture.locale, culture.timeZone)
                field?.type == "number" || field?.type == "integer" -> NumberFormatting.format(value, format ?: NUMBER_PICTURE, culture.locale)
                else -> cased(value, format)
            }

            is Number -> NumberFormatting.format(value, format ?: NUMBER_PICTURE, culture.locale)

            is Boolean -> YES_NO[culture.locale.language]?.let { if (value) it.first else it.second } ?: if (value) "yes" else "no"

            // An object or a list is no single value; saving a text refuses such a path.
            else -> ""
        }

        private fun cased(value: String, format: String?): String = when (format) {
            UPPERCASE -> value.uppercase(culture.locale)
            LOWERCASE -> value.lowercase(culture.locale)
            CAPITALIZED -> value.replaceFirstChar { it.titlecase(culture.locale) }
            else -> value
        }

        private fun marks(node: Map<*, *>): List<*>? = (node["marks"] as? List<*>)?.takeIf { it.isNotEmpty() }

        private fun textNode(text: String, marks: List<*>?): Map<String, Any?> = buildMap {
            put("type", "text")
            put("text", text)
            marks?.let { put("marks", it) }
        }
    }

    private sealed interface Result {
        data class Value(val text: String) : Result

        /** No value, and none is needed. */
        data object Nothing : Result

        data class Missing(val label: String, val reason: MissingReason) : Result
    }

    private const val FIELD = "field"

    /** "Yes" and "no" by language, for a yes/no value; English for a language not listed. */
    private val YES_NO = mapOf(
        "en" to ("yes" to "no"),
        "nl" to ("ja" to "nee"),
        "de" to ("ja" to "nein"),
        "fr" to ("oui" to "non"),
        "es" to ("sí" to "no"),
        "it" to ("sì" to "no"),
    )
}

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
 * A placeholder is a `field` node with an `id` and a label. Its JSONata `expression` is read
 * against the matched object, with explicit optionality and formatting. Without an expression it
 * is a blank.
 *
 * | The placeholder | [FillOutput.MARKED] | [FillOutput.PRINTED] |
 * | --- | --- | --- |
 * | has a value | a mark with the value | the value |
 * | has none, and may be empty | a mark with an empty value | nothing |
 * | has none, and must have one | a mark without a value, [MissingReason.VALUE] | `[label]`, the same |
 * | is a blank | a mark without a value, [MissingReason.BLANK] | `[label]`, the same |
 *
 * Optionality, labels and formatting belong to the placeholder. The data type supplies the
 * subject only; every computed placeholder is evaluated as JSONata.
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

    /** Convert the former unreleased author format on read, without mutating content-addressed storage. */
    @Suppress("UNCHECKED_CAST")
    fun upgradeLegacyContent(content: Map<String, Any?>, fields: PlaceholderFields): Map<String, Any?> {
        fun visit(node: Any?): Any? = when (node) {
            is List<*> -> node.map(::visit)

            is Map<*, *> -> LinkedHashMap(node).apply {
                if (node["type"] == FIELD) (node["attrs"] as? Map<*, *>)?.let { put("attrs", upgradeLegacyDefinition(it, fields)) }
                if (node.containsKey("content")) put("content", visit(node["content"]))
            }

            else -> node
        }
        return visit(content) as Map<String, Any?>
    }

    private fun upgradeLegacyDefinition(attrs: Map<*, *>, fields: PlaceholderFields): Map<*, *> {
        val path = attrs["path"] as? String ?: return attrs
        val field = fields.byPath[path]
        val oldFormat = attrs["format"] as? String
        val type = when {
            oldFormat in setOf(UPPERCASE, LOWERCASE, CAPITALIZED) -> oldFormat
            field?.format == "date" || field?.format == "date-time" -> field.format
            field?.type == "number" || field?.type == "integer" -> "number"
            field?.type == "boolean" -> "boolean"
            else -> null
        }
        return buildMap {
            put("id", attrs["id"])
            put("label", field?.label ?: attrs["label"] ?: path)
            put("expression", path)
            put("optional", field?.required != true)
            if (type != null) {
                put(
                    "format",
                    buildMap {
                        put("type", type)
                        oldFormat?.takeUnless { it in setOf(UPPERCASE, LOWERCASE, CAPITALIZED) }?.let { put("pattern", it) }
                    },
                )
            }
        }
    }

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
            // Compatibility boundary for locally stored, unreleased path-based texts. New authored
            // content is checked against text-content-v1 and cannot contain a path. Both old and
            // new definitions go through the same expression evaluator below.
            val definition = upgradeLegacy(attrs)
            val expression = definition["expression"] as? String
                ?: return Result.Missing(labelOf(definition, null), MissingReason.BLANK)
            val value = evaluator.evaluate(expression, source.orEmpty())
            val text = value?.let { write(it, definition["format"] as? Map<*, *>) }.orEmpty()
            return when {
                text.isNotBlank() -> Result.Value(text)
                definition["optional"] == true -> Result.Nothing
                else -> Result.Missing(labelOf(definition, null), MissingReason.VALUE)
            }
        }

        private fun upgradeLegacy(attrs: Map<*, *>): Map<*, *> = upgradeLegacyDefinition(attrs, fields)

        private fun labelOf(attrs: Map<*, *>?, own: Map<*, *>?): String = (attrs?.let(::upgradeLegacy)?.get("label") as? String)?.takeIf { it.isNotBlank() }
            ?: (own?.get("label") as? String)?.takeIf { it.isNotBlank() }
            ?: (attrs?.get("id") as? String ?: own?.get("id") as? String).orEmpty()

        /** One formatting path for every expression; settings are explicit, never inferred from its source field. */
        private fun write(value: Any, format: Map<*, *>?): String {
            val raw = ExpressionEvaluator.valueToString(value)
            val pattern = format?.get("pattern") as? String
            return when (format?.get("type")) {
                "date" -> DateFormatting.format(raw, pattern ?: DATE_PATTERN, culture.locale, culture.timeZone)
                "date-time" -> DateFormatting.format(raw, pattern ?: DATE_TIME_PATTERN, culture.locale, culture.timeZone)
                "number" -> NumberFormatting.format(value, pattern ?: NUMBER_PICTURE, culture.locale)
                "boolean" -> (value as? Boolean)?.let { yes -> YES_NO[culture.locale.language]?.let { if (yes) it.first else it.second } ?: if (yes) "yes" else "no" } ?: raw
                UPPERCASE -> raw.uppercase(culture.locale)
                LOWERCASE -> raw.lowercase(culture.locale)
                CAPITALIZED -> raw.replaceFirstChar { it.titlecase(culture.locale) }
                else -> raw
            }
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

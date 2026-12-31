// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation

import app.epistola.generation.expression.DateFormatting
import app.epistola.generation.expression.ExpressionEvaluator
import app.epistola.generation.expression.JsonataEvaluator
import app.epistola.generation.expression.NumberFormatting
import com.dashjoin.jsonata.Jsonata.jsonata

/** What a placeholder of a standard text gives, read from the data. */
sealed interface PlaceholderValue {
    /** A value, as the document prints it. */
    data class Found(val text: String) : PlaceholderValue

    /** No value, and the placeholder may be empty: nothing is printed. */
    data object Empty : PlaceholderValue

    /** No value, where the placeholder must have one. */
    data object Missing : PlaceholderValue
}

/**
 * The values of a standard text's placeholders (ADR 0059, rule 4). It knows nothing of catalogs or
 * templates: it is given where a role is in the letter's data, a placeholder's expression and
 * format, and the letter's culture.
 *
 * A role is found by its binding, a JSONata expression read from the object that holds the
 * rich-text field ([role]); a placeholder's expression is read from what the binding found, and its
 * result printed with the placeholder's format ([value]). Every expression that runs here was
 * written in a released text or template: none comes from a letter's data.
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
     * What [binding] finds in [data], read from the object at [parent], the steps to the object that
     * holds the field (`decisions`, `1`), empty for the document's root. `$$` in the binding is the
     * document's data. Null when it finds nothing.
     */
    fun role(binding: String, data: Map<String, Any?>, parent: List<Any>, culture: RenderCulture): Any? {
        val scoped = if (parent.isEmpty()) binding else "${pathOf(parent)}.($binding)"
        return evaluator(culture).evaluate(scoped, data)
    }

    /**
     * What a placeholder gives: [expression] read from [source], the role's object, printed with
     * [format]. A result that prints as nothing is [PlaceholderValue.Empty] when [optional], else
     * [PlaceholderValue.Missing].
     */
    fun value(expression: String, format: Map<*, *>?, optional: Boolean, source: Any?, culture: RenderCulture): PlaceholderValue {
        @Suppress("UNCHECKED_CAST")
        val input = source as? Map<String, Any?> ?: emptyMap()
        val result = if (source == null) null else evaluator(culture).evaluate(expression, input)
        val text = result?.let { write(it, format, culture) }.orEmpty()
        return when {
            text.isNotBlank() -> PlaceholderValue.Found(text)
            optional -> PlaceholderValue.Empty
            else -> PlaceholderValue.Missing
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

    private fun evaluator(culture: RenderCulture): ExpressionEvaluator = JsonataEvaluator(culture.locale, culture.timeZone)

    /** [steps] as a JSONata path: each name between backticks, each list position in brackets. */
    private fun pathOf(steps: List<Any>): String = buildString {
        steps.forEach { step ->
            when (step) {
                is Int -> append('[').append(step).append(']')

                else -> {
                    if (isNotEmpty()) append('.')
                    append('`').append(step.toString().replace("`", "")).append('`')
                }
            }
        }
    }

    /** One formatting path for every placeholder; settings are explicit, never inferred from its source field. */
    private fun write(value: Any, format: Map<*, *>?, culture: RenderCulture): String {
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

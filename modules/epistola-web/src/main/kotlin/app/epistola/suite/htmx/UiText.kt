// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import app.epistola.suite.i18n.EnumLabels
import app.epistola.suite.i18n.ErrorTexts
import app.epistola.suite.i18n.ShownOnScreen
import app.epistola.suite.i18n.Translator
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import java.time.LocalDate
import java.util.Locale

/**
 * Text for a screen, as a key and its arguments rather than a finished string (ADR 0057 §6): a handler
 * puts a [UiText] in the model and the template resolves it in the person's language with
 * `#text.of(…)`.
 *
 * ```kotlin
 * "heading" to UiText("ep.quality.findings.title")
 * "error" to UiText("ep.quality.settings.saved", name)
 * ```
 *
 * The key is a literal where it is used, so the key index can find every use.
 *
 * It cannot be printed by accident: a template that writes `${error}` instead of `#text.of(error)`
 * shows [toString]'s marker, which the Dutch smoke tests fail on.
 */
class UiText private constructor(val key: String, val args: List<Any?>, private val fallback: String?) {
    constructor(key: String, vararg args: Any?) : this(key, args.toList(), null)

    /** This text in [locale]; an argument that is itself a [UiText] is resolved first, and a list of them is resolved and joined with ", ". */
    fun resolve(translator: Translator, locale: Locale): String {
        val resolved = args.map { resolveArg(it, translator, locale) }.toTypedArray()
        // A text with a fallback is the English kept at a throw site: shown when the language has no translation of the key.
        return if (fallback != null) translator.tOrNull(locale, key, *resolved) ?: fallback else translator.t(locale, key, *resolved)
    }

    private fun resolveArg(arg: Any?, translator: Translator, locale: Locale): Any? = when {
        arg is UiText -> arg.resolve(translator, locale)
        arg is UiList -> arg.items.joinToString(arg.separator) { it.resolve(translator, locale) }
        arg is UiDay -> ScreenTime.of(arg.day, TimeFormat.DAY_MONTH, locale)!!.text
        arg === TimedText.AT -> TimedText.MARKER
        arg is List<*> && arg.all { it is UiText } -> arg.joinToString(", ") { (it as UiText).resolve(translator, locale) }
        else -> arg
    }

    override fun equals(other: Any?): Boolean = other is UiText && other.key == key && other.args == args && other.fallback == fallback

    override fun hashCode(): Int = 31 * (31 * key.hashCode() + args.hashCode()) + (fallback?.hashCode() ?: 0)

    override fun toString(): String = "$UNTRANSLATED_OPEN$key$UNTRANSLATED_CLOSE"

    companion object {
        /** [text] as it is, for a value that is data rather than words (a name, a message the domain wrote); say it in a [UiText] argument or alone. */
        fun verbatim(text: String): UiText = UiText("ep.common.verbatim", text)

        /**
         * What the UI shows for [error]: its `ep.error.<code>` translation with its arguments, and the English
         * message where the language has none (the rule of `ErrorTexts`). A generic error is never translated.
         */
        fun error(error: ValidationException): UiText = if (error.code == ValidationCode.GENERIC) {
            verbatim(error.message)
        } else {
            UiText(ErrorTexts.PREFIX + error.code.wire, error.args, error.message)
        }

        /** The text under [key] where the language has one, else [default], the English kept where the text is declared; just [default] when there is no [key]. */
        fun orDefault(key: String?, default: String, vararg args: Any?): UiText = if (key == null) verbatim(default) else UiText(key, args.toList(), default)

        /** The label of an enum constant declared [ShownOnScreen] (`ep.label.<Enum>.<CONSTANT>`). */
        fun label(value: Enum<*>): UiText = UiText(EnumLabels.key(value))

        /** The longer text beside that label (`….explanation`). */
        fun explanation(value: Enum<*>): UiText = UiText(EnumLabels.explanationKey(value))

        /** Names as a sentence reads them: "Letters", "Letters and Invoices", "Letters, Invoices and Memos". */
        fun names(names: List<Any>): UiText = when (names.size) {
            0 -> verbatim("")
            1 -> asText(names.single())
            else -> UiText("ep.common.list-and", names.dropLast(1).map { asText(it) }, asText(names.last()))
        }

        /** [items] one after the other between [separator]s, as an argument of a [UiText]. */
        fun list(items: List<UiText>, separator: String): Any = UiList(items, separator)

        /**
         * [day] as an argument of a [UiText], spelled `d MMM yyyy` in the reader's language (`31 Jan 2027`).
         * A day names no moment, so it reads the same in every time zone (ADR 0058); a moment in a
         * sentence is a [TimedText].
         */
        fun day(day: LocalDate): Any = UiDay(day)

        private fun asText(item: Any): UiText = item as? UiText ?: verbatim(item.toString())

        const val UNTRANSLATED_OPEN = "⟦untranslated:"
        const val UNTRANSLATED_CLOSE = "⟧"
    }
}

/** A day as one argument of a [UiText] ([UiText.day]). */
class UiDay internal constructor(val day: LocalDate) {
    override fun equals(other: Any?): Boolean = other is UiDay && other.day == day

    override fun hashCode(): Int = day.hashCode()
}

/** Texts to be resolved and joined with a separator, as one argument of a [UiText]. */
class UiList internal constructor(val items: List<UiText>, val separator: String) {
    override fun equals(other: Any?): Boolean = other is UiList && other.items == items && other.separator == separator

    override fun hashCode(): Int = 31 * items.hashCode() + separator.hashCode()
}

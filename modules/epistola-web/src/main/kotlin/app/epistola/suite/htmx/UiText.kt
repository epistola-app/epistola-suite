// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import app.epistola.suite.i18n.EnumLabels
import app.epistola.suite.i18n.ShownOnScreen
import app.epistola.suite.i18n.Translator
import java.util.Locale

/**
 * Text for a screen, as a key and its arguments rather than a finished string (ADR 0055 §6): a handler
 * puts a [UiText] in the model and the template resolves it in the person's language with
 * `#text.of(…)`.
 *
 * ```kotlin
 * "pageTitle" to UiText("ep.quality.findings.title")
 * "error" to UiText("ep.quality.settings.saved", name)
 * ```
 *
 * The key is a literal where it is used, so the key index can find every use.
 *
 * It cannot be printed by accident: a template that writes `${error}` instead of `#text.of(error)`
 * shows [toString]'s marker, which the Dutch smoke tests fail on.
 */
class UiText(val key: String, vararg args: Any?) {
    val args: List<Any?> = args.toList()

    /** This text in [locale]; an argument that is itself a [UiText] is resolved first, and a list of them is resolved and joined with ", ". */
    fun resolve(translator: Translator, locale: Locale): String = translator.t(locale, key, *args.map { resolveArg(it, translator, locale) }.toTypedArray())

    private fun resolveArg(arg: Any?, translator: Translator, locale: Locale): Any? = when {
        arg is UiText -> arg.resolve(translator, locale)
        arg is List<*> && arg.all { it is UiText } -> arg.joinToString(", ") { (it as UiText).resolve(translator, locale) }
        else -> arg
    }

    override fun equals(other: Any?): Boolean = other is UiText && other.key == key && other.args == args

    override fun hashCode(): Int = 31 * key.hashCode() + args.hashCode()

    override fun toString(): String = "$UNTRANSLATED_OPEN$key$UNTRANSLATED_CLOSE"

    companion object {
        /** [text] as it is, for a value that is data rather than words (a name, a message the domain wrote); say it in a [UiText] argument or alone. */
        fun verbatim(text: String): UiText = UiText("ep.common.verbatim", text)

        /** The label of an enum constant declared [ShownOnScreen] (`ep.label.<Enum>.<CONSTANT>`). */
        fun label(value: Enum<*>): UiText = UiText(EnumLabels.key(value))

        /** The longer text beside that label (`….explanation`). */
        fun explanation(value: Enum<*>): UiText = UiText(EnumLabels.explanationKey(value))

        /** Names as a sentence reads them: "Letters", "Letters and Invoices", "Letters, Invoices and Memos". */
        fun names(names: List<String>): UiText = when (names.size) {
            0 -> verbatim("")
            1 -> verbatim(names.single())
            else -> UiText("ep.common.list-and", names.dropLast(1).joinToString(", "), names.last())
        }

        const val UNTRANSLATED_OPEN = "⟦untranslated:"
        const val UNTRANSLATED_CLOSE = "⟧"
    }
}

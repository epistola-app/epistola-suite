// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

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

    /** This text in [locale]; an argument that is itself a [UiText] is resolved first (a joined list of names, say). */
    fun resolve(translator: Translator, locale: Locale): String = translator.t(locale, key, *args.map { if (it is UiText) it.resolve(translator, locale) else it }.toTypedArray())

    override fun equals(other: Any?): Boolean = other is UiText && other.key == key && other.args == args

    override fun hashCode(): Int = 31 * key.hashCode() + args.hashCode()

    override fun toString(): String = "$UNTRANSLATED_OPEN$key$UNTRANSLATED_CLOSE"

    companion object {
        const val UNTRANSLATED_OPEN = "⟦untranslated:"
        const val UNTRANSLATED_CLOSE = "⟧"
    }
}

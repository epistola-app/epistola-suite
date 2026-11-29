// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.springframework.stereotype.Component
import java.util.Locale

/**
 * What the UI shows for an error, in the person's language (ADR 0057 §6).
 *
 * An error keeps its English where it is thrown, and is translated by its code: the UI looks up
 * `ep.error.<code>` and formats it with the error's arguments, and shows the English message when
 * there is no translation. An error does not have to be translated before it ships. REST, MCP and
 * logs never come through here and keep the English.
 */
@Component
class ErrorTexts(private val translator: Translator) {
    /**
     * The text of [error] for [locale]. [ValidationCode.GENERIC] is never translated: about eighty
     * sites share it, so the code cannot pick a message.
     */
    fun of(error: ValidationException, locale: Locale): String {
        if (error.code == ValidationCode.GENERIC) return error.message
        return ofCode(error.code.wire, locale, error.message, error.args)
    }

    /** The text for an error code or problem type [code], or [english] when [locale] has none. */
    fun ofCode(code: String, locale: Locale, english: String, args: List<Any?> = emptyList()): String = translator.tOrNull(locale, "$PREFIX$code", *args.toTypedArray()) ?: english

    companion object {
        /** Error translations are keyed `ep.error.<code>`. */
        const val PREFIX = "ep.error."
    }
}

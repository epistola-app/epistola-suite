// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.stereotype.Component
import java.util.Locale

/**
 * Looks text up in the suite's bundles (ADR 0055 §6). Keys are literals where they are used
 * (`t("ep.quality.findings.title")`), so the key index can find every use.
 *
 * Without a request (a background job, a test) the language is the installation's interface default,
 * never the JVM's.
 */
@Component
class Translator(
    private val messageSource: MessageSource,
    private val properties: UiLocaleProperties,
) {
    /** [key] in the current request's language, with [args] as `{0}`, `{1}`, … */
    fun t(key: String, vararg args: Any?): String = t(currentLocale(), key, *args)

    /** [key] in an explicit [locale]: for work done outside a request, or for another audience. */
    fun t(locale: Locale, key: String, vararg args: Any?): String = messageSource.getMessage(key, messageArgs(args), key, locale) ?: key

    /** [key] in [locale], or null when no bundle defines it in that language or in English. */
    fun tOrNull(locale: Locale, key: String, vararg args: Any?): String? {
        val text = messageSource.getMessage(key, messageArgs(args), MISSING, locale)
        return if (text == MISSING || text == key) null else text
    }

    /** [key] in the current request's language, or [default] (the English kept where a text is declared) when [key] is null or undefined. */
    fun tOrDefault(key: String?, default: String, vararg args: Any?): String = key?.let { tOrNull(currentLocale(), it, *args) } ?: default

    /** The label of an enum constant declared [ShownOnScreen] (see [EnumLabels]) in [locale], or null. */
    fun label(locale: Locale, value: Enum<*>): String? = if (EnumLabels.isShown(value)) tOrNull(locale, EnumLabels.key(value)) else null

    /** The longer text beside that label (`….explanation`) in [locale], or null. */
    fun explain(locale: Locale, value: Enum<*>): String? = if (EnumLabels.isShown(value)) tOrNull(locale, EnumLabels.explanationKey(value)) else null

    /** [label] in the current request's language. */
    fun label(value: Enum<*>): String? = label(currentLocale(), value)

    /** [explain] in the current request's language. */
    fun explain(value: Enum<*>): String? = explain(currentLocale(), value)

    /** The language of the current request, or the installation default outside one. */
    fun currentLocale(): Locale = LocaleContextHolder.getLocaleContext()?.locale ?: properties.default

    /** The varargs as `MessageSource` takes them: a null argument is allowed in the array. */
    @Suppress("UNCHECKED_CAST")
    private fun messageArgs(args: Array<out Any?>): Array<Any>? = args as Array<Any>?

    private companion object {
        /** A default no message equals, with nothing `MessageFormat` rewrites. */
        const val MISSING = "\u0000missing"
    }
}

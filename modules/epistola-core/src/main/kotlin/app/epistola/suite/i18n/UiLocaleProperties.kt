// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

import org.springframework.boot.context.properties.ConfigurationProperties
import java.util.Locale

/**
 * The languages the **interface** is offered in (ADR 0057), as opposed to [LocaleProperties], which
 * is the language of generated documents. Values are BCP-47 language tags.
 *
 * ```yaml
 * epistola:
 *   i18n:
 *     ui:
 *       locales: [en, nl]   # what people may choose
 *       default-locale: en  # for anyone who has not chosen and whose browser matches none
 * ```
 *
 * [UiLocaleValidation] refuses a configuration whose [defaultLocale] is not offered, or which
 * offers a language no bundle exists for, at startup.
 */
@ConfigurationProperties(prefix = "epistola.i18n.ui")
data class UiLocaleProperties(
    val locales: List<String> = listOf("en", "nl"),
    val defaultLocale: String = "en",
) {
    /** The offered languages, in configuration order. */
    val offered: List<Locale> get() = locales.map { Locale.forLanguageTag(it) }

    /** [defaultLocale] as a [Locale]. */
    val default: Locale get() = Locale.forLanguageTag(defaultLocale)

    /**
     * The offered language [tag] names (exactly, else by language), or null when it is not offered, so a stale value (a language an
     * operator has since switched off) is never served.
     */
    fun offeredOrNull(tag: String?): Locale? {
        if (tag.isNullOrBlank()) return null
        val wanted = Locale.forLanguageTag(tag)
        // The exact tag first, then the same language: `nl-NL` is served by an offered `nl`.
        return offered.firstOrNull { it.toLanguageTag() == wanted.toLanguageTag() }
            ?: offered.firstOrNull { wanted.language.isNotEmpty() && it.language == wanted.language }
    }
}

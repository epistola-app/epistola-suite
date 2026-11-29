// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

import java.util.Locale

/**
 * Startup check of [UiLocaleProperties] against the bundles on the classpath (ADR 0057 §5): a typo
 * fails loudly instead of offering a language nobody can be served.
 */
object UiLocaleValidation {
    /**
     * @param availableSuffixes the locale suffixes of the bundles found, as in `quality_nl.properties`
     *   (`nl`, `nl_BE`); English is the suffix-less base and needs none.
     * @throws IllegalStateException with a message naming the property and the fix
     */
    fun validate(properties: UiLocaleProperties, availableSuffixes: Set<String>) {
        check(properties.locales.isNotEmpty()) {
            "epistola.i18n.ui.locales is empty: offer at least one interface language, for example [en]."
        }
        properties.locales.forEach { tag ->
            val locale = Locale.forLanguageTag(tag)
            check(locale.language.isNotEmpty() && locale.toLanguageTag() == tag) {
                "epistola.i18n.ui.locales contains '$tag', which is not a BCP-47 language tag such as 'en' or 'nl-BE'."
            }
        }
        check(properties.defaultLocale in properties.locales) {
            "epistola.i18n.ui.default-locale '${properties.defaultLocale}' is not one of epistola.i18n.ui.locales ${properties.locales}."
        }
        properties.locales.filter { it != "en" }.forEach { tag ->
            val candidates = candidateSuffixes(Locale.forLanguageTag(tag))
            check(candidates.any { it in availableSuffixes }) {
                "epistola.i18n.ui.locales offers '$tag' but no i18n/*_${candidates.first()}.properties bundle is on the classpath. " +
                    "Remove it from the property or add the language's bundles."
            }
        }
    }

    /** `nl_BE`, then `nl`: the order Java looks a bundle up in. */
    internal fun candidateSuffixes(locale: Locale): List<String> = buildList {
        if (locale.country.isNotEmpty()) add("${locale.language}_${locale.country}")
        add(locale.language)
    }
}

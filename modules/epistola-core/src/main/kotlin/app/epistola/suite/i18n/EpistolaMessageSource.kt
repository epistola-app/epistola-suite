// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

import org.springframework.context.support.ResourceBundleMessageSource
import org.springframework.core.io.support.PathMatchingResourcePatternResolver

/**
 * The one message source of the suite (ADR 0057 §3). Every module's text is a bundle at
 * `i18n/<bundle>.properties` (English, complete) with `i18n/<bundle>_<tag>.properties` beside it;
 * this finds every `.properties` file directly under `i18n/` on the classpath (all jars) that has no locale suffix and serves them all, so
 * a module on the classpath brings its text and a module left out takes it away.
 *
 * - A key missing in a language falls back to English; a key missing in English shows the key itself.
 * - Every message goes through `java.text.MessageFormat`, with or without arguments, so a literal
 *   apostrophe is written `''` everywhere.
 * - The JVM's default locale is never consulted ([setFallbackToSystemLocale] is false).
 */
class EpistolaMessageSource(
    properties: UiLocaleProperties,
    classLoader: ClassLoader = EpistolaMessageSource::class.java.classLoader,
) : ResourceBundleMessageSource() {

    /** The bundles found, by base name (`quality`, `support-requests`). */
    val bundles: Set<String>

    init {
        val files = PathMatchingResourcePatternResolver(classLoader).getResources("classpath*:i18n/*.properties").mapNotNull { it.filename?.removeSuffix(".properties") }
        val parsed = files.map { splitLocaleSuffix(it) }
        bundles = parsed.map { it.first }.toSortedSet()
        UiLocaleValidation.validate(properties, parsed.mapNotNull { it.second }.toSet())

        setBundleClassLoader(classLoader)
        setBasenames(*bundles.map { "i18n/$it" }.toTypedArray())
        setDefaultEncoding("UTF-8")
        setFallbackToSystemLocale(false)
        setAlwaysUseMessageFormat(true)
        setUseCodeAsDefaultMessage(true)
    }

    internal companion object {
        private val LOCALE_SUFFIX = Regex("^(.+?)_([a-z]{2,3}(?:_[A-Z]{2})?)$")

        /** `quality_nl` is bundle `quality`, suffix `nl`; `quality` has no suffix. Bundle names hold no underscore. */
        fun splitLocaleSuffix(fileBaseName: String): Pair<String, String?> {
            val match = LOCALE_SUFFIX.matchEntire(fileBaseName) ?: return fileBaseName to null
            return match.groupValues[1] to match.groupValues[2]
        }
    }
}

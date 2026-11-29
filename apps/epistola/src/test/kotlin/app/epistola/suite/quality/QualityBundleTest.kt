// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.quality

import app.epistola.suite.i18n.EpistolaMessageSource
import app.epistola.suite.i18n.UiLocaleProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.Locale
import java.util.Properties

/** The real bundles of the app and its modules, as the application loads them. */
@Tag("unit")
class QualityBundleTest {
    private val messages = EpistolaMessageSource(UiLocaleProperties())
    private val en = Locale.forLanguageTag("en")
    private val nl = Locale.forLanguageTag("nl")

    private fun pager(locale: Locale, page: Int, pages: Int, total: Int) = messages.getMessage("ep.quality.list.pager", arrayOf(page, pages, total), locale)

    @Test
    fun `the pager says how many findings, with the plural of each language`() {
        assertThat(pager(en, 1, 3, 42)).isEqualTo("Page 1 of 3 (42 findings)")
        assertThat(pager(en, 1, 2, 1)).isEqualTo("Page 1 of 2 (1 finding)")
        assertThat(pager(nl, 2, 5, 42)).isEqualTo("Pagina 2 van 5 (42 bevindingen)")
        assertThat(pager(nl, 1, 2, 1)).isEqualTo("Pagina 1 van 2 (1 bevinding)")
    }

    @Test
    fun `the apostrophe of the ignore explanation is doubled in the file and single on screen`() {
        assertThat(messages.getMessage("ep.quality.detail.ignore.explanation", null, en)).contains("finding's fingerprint")
        assertThat(messages.getMessage("ep.app.shell.platform-pages", null, nl)).isEqualTo("Platformpagina's")
    }

    @Test
    fun `every bundle has a Dutch entry for every English key`() {
        messages.bundles.forEach { bundle ->
            val english = load("i18n/$bundle.properties")
            val dutch = load("i18n/${bundle}_nl.properties")
            // Errors are translated by code and have no English entry (ADR 0055 section 6).
            assertThat(english.stringPropertyNames().filterNot { it in dutch.stringPropertyNames() })
                .`as`("keys of bundle $bundle without a Dutch entry")
                .isEmpty()
        }
    }

    private fun load(path: String): Properties = Properties().apply {
        checkNotNull(QualityBundleTest::class.java.classLoader.getResourceAsStream(path)) { "no $path" }.reader(Charsets.UTF_8).use { load(it) }
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.htmx.UiText
import app.epistola.suite.i18n.EpistolaMessageSource
import app.epistola.suite.i18n.Translator
import app.epistola.suite.i18n.UiLocaleProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Date
import java.util.Locale

/** The messages of the app's chrome with arguments, as the application loads them: plurals, joined names, numbers and dates, the way back. */
@Tag("unit")
class AppBundleTest {
    private val english = UiLocaleProperties()
    private val dutch = UiLocaleProperties(defaultLocale = "nl")
    private val en = Translator(EpistolaMessageSource(english), english)
    private val nl = Translator(EpistolaMessageSource(dutch), dutch)

    @Test
    fun `names are joined as a sentence reads them, in each language`() {
        assertThat(UiText.names(listOf("Letters")).resolve(en, Locale.ENGLISH)).isEqualTo("Letters")
        assertThat(UiText.names(listOf("Letters", "Invoices")).resolve(en, Locale.ENGLISH)).isEqualTo("Letters and Invoices")
        assertThat(UiText.names(listOf("A", "B", "C")).resolve(en, Locale.ENGLISH)).isEqualTo("A, B and C")
        assertThat(UiText.names(listOf("A", "B", "C")).resolve(nl, Locale.forLanguageTag("nl"))).isEqualTo("A, B en C")
    }

    @Test
    fun `the generation readiness notice has its plural and its names`() {
        assertThat(en.t("ep.app.home.notice.idle", "Test", 1)).isEqualTo("Test uses no catalog yet, so documents requested there fail.")
        assertThat(en.t("ep.app.home.notice.idle", "Test and Production", 2)).isEqualTo("Test and Production use no catalog yet, so documents requested there fail.")
        assertThat(nl.t("ep.app.home.notice.idle", "Test en Production", 2)).isEqualTo("Test en Production gebruiken nog geen catalog, dus documenten die daar worden aangevraagd mislukken.")
        assertThat(en.t("ep.app.home.notice.upgrading", "Letters", 1)).contains("publish Letters and deploy it").contains("\"Published in 1.x\"")
        assertThat(en.t("ep.app.home.notice.upgrading", "A and B", 2)).contains("deploy them")
        assertThat(nl.t("ep.app.home.notice.upgrading", "Letters", 1)).contains("publiceer Letters en rol die uit")
    }

    @Test
    fun `counts say one or many, in each language`() {
        assertThat(en.t("ep.app.home.notice.withdrawn", 1)).isEqualTo("A catalog release you are using has been withdrawn")
        assertThat(en.t("ep.app.home.notice.withdrawn", 3)).isEqualTo("3 catalog releases you are using have been withdrawn")
        assertThat(nl.t("ep.app.home.notice.withdrawn", 3)).isEqualTo("3 catalog releases die je gebruikt zijn ingetrokken")
        assertThat(en.t("ep.app.home.not-published", 1)).isEqualTo("· 1 change not published yet")
        assertThat(en.t("ep.app.home.not-published", 2)).isEqualTo("· 2 changes not published yet")
        assertThat(nl.t("ep.app.home.not-published", 2)).isEqualTo("· 2 wijzigingen nog niet gepubliceerd")
        assertThat(en.t("ep.app.home.behind", 1, "1.4.1")).isEqualTo("v1.4.1 not in it yet")
        assertThat(en.t("ep.app.home.behind", 2, "1.4.1")).isEqualTo("2 published releases not in it yet")
        assertThat(nl.t("ep.app.home.behind", 1, "1.4.1")).isEqualTo("v1.4.1 zit er nog niet in")
    }

    @Test
    fun `the way back names the catalog and the parallel work, in the language it is shown in`() {
        assertThat(WorkspaceBuilder.backLabel("Letters", null).resolve(en, Locale.ENGLISH)).isEqualTo("Back to the Letters catalog")
        assertThat(WorkspaceBuilder.backLabel("Letters", "Redesign").resolve(en, Locale.ENGLISH)).isEqualTo("Back to the Letters catalog, Redesign")
        assertThat(WorkspaceBuilder.backLabel("Epistola Demo Catalog", null).resolve(en, Locale.ENGLISH)).isEqualTo("Back to Epistola Demo Catalog")
        assertThat(WorkspaceBuilder.backLabel("Letters", "Redesign").resolve(nl, Locale.forLanguageTag("nl"))).isEqualTo("Terug naar de Letters catalog, Redesign")
        assertThat(nl.t(Locale.forLanguageTag("nl"), "ep.app.workspace.based-on", "1.2.0")).isEqualTo("Gebaseerd op v1.2.0")
    }

    @Test
    fun `numbers and dates in a message are written the way each language writes them`() {
        val dutchLocale = Locale.forLanguageTag("nl")
        assertThat(en.t(Locale.ENGLISH, "ep.app.usage.many", 12345, "today")).startsWith("12,345 documents")
        assertThat(nl.t(dutchLocale, "ep.app.usage.many", 12345, "vandaag")).startsWith("12.345 documenten")

        // Noon UTC, as the support badge passes a date, so the day holds in any server zone.
        val firstOfAugust = Date.from(Instant.parse("2026-08-01T12:00:00Z"))
        assertThat(en.t(Locale.ENGLISH, "ep.version-check.badge.until", firstOfAugust)).isEqualTo("Supported until 1 Aug 2026")
        assertThat(nl.t(dutchLocale, "ep.version-check.badge.until", firstOfAugust)).isEqualTo("Ondersteund tot 1 aug 2026")
    }
}

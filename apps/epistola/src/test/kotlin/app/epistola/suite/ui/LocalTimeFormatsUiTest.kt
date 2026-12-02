// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.htmx.ScreenTime
import app.epistola.suite.htmx.TimeFormat
import app.epistola.suite.mediator.execute
import app.epistola.suite.testing.TestNamespaces
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Locale

/**
 * The server and `local-time.js` write every [TimeFormat] the same way (ADR 0058): the server's text
 * in UTC is what the script writes in a browser in UTC, so a time reads alike before and after the
 * script, in each interface language and for every month name. The two are separate code, Kotlin
 * patterns against `Intl`; this holds them together.
 */
class LocalTimeFormatsUiTest : BasePlaywrightTest() {

    @Test
    fun `the script writes every format as the server does, in each language`() {
        val tenantKey = TenantKey.of("local-time-formats-${System.nanoTime()}")
        withMediator { TestNamespaces.createTenant(tenantKey, "Local Time Formats UI Test").execute() }
        gotoAndReady("/tenants/${tenantKey.value}/environments")

        // One instant in every month, with a single-digit day and every clock field set.
        val instants = (1..12).map { Instant.parse("2026-%02d-03T09:05:07.042Z".format(it)) }
        val cases = TimeFormat.entries.flatMap { format -> LANGUAGES.flatMap { lang -> instants.map { Triple(format, lang, it) } } }

        @Suppress("UNCHECKED_CAST")
        val written = page.evaluate(
            "cases => cases.map(c => window.epistolaLocalTime.format(c[0], new Date(c[1]), c[2]))",
            cases.map { (format, lang, at) -> listOf(format.code, ScreenTime.isoOf(at), lang) },
        ) as List<String>

        val expected = cases.map { (format, lang, at) -> ScreenTime.of(at, format, Locale.forLanguageTag(lang))!!.text.removeSuffix(" ${ScreenTime.UTC_LABEL}") }
        val differing = cases.indices.filter { written[it] != expected[it] }
            .map { "${cases[it].first.code} ${cases[it].second} ${cases[it].third}: server '${expected[it]}', script '${written[it]}'" }
        assertThat(differing).`as`("formats the script writes differently from the server").isEmpty()
    }

    private companion object {
        val LANGUAGES = listOf("en", "nl")
    }
}

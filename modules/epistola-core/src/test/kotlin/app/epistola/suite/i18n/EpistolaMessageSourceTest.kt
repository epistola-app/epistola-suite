// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

@Tag("unit")
class EpistolaMessageSourceTest {
    @TempDir
    lateinit var dir: Path

    private fun bundle(file: String, vararg lines: String) {
        val i18n = dir.resolve("i18n").also { Files.createDirectories(it) }
        Files.writeString(i18n.resolve(file), lines.joinToString("\n"), Charsets.UTF_8)
    }

    private fun source(properties: UiLocaleProperties = UiLocaleProperties()): EpistolaMessageSource {
        // No parent: only the bundles written here are on this class loader.
        val loader = URLClassLoader(arrayOf(dir.toUri().toURL()), null)
        return EpistolaMessageSource(properties, loader)
    }

    private val nl = Locale.forLanguageTag("nl")
    private val en = Locale.forLanguageTag("en")

    @Test
    fun `finds every bundle without a locale suffix, whatever module it comes from`() {
        bundle("quality.properties", "ep.quality.title=Findings")
        bundle("quality_nl.properties", "ep.quality.title=Bevindingen")
        bundle("support-requests.properties", "ep.support-requests.title=Requests")
        bundle("support-requests_nl.properties", "ep.support-requests.title=Verzoeken")

        val messages = source()

        assertThat(messages.bundles).containsExactly("quality", "support-requests")
        assertThat(messages.getMessage("ep.quality.title", null, nl)).isEqualTo("Bevindingen")
        assertThat(messages.getMessage("ep.support-requests.title", null, nl)).isEqualTo("Verzoeken")
        assertThat(messages.getMessage("ep.quality.title", null, en)).isEqualTo("Findings")
    }

    @Test
    fun `a key missing in Dutch falls back to English`() {
        bundle("quality.properties", "ep.quality.title=Findings", "ep.quality.only=English only")
        bundle("quality_nl.properties", "ep.quality.title=Bevindingen")

        assertThat(source().getMessage("ep.quality.only", null, nl)).isEqualTo("English only")
    }

    @Test
    fun `the JVM default locale is never consulted`() {
        bundle("quality.properties", "ep.quality.title=Findings")
        bundle("quality_nl.properties", "ep.quality.title=Bevindingen")
        val before = Locale.getDefault()
        try {
            Locale.setDefault(nl)
            assertThat(source().getMessage("ep.quality.title", null, en)).isEqualTo("Findings")
            assertThat(source().getMessage("ep.quality.title", null, Locale.forLanguageTag("fr"))).isEqualTo("Findings")
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `a key missing in English shows the key itself`() {
        bundle("quality.properties", "ep.quality.title=Findings")
        bundle("quality_nl.properties", "ep.quality.title=Bevindingen")

        assertThat(source().getMessage("ep.quality.nowhere", null, nl)).isEqualTo("ep.quality.nowhere")
    }

    @Test
    fun `an apostrophe is written doubled in every message, with or without arguments`() {
        bundle("quality.properties", "ep.q.plain=Don''t", "ep.q.args=Don''t {0}")
        bundle("quality_nl.properties", "ep.q.plain=Foto''s", "ep.q.args=Pagina''s {0}")

        val messages = source()
        assertThat(messages.getMessage("ep.q.plain", null, en)).isEqualTo("Don't")
        assertThat(messages.getMessage("ep.q.args", arrayOf("x"), en)).isEqualTo("Don't x")
        assertThat(messages.getMessage("ep.q.plain", null, nl)).isEqualTo("Foto's")
        assertThat(messages.getMessage("ep.q.args", arrayOf("x"), nl)).isEqualTo("Pagina's x")
    }

    @Test
    fun `choice formats a plural in both languages`() {
        bundle("quality.properties", "ep.q.n={0,choice,0#No findings|1#1 finding|1<{0} findings}")
        bundle("quality_nl.properties", "ep.q.n={0,choice,0#Geen bevindingen|1#1 bevinding|1<{0} bevindingen}")

        val messages = source()
        assertThat(messages.getMessage("ep.q.n", arrayOf(0), en)).isEqualTo("No findings")
        assertThat(messages.getMessage("ep.q.n", arrayOf(1), en)).isEqualTo("1 finding")
        assertThat(messages.getMessage("ep.q.n", arrayOf(7), en)).isEqualTo("7 findings")
        assertThat(messages.getMessage("ep.q.n", arrayOf(1), nl)).isEqualTo("1 bevinding")
        assertThat(messages.getMessage("ep.q.n", arrayOf(7), nl)).isEqualTo("7 bevindingen")
    }

    @Test
    fun `Dutch text is read as UTF-8`() {
        bundle("quality.properties", "ep.q.t=Cafe")
        bundle("quality_nl.properties", "ep.q.t=Café – één")

        assertThat(source().getMessage("ep.q.t", null, nl)).isEqualTo("Café – één")
    }

    @Test
    fun `an offered language without a bundle stops the source from being built`() {
        bundle("quality.properties", "ep.q.t=x")

        assertThatThrownBy { source() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("offers 'nl'")
    }

    @Test
    fun `the locale suffix is split from the bundle name`() {
        assertThat(EpistolaMessageSource.splitLocaleSuffix("quality")).isEqualTo("quality" to null)
        assertThat(EpistolaMessageSource.splitLocaleSuffix("quality_nl")).isEqualTo("quality" to "nl")
        assertThat(EpistolaMessageSource.splitLocaleSuffix("support-requests_nl_BE")).isEqualTo("support-requests" to "nl_BE")
        assertThat(EpistolaMessageSource.splitLocaleSuffix("support-requests")).isEqualTo("support-requests" to null)
    }

    @Test
    fun `the Translator reads the key in a locale, tells a missing key apart, and defaults outside a request`() {
        bundle("quality.properties", "ep.q.t=Hello {0}")
        bundle("quality_nl.properties", "ep.q.t=Hallo {0}")
        val translator = Translator(source(), UiLocaleProperties(defaultLocale = "nl"))

        assertThat(translator.t(nl, "ep.q.t", "Sam")).isEqualTo("Hallo Sam")
        assertThat(translator.t(en, "ep.q.t", "Sam")).isEqualTo("Hello Sam")
        assertThat(translator.tOrNull(nl, "ep.q.t", "Sam")).isEqualTo("Hallo Sam")
        assertThat(translator.tOrNull(nl, "ep.q.none")).isNull()
        assertThat(translator.t(nl, "ep.q.none")).isEqualTo("ep.q.none")
        // No request: the installation's interface default, not the JVM's.
        assertThat(translator.t("ep.q.t", "Sam")).isEqualTo("Hallo Sam")
    }
}

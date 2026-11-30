// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import app.epistola.suite.i18n.UiLocaleProperties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import java.util.Locale

@Tag("unit")
class UiLocaleResolverTest {
    private val resolver = UiLocaleResolver(UiLocaleProperties(locales = listOf("en", "nl"), defaultLocale = "en"))
    private val nl = Locale.forLanguageTag("nl")

    private fun request(acceptLanguage: String? = null, session: String? = null, explicit: Locale? = null) = MockHttpServletRequest().apply {
        if (acceptLanguage != null) addHeader("Accept-Language", acceptLanguage)
        if (session != null) this.session.setAttribute(UiLocaleResolver.SESSION_ATTRIBUTE, session)
        if (explicit != null) setAttribute(UiLocaleResolver.EXPLICIT_ATTRIBUTE, explicit)
    }

    @Test
    fun `with nothing to go on it is the default locale, not the JVM's`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(nl)
            assertThat(resolver.resolveLocale(request()).toLanguageTag()).isEqualTo("en")
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `the default locale of the installation is what a browser without a match gets`() {
        val dutchInstallation = UiLocaleResolver(UiLocaleProperties(locales = listOf("en", "nl"), defaultLocale = "nl"))
        assertThat(dutchInstallation.resolveLocale(request()).toLanguageTag()).isEqualTo("nl")
        assertThat(dutchInstallation.resolveLocale(request(acceptLanguage = "fr-FR,fr;q=0.9")).toLanguageTag()).isEqualTo("nl")
    }

    @Test
    fun `Accept-Language is matched against the offered languages in the browser's order`() {
        assertThat(resolver.resolveLocale(request(acceptLanguage = "nl-NL,nl;q=0.9,en;q=0.8")).toLanguageTag()).isEqualTo("nl")
        assertThat(resolver.resolveLocale(request(acceptLanguage = "fr;q=0.9,nl;q=0.8,en;q=0.7")).toLanguageTag()).isEqualTo("nl")
        assertThat(resolver.resolveLocale(request(acceptLanguage = "en-GB,nl;q=0.5")).toLanguageTag()).isEqualTo("en")
    }

    @Test
    fun `a malformed Accept-Language is ignored`() {
        assertThat(resolver.resolveLocale(request(acceptLanguage = ";;;q=")).toLanguageTag()).isEqualTo("en")
    }

    @Test
    fun `the session wins over the browser`() {
        assertThat(resolver.resolveLocale(request(acceptLanguage = "en", session = "nl")).toLanguageTag()).isEqualTo("nl")
    }

    @Test
    fun `an explicit locale wins over the session and the browser`() {
        assertThat(resolver.resolveLocale(request(acceptLanguage = "en", session = "en", explicit = nl)).toLanguageTag()).isEqualTo("nl")
    }

    @Test
    fun `only offered languages are ever returned`() {
        val englishOnly = UiLocaleResolver(UiLocaleProperties(locales = listOf("en"), defaultLocale = "en"))
        assertThat(englishOnly.resolveLocale(request(acceptLanguage = "nl")).toLanguageTag()).isEqualTo("en")
        assertThat(englishOnly.resolveLocale(request(explicit = nl)).toLanguageTag()).isEqualTo("en")
    }

    @Test
    fun `a session value that is no longer offered is skipped for the next source`() {
        val englishOnly = UiLocaleResolver(UiLocaleProperties(locales = listOf("en"), defaultLocale = "en"))
        assertThat(englishOnly.resolveLocale(request(session = "nl")).toLanguageTag()).isEqualTo("en")
        // ... and the next source still applies: the browser's match among what IS offered.
        assertThat(resolver.resolveLocale(request(acceptLanguage = "nl", session = "fr")).toLanguageTag()).isEqualTo("nl")
    }

    @Test
    fun `setLocale writes a plain language tag to the session`() {
        val request = request()
        resolver.setLocale(request, null, nl)

        assertThat(request.session.getAttribute(UiLocaleResolver.SESSION_ATTRIBUTE)).isEqualTo("nl")
        assertThat(resolver.resolveLocale(request).toLanguageTag()).isEqualTo("nl")
    }

    @Test
    fun `setLocale refuses a language that is not offered and null forgets the choice`() {
        val request = request(session = "nl")
        assertThatThrownBy { resolver.setLocale(request, null, Locale.forLanguageTag("fr")) }.isInstanceOf(IllegalArgumentException::class.java)

        resolver.setLocale(request, null, null)
        assertThat(request.session.getAttribute(UiLocaleResolver.SESSION_ATTRIBUTE)).isNull()
    }

    @Test
    fun `a regional tag from the explicit locale or the session is served by the offered language`() {
        assertThat(resolver.resolveLocale(request(explicit = Locale.forLanguageTag("nl-NL"))).toLanguageTag()).isEqualTo("nl")
        assertThat(resolver.resolveLocale(request(session = "nl-NL")).toLanguageTag()).isEqualTo("nl")
        assertThat(resolver.resolveLocale(request(session = "en-US", acceptLanguage = "nl")).toLanguageTag()).isEqualTo("en")
        assertThat(resolver.resolveLocale(request(session = "de", acceptLanguage = "nl")).toLanguageTag()).`as`("not offered: the next source").isEqualTo("nl")
    }
}

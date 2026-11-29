// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

@Tag("unit")
class UiLocaleValidationTest {
    @Test
    fun `the defaults are valid when a Dutch bundle exists`() {
        assertThatCode { UiLocaleValidation.validate(UiLocaleProperties(), setOf("nl")) }.doesNotThrowAnyException()
    }

    @Test
    fun `English needs no bundle of its own`() {
        assertThatCode { UiLocaleValidation.validate(UiLocaleProperties(locales = listOf("en"), defaultLocale = "en"), emptySet()) }
            .doesNotThrowAnyException()
    }

    @Test
    fun `a default locale that is not offered is refused`() {
        assertThatThrownBy { UiLocaleValidation.validate(UiLocaleProperties(locales = listOf("en"), defaultLocale = "nl"), setOf("nl")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("default-locale 'nl'")
            .hasMessageContaining("not one of")
    }

    @Test
    fun `an offered language without a bundle is refused`() {
        assertThatThrownBy { UiLocaleValidation.validate(UiLocaleProperties(locales = listOf("en", "fr")), setOf("nl")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("offers 'fr'")
            .hasMessageContaining("_fr.properties")
    }

    @Test
    fun `a regional tag finds its language bundle`() {
        assertThatCode { UiLocaleValidation.validate(UiLocaleProperties(locales = listOf("en", "nl-BE"), defaultLocale = "en"), setOf("nl")) }
            .doesNotThrowAnyException()
        assertThatCode { UiLocaleValidation.validate(UiLocaleProperties(locales = listOf("en", "nl-BE"), defaultLocale = "en"), setOf("nl_BE")) }
            .doesNotThrowAnyException()
    }

    @Test
    fun `an empty list and a malformed tag are refused`() {
        assertThatThrownBy { UiLocaleValidation.validate(UiLocaleProperties(locales = emptyList()), emptySet()) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("is empty")
        assertThatThrownBy { UiLocaleValidation.validate(UiLocaleProperties(locales = listOf("en", "nl_NL"), defaultLocale = "en"), setOf("nl")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("not a BCP-47")
    }

    @Test
    fun `offeredOrNull skips what is not offered`() {
        val properties = UiLocaleProperties(locales = listOf("en", "nl"))
        assertThat(properties.offeredOrNull("nl")?.toLanguageTag()).isEqualTo("nl")
        assertThat(properties.offeredOrNull("fr")).isNull()
        assertThat(properties.offeredOrNull("")).isNull()
        assertThat(properties.offeredOrNull(null)).isNull()
    }
}

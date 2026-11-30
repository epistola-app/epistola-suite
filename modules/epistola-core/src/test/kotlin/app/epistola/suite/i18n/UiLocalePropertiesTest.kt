// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/** Which offered language a tag names: exact first, then the same language. */
@Tag("unit")
class UiLocalePropertiesTest {
    private val properties = UiLocaleProperties()

    @Test
    fun `a regional tag is served by the offered language`() {
        assertThat(properties.offeredOrNull("nl-NL")?.toLanguageTag()).isEqualTo("nl")
        assertThat(properties.offeredOrNull("en-US")?.toLanguageTag()).isEqualTo("en")
        assertThat(properties.offeredOrNull("nl")?.toLanguageTag()).isEqualTo("nl")
    }

    @Test
    fun `a language that is not offered, or no language, is not served`() {
        assertThat(properties.offeredOrNull("de")).isNull()
        assertThat(properties.offeredOrNull("de-AT")).isNull()
        assertThat(properties.offeredOrNull(null)).isNull()
        assertThat(properties.offeredOrNull("")).isNull()
    }

    @Test
    fun `an exact tag wins over the same language`() {
        val both = UiLocaleProperties(locales = listOf("en", "nl", "nl-BE"), defaultLocale = "en")
        assertThat(both.offeredOrNull("nl-BE")?.toLanguageTag()).isEqualTo("nl-BE")
        assertThat(both.offeredOrNull("nl-NL")?.toLanguageTag()).isEqualTo("nl")
    }
}

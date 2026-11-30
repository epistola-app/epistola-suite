// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import app.epistola.suite.validation.validateResourceKey
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.Locale

/** The real `core` bundle: the coded errors it translates, and what the helper does without one. */
@Tag("unit")
class ErrorTextsTest {
    private val properties = UiLocaleProperties()
    private val texts = ErrorTexts(Translator(EpistolaMessageSource(properties), properties))
    private val nl = Locale.forLanguageTag("nl")
    private val en = Locale.forLanguageTag("en")

    @Test
    fun `a coded error with a Dutch translation is shown in Dutch with its arguments`() {
        val error = ValidationException(
            field = "key",
            message = "Theme ID 'admin' is reserved and cannot be used",
            code = ValidationCode.KEY_RESERVED,
            args = listOf("Theme", "admin"),
        )

        assertThat(texts.of(error, nl)).isEqualTo("De ID 'admin' is gereserveerd en kan niet worden gebruikt voor een Theme.")
    }

    @Test
    fun `a coded error is English in English, since English comes from the throw site`() {
        val error = ValidationException("key", "Theme ID 'admin' is reserved and cannot be used", ValidationCode.KEY_RESERVED, listOf("Theme", "admin"))

        assertThat(texts.of(error, en)).isEqualTo("Theme ID 'admin' is reserved and cannot be used")
    }

    @Test
    fun `a coded error without a translation shows its English message in Dutch`() {
        val error = ValidationException("x", "Data example is required", ValidationCode.DATA_EXAMPLE_REQUIRED)

        assertThat(texts.of(error, nl)).isEqualTo("Data example is required")
    }

    @Test
    fun `GENERIC is never translated, even when a key exists for its wire value`() {
        val error = ValidationException("name", "Give the work a name", ValidationCode.GENERIC, listOf("ignored"))

        assertThat(texts.of(error, nl)).isEqualTo("Give the work a name")
        assertThat(texts.ofCode("VALIDATION_ERROR", nl, "english")).isEqualTo("english")
    }

    @Test
    fun `validateResourceKey carries the arguments a translation needs and keeps the English message`() {
        val thrown = runCatching { validateResourceKey("Theme", ThemeKey.of("admin")) }.exceptionOrNull() as ValidationException

        assertThat(thrown.code).isEqualTo(ValidationCode.KEY_RESERVED)
        assertThat(thrown.args).containsExactly("Theme", "admin")
        assertThat(thrown.message).isEqualTo("Theme ID 'admin' is reserved and cannot be used")
        assertThat(texts.of(thrown, nl)).contains("gereserveerd")
    }

    @Test
    fun `the format refusal is translated with the limits`() {
        val error = ValidationException("key", "Theme ID must be 3 to 50 characters", ValidationCode.KEY_FORMAT_INVALID, listOf("Theme", 3, 50))

        assertThat(texts.of(error, nl)).startsWith("De ID van een Theme moet 3 tot 50 tekens lang zijn")
    }

    @Test
    fun `a code without arguments is looked up as ep error dot code`() {
        assertThat(texts.ofCode("KEY_RESERVED", nl, "english", listOf("Theme", "admin"))).contains("gereserveerd")
        assertThat(texts.ofCode("NO_SUCH_CODE", nl, "english")).isEqualTo("english")
    }
}

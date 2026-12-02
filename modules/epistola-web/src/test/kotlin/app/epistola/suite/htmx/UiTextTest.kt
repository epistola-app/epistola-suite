// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import app.epistola.suite.i18n.ShownOnScreen
import app.epistola.suite.i18n.Translator
import app.epistola.suite.i18n.UiLocaleProperties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.context.support.StaticMessageSource
import java.util.Locale

@Tag("unit")
class UiTextTest {
    private val nl = Locale.forLanguageTag("nl")
    private val en = Locale.forLanguageTag("en")
    private val messages = StaticMessageSource().apply {
        setUseCodeAsDefaultMessage(true)
        addMessage("ep.test.hello", en, "Hello {0}")
        addMessage("ep.test.hello", nl, "Hallo {0}")
        addMessage("ep.common.verbatim", en, "{0}")
        addMessage("ep.label.Shown.IN_PROGRESS", nl, "Bezig")
    }
    private val translator = Translator(messages, UiLocaleProperties())

    @ShownOnScreen
    private enum class Shown { IN_PROGRESS, DONE }

    private enum class Undeclared { IN_PROGRESS }

    @Test
    fun `a UiText printed by accident is an unmistakable marker`() {
        assertThat(UiText("ep.quality.title").toString()).isEqualTo("⟦untranslated:ep.quality.title⟧")
        assertThat("${UiText("ep.x", 1)}").contains("untranslated:ep.x")
    }

    @Test
    fun `a UiText carries its key and arguments and compares by them`() {
        val text = UiText("ep.test.hello", "Sam", 3)
        assertThat(text.key).isEqualTo("ep.test.hello")
        assertThat(text.args).containsExactly("Sam", 3)
        assertThat(text).isEqualTo(UiText("ep.test.hello", "Sam", 3)).isNotEqualTo(UiText("ep.test.hello", "Kim", 3))
    }

    @Test
    fun `#text of resolves a UiText in the rendering locale`() {
        assertThat(TextExpressions(translator, nl).of(UiText("ep.test.hello", "Sam"))).isEqualTo("Hallo Sam")
        assertThat(TextExpressions(translator, en).of(UiText("ep.test.hello", "Sam"))).isEqualTo("Hello Sam")
        assertThat(TextExpressions(translator, nl).of(null)).isEmpty()
    }

    @Test
    fun `#text of refuses anything that is not a UiText`() {
        assertThatThrownBy { TextExpressions(translator, nl).of("plain string") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `#text of refuses a text with a time in it, which shows only through the timed fragment`() {
        val usage = UiText("ep.test.hello", TimedText.AT)
        assertThatThrownBy { TextExpressions(translator, en).of(usage) }.hasMessageContaining("TimedText")
        assertThatThrownBy { TextExpressions(translator, en).of(UiText("ep.test.hello", usage)) }.hasMessageContaining("TimedText")
        assertThatThrownBy { TextExpressions(translator, en).of(TimedText(usage, null)) }.hasMessageContaining("timed")
        // The fragment resolves the sentence with the marker in it, to split there.
        assertThat(TextExpressions(translator, en).sentence(TimedText(usage, null))).isEqualTo("Hello ${TimedText.MARKER}")
        // A person's own text that happens to hold the character is no marker.
        assertThat(TextExpressions(translator, en).of(UiText("ep.test.hello", "a ⁂ b"))).isEqualTo("Hello a ⁂ b")
        assertThat(TextExpressions(translator, en).of(UiText("ep.test.hello", "⁂"))).isEqualTo("Hello ⁂")
        assertThat(TextExpressions(translator, en).of(UiText.verbatim("⁂"))).isEqualTo("⁂")
    }

    @Test
    fun `a day in a sentence is spelled in the reader's language, the same in every zone`() {
        val until = UiText("ep.test.hello", UiText.day(java.time.LocalDate.of(2027, 3, 1)))
        assertThat(TextExpressions(translator, en).of(until)).isEqualTo("Hello 1 Mar 2027")
        assertThat(TextExpressions(translator, nl).of(until)).isEqualTo("Hallo 1 mrt 2027")
    }

    @Test
    fun `#labels of uses the declared label, and falls back to the generated English`() {
        // Declared, with a Dutch label.
        assertThat(LocalizedLabels(translator, nl).of(Shown.IN_PROGRESS)).isEqualTo("Bezig")
        // Declared, no label in the language: generated English, never the constant.
        assertThat(LocalizedLabels(translator, nl).of(Shown.DONE)).isEqualTo("Done")
        // No label in English either (the label lives in the Dutch bundle here): generated English.
        assertThat(LocalizedLabels(translator, en).of(Shown.IN_PROGRESS)).isEqualTo("In progress")
        // Not declared: labels are not looked up, even where one exists.
        messages.addMessage("ep.label.Undeclared.IN_PROGRESS", nl, "Zou niet moeten")
        assertThat(LocalizedLabels(translator, nl).of(Undeclared.IN_PROGRESS)).isEqualTo("In progress")
        // A code that is not an enum reads as it always did.
        assertThat(LocalizedLabels(translator, nl).of("CONTENT_VIEWER")).isEqualTo("Content viewer")
        assertThat(LocalizedLabels(translator, nl).of(null)).isEmpty()
    }

    @Test
    fun `the language switch names each language in itself and is hidden when there is no choice`() {
        val both = LanguageExpressions(UiLocaleProperties(locales = listOf("en", "nl")), nl)
        assertThat(both.hasChoice()).isTrue()
        assertThat(both.offered()).containsExactly(LanguageChoice("en", "English", false), LanguageChoice("nl", "Nederlands", true))

        assertThat(LanguageExpressions(UiLocaleProperties(locales = listOf("en"), defaultLocale = "en"), en).hasChoice()).isFalse()
    }
}

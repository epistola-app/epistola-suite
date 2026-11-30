// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import app.epistola.suite.i18n.Translator
import app.epistola.suite.i18n.UiLocaleProperties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.context.support.StaticMessageSource
import org.thymeleaf.context.Context
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import org.thymeleaf.templateresolver.StringTemplateResolver
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/** `ep:time` and `ep:time-title` as a page renders them (ADR 0058). */
class TimeDialectTest {
    private val translator = Translator(
        StaticMessageSource().apply { addMessage("ep.test.used", Locale.ENGLISH, "{0} documents, last on {1}") },
        UiLocaleProperties(),
    )

    private val engine = SpringTemplateEngine().apply {
        addDialect(TimeDialect())
        addDialect(TextDialect(translator, UiLocaleProperties()))
        // The shared fragments from the classpath, and the template under test as a string.
        addTemplateResolver(
            ClassLoaderTemplateResolver().apply {
                prefix = "templates/"
                suffix = ".html"
                templateMode = TemplateMode.HTML
                characterEncoding = "UTF-8"
                order = 1
                checkExistence = true
            },
        )
        addTemplateResolver(
            StringTemplateResolver().apply {
                templateMode = TemplateMode.HTML
                order = 2
            },
        )
    }

    private val at = Instant.parse("2026-11-30T12:05:07Z")

    private fun render(template: String, vararg model: Pair<String, Any?>, locale: Locale = Locale.ENGLISH): String = engine.process(template, Context(locale, model.toMap()))

    @Test
    fun `ep time writes the UTC text and the instant the script rewrites`() {
        assertThat(render("""<span ep:time="${'$'}{at}">x</span>""", "at" to at))
            .isEqualTo("""<span data-local-time="2026-11-30T12:05:07Z">2026-11-30 12:05 UTC</span>""")
    }

    @Test
    fun `a format other than the default travels to the script, and its attribute does not reach the page`() {
        assertThat(render("""<span ep:time="${'$'}{at}" ep:time-format="day-month">x</span>""", "at" to at, locale = Locale.forLanguageTag("nl")))
            .isEqualTo("""<span data-local-time="2026-11-30T12:05:07Z" data-local-time-format="day-month">30 nov 2026 UTC</span>""")
    }

    @Test
    fun `ep time-title writes the tooltip and keeps the element's own text`() {
        assertThat(render("""<span ep:time-title="${'$'}{at}" ep:time-format="datetime-seconds">node-1</span>""", "at" to at))
            .isEqualTo("""<span title="2026-11-30 12:05:07 UTC" data-local-time-title="2026-11-30T12:05:07Z" data-local-time-format="datetime-seconds">node-1</span>""")
    }

    @Test
    fun `a day is written as it is, with nothing for the script`() {
        assertThat(render("""<td ep:time="${'$'}{day}" ep:time-format="month-name">x</td>""", "day" to LocalDate.of(2026, 11, 1)))
            .isEqualTo("""<td>November 2026</td>""")
    }

    @Test
    fun `no time leaves the element empty, and an unknown format fails the page`() {
        assertThat(render("""<span ep:time="${'$'}{at}">x</span>""", "at" to null)).isEqualTo("<span></span>")
        assertThat(render("""<span ep:time-title="${'$'}{at}">n</span>""", "at" to null)).isEqualTo("<span>n</span>")
        assertThatThrownBy { render("""<span ep:time="${'$'}{at}" ep:time-format="fancy">x</span>""", "at" to at) }.hasStackTraceContaining("Unknown time format")
    }

    @Test
    fun `a template mistake fails the page with a message that names it`() {
        // One format for two attributes cannot serve both.
        assertThatThrownBy { render("""<span ep:time="${'$'}{at}" ep:time-title="${'$'}{at}">x</span>""", "at" to at) }
            .hasStackTraceContaining("ep:time and ep:time-title")
        // A day has no clock to write.
        assertThatThrownBy { render("""<td ep:time="${'$'}{day}">x</td>""", "day" to LocalDate.of(2026, 11, 1)) }
            .hasStackTraceContaining("LocalDate").hasStackTraceContaining("date, day-month, month, month-name")
    }

    @Test
    fun `a time is written only for an element that is shown`() {
        assertThat(render("""<div><span th:if="${'$'}{false}" ep:time="${'$'}{at}">x</span></div>""", "at" to "not evaluated")).isEqualTo("<div></div>")
    }

    @Test
    fun `a time inside a sentence is cut out as an element, in any word order`() {
        // The sentence as #{key(${#text.timeMarker})} resolves it; ⁂ stands for the marker here.
        fun sentence(text: String) = render("""<p th:insert="~{epistola-web/time :: in-sentence(${'$'}{s}, ${'$'}{at}, 'date')}"></p>""", "s" to text.replace("⁂", TimedText.MARKER), "at" to at)

        assertThat(sentence("Set up on ⁂."))
            .isEqualTo("""<p>Set up on <span data-local-time="2026-11-30T12:05:07Z" data-local-time-format="date">2026-11-30 UTC</span>.</p>""")
        assertThat(sentence("Op ⁂ ingesteld"))
            .isEqualTo("""<p>Op <span data-local-time="2026-11-30T12:05:07Z" data-local-time-format="date">2026-11-30 UTC</span> ingesteld</p>""")
        assertThat(sentence("⁂ & more")).endsWith("""</span> &amp; more</p>""")
        // A sentence that names no time is written whole, with no empty time in it.
        assertThat(sentence("Not sent yet: waits to be activated.")).isEqualTo("<p>Not sent yet: waits to be activated.</p>")
    }

    @Test
    fun `a sentence a handler built is written with its time, on the marker the Kotlin side names`() {
        fun timed(t: TimedText?) = render("""<p th:insert="~{epistola-web/time :: timed(${'$'}{t}, 'date')}"></p>""", "t" to t)

        assertThat(timed(TimedText(UiText("ep.test.used", 3, TimedText.AT), at)))
            .isEqualTo("""<p>3 documents, last on <span data-local-time="2026-11-30T12:05:07Z" data-local-time-format="date">2026-11-30 UTC</span></p>""")
        assertThat(timed(null)).isEqualTo("<p></p>")
        // A name holding the character people can type stays whole; the time goes where the marker is.
        assertThat(timed(TimedText(UiText("ep.test.used", "A⁂B", TimedText.AT), at)))
            .startsWith("<p>A⁂B documents, last on <span data-local-time=")
    }
}

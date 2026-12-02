// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import app.epistola.suite.i18n.Translator
import app.epistola.suite.i18n.UiLocaleProperties
import org.springframework.stereotype.Component
import org.thymeleaf.context.IExpressionContext
import org.thymeleaf.dialect.AbstractDialect
import org.thymeleaf.dialect.IExpressionObjectDialect
import org.thymeleaf.expression.IExpressionObjectFactory
import java.util.Locale

/**
 * `#text` in a template (ADR 0057): `#text.of(error)` turns a handler's [UiText] into text in the
 * rendering request's language.
 */
class TextExpressions(private val translator: Translator, private val locale: Locale) {
    /**
     * [text] in this request's language; nothing for null. Anything but a [UiText] is a bug in the handler,
     * and so is a text with a time in it ([TimedText]), which would show its marker here.
     */
    fun of(text: Any?): String = when (text) {
        null -> ""

        is UiText -> {
            require(!text.carriesTimeMarker()) { "${text.key} has a time in it: put it in a TimedText and write it with epistola-web/time :: timed(…)" }
            text.resolve(translator, locale)
        }

        is TimedText -> throw IllegalArgumentException("A TimedText (${text.text.key}) is written with epistola-web/time :: timed(…), not #text.of")

        else -> throw IllegalArgumentException("#text.of expects a UiText, got ${text::class.simpleName}")
    }

    /** Where the time goes in a sentence a template resolves for `epistola-web/time :: in-sentence`: `#{key(${#text.timeMarker})}`. */
    val timeMarker: String = TimedText.MARKER

    /** The sentence of [timed] in this request's language, the marker still in it: for `epistola-web/time :: timed` alone. */
    fun sentence(timed: TimedText?): String = timed?.text?.resolve(translator, locale).orEmpty()

    /** [texts] one after the other in this request's language, between [separator]s. */
    fun list(texts: Collection<Any?>, separator: String): String = texts.joinToString(separator) { of(it) }
}

/** One language the switch offers: [name] is the language in itself ("Nederlands"), [current] the one showing. */
data class LanguageChoice(val tag: String, val name: String, val current: Boolean)

/**
 * `#languages` in a template (ADR 0057 §5): the interface languages the installation offers, for the
 * language switch. Each language is named in itself through `Locale.getDisplayName`, without keys.
 */
class LanguageExpressions(private val properties: UiLocaleProperties, private val locale: Locale) {
    /** Every offered language, the one showing marked. */
    fun offered(): List<LanguageChoice> = properties.offered.map {
        LanguageChoice(it.toLanguageTag(), it.getDisplayName(it).replaceFirstChar { c -> c.uppercase(it) }, it.toLanguageTag() == locale.toLanguageTag())
    }

    /** Whether there is anything to choose between: the switch is hidden when only one language is offered. */
    fun hasChoice(): Boolean = properties.locales.size > 1
}

/** Registers `#text` and `#languages` in every template, bound to the rendering request's locale. */
@Component
class TextDialect(
    private val translator: Translator,
    private val properties: UiLocaleProperties,
) : AbstractDialect("epistola-text"),
    IExpressionObjectDialect {
    override fun getExpressionObjectFactory(): IExpressionObjectFactory = object : IExpressionObjectFactory {
        override fun getAllExpressionObjectNames(): Set<String> = setOf("text", "languages")

        override fun buildObject(context: IExpressionContext, expressionObjectName: String): Any? = when (expressionObjectName) {
            "text" -> TextExpressions(translator, context.locale)
            "languages" -> LanguageExpressions(properties, context.locale)
            else -> null
        }

        // Bound to the locale of the request being rendered.
        override fun isCacheable(expressionObjectName: String): Boolean = false
    }
}

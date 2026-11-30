// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import org.springframework.stereotype.Component
import org.thymeleaf.context.ITemplateContext
import org.thymeleaf.dialect.AbstractProcessorDialect
import org.thymeleaf.engine.AttributeName
import org.thymeleaf.model.IProcessableElementTag
import org.thymeleaf.processor.IProcessor
import org.thymeleaf.processor.element.AbstractAttributeTagProcessor
import org.thymeleaf.processor.element.IElementTagStructureHandler
import org.thymeleaf.standard.expression.StandardExpressions
import org.thymeleaf.templatemode.TemplateMode
import org.unbescape.html.HtmlEscape

/**
 * `ep:time` and `ep:time-title` (ADR 0058): a time on screen, written in UTC with its label and
 * marked for `local-time.js`, which rewrites it in the reader's time zone and language.
 *
 * ```html
 * <span ep:time="${release.publishedAt}">2026-11-30 12:05</span>
 * <span ep:time="${node.joinedAt}" ep:time-format="datetime-seconds">…</span>
 * <span ep:time-title="${node.lastSeenAt}" th:text="${node.name}">node-1</span>
 * ```
 *
 * `ep:time-format` names a [TimeFormat] (`datetime` when absent), as it is or as an expression a
 * fragment passes on, and serves both. A value that names
 * no instant, a `LocalDate`, is written as it is and left alone by the script.
 */
@Component
class TimeDialect : AbstractProcessorDialect("epistola-time", PREFIX, PRECEDENCE) {
    override fun getProcessors(dialectPrefix: String): Set<IProcessor> = setOf(TimeTextProcessor(dialectPrefix), TimeTitleProcessor(dialectPrefix))

    companion object {
        const val PREFIX = "ep"

        /** After `th:if` and `th:each` (1000s), so a time is only written for an element that is shown. */
        const val PRECEDENCE = 1500
    }
}

/** The attributes, after the prefix, that write a time as the text and as the tooltip. */
private const val TEXT_NAME = "time"
private const val TITLE_NAME = "time-title"

/** The attribute, after the prefix, that names a [TimeFormat]. */
private const val FORMAT_NAME = "time-format"

/** The attribute `local-time.js` reads the instant from. */
private const val INSTANT_ATTRIBUTE = "data-local-time"

/** The format the script writes the instant in; absent for the default. */
private const val FORMAT_ATTRIBUTE = "data-local-time-format"

/** The instant of a tooltip the script rewrites. */
private const val TITLE_ATTRIBUTE = "data-local-time-title"

private abstract class TimeProcessor(private val prefix: String, name: String) : AbstractAttributeTagProcessor(TemplateMode.HTML, prefix, null, false, name, true, TimeDialect.PRECEDENCE, true) {

    protected fun shown(context: ITemplateContext, tag: IProcessableElementTag, expression: String, structureHandler: IElementTagStructureHandler): Pair<ShownTime?, TimeFormat> {
        // Both would read the one ep:time-format, and the script the one data-local-time-format.
        require(!(tag.hasAttribute(prefix, TEXT_NAME) && tag.hasAttribute(prefix, TITLE_NAME))) {
            "ep:time and ep:time-title on one element share one ep:time-format: put the tooltip on an element around the time"
        }
        val format = tag.getAttributeValue(prefix, FORMAT_NAME)?.let { TimeFormat.of(formatCode(context, it)) } ?: TimeFormat.DATETIME
        // Whichever processor runs first takes the format away, so it never reaches the page.
        structureHandler.removeAttribute(prefix, FORMAT_NAME)
        val value = StandardExpressions.getExpressionParser(context.configuration).parseExpression(context, expression).execute(context)
        return ScreenTime.of(value, format, context.locale) to format
    }

    /** A format named as it is (`day-month`), or by an expression a fragment passes on (`${format}`). */
    private fun formatCode(context: ITemplateContext, raw: String): String = if (raw.startsWith("$") || raw.startsWith("'")) {
        StandardExpressions.getExpressionParser(context.configuration).parseExpression(context, raw).execute(context)?.toString() ?: TimeFormat.DATETIME.code
    } else {
        raw
    }

    protected fun IElementTagStructureHandler.attribute(name: String, value: String) = setAttribute(name, HtmlEscape.escapeHtml4Xml(value))
}

/** `ep:time`: the element's text is the time. */
private class TimeTextProcessor(prefix: String) : TimeProcessor(prefix, TEXT_NAME) {
    override fun doProcess(context: ITemplateContext, tag: IProcessableElementTag, attributeName: AttributeName, attributeValue: String, structureHandler: IElementTagStructureHandler) {
        val (time, format) = shown(context, tag, attributeValue, structureHandler)
        if (time == null) {
            structureHandler.setBody("", false)
            return
        }
        time.instant?.let {
            structureHandler.attribute(INSTANT_ATTRIBUTE, it)
            if (format != TimeFormat.DATETIME) structureHandler.attribute(FORMAT_ATTRIBUTE, format.code)
        }
        structureHandler.setBody(HtmlEscape.escapeHtml4Xml(time.text), false)
    }
}

/** `ep:time-title`: the element's tooltip is the time. */
private class TimeTitleProcessor(prefix: String) : TimeProcessor(prefix, TITLE_NAME) {
    override fun doProcess(context: ITemplateContext, tag: IProcessableElementTag, attributeName: AttributeName, attributeValue: String, structureHandler: IElementTagStructureHandler) {
        val (time, format) = shown(context, tag, attributeValue, structureHandler)
        if (time == null) return
        structureHandler.attribute("title", time.text)
        time.instant?.let {
            structureHandler.attribute(TITLE_ATTRIBUTE, it)
            if (format != TimeFormat.DATETIME) structureHandler.attribute(FORMAT_ATTRIBUTE, format.code)
        }
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import app.epistola.suite.i18n.ShownOnScreen
import app.epistola.suite.i18n.Translator
import org.springframework.stereotype.Component
import org.thymeleaf.context.IExpressionContext
import org.thymeleaf.dialect.AbstractDialect
import org.thymeleaf.dialect.IExpressionObjectDialect
import org.thymeleaf.expression.IExpressionObjectFactory
import java.util.Locale

/**
 * Words for codes on screen. `#labels.of(status)` turns an enum constant or a code like
 * `IN_PROGRESS` into "In progress", so a page never shows a constant's name.
 */
object Labels {
    fun of(value: Any?): String {
        val code = when (value) {
            null -> return ""
            is Enum<*> -> value.name
            else -> value.toString()
        }
        return code.replace('_', ' ').replace('-', ' ').lowercase().replaceFirstChar { it.uppercase() }
    }
}

/**
 * `#labels` as a template sees it, for one request's [locale] (ADR 0055).
 *
 * `of(status)` looks up `ep.label.<EnumSimpleName>.<CONSTANT>` for an enum declared
 * [@ShownOnScreen][ShownOnScreen], and falls back to the generated English of [Labels.of] when the
 * language has no label, so a screen never shows a constant. Codes that are not enum constants, and
 * enums not declared, read as they always did.
 */
class LocalizedLabels(private val translator: Translator, private val locale: Locale) {
    fun of(value: Any?): String {
        if (value is Enum<*>) {
            val type = if (value.javaClass.isEnum) value.javaClass else value.javaClass.superclass
            if (type.isAnnotationPresent(ShownOnScreen::class.java)) {
                translator.tOrNull(locale, labelKey(type.simpleName, value.name))?.let { return it }
            }
        }
        return Labels.of(value)
    }

    /**
     * The longer text beside a declared enum constant's label (`ep.label.<Enum>.<CONSTANT>.explanation`),
     * for a tooltip or a hint; empty when the language has none.
     */
    fun explain(value: Any?): String {
        if (value !is Enum<*>) return ""
        val type = if (value.javaClass.isEnum) value.javaClass else value.javaClass.superclass
        if (!type.isAnnotationPresent(ShownOnScreen::class.java)) return ""
        return translator.tOrNull(locale, labelKey(type.simpleName, value.name) + EXPLANATION) ?: ""
    }

    companion object {
        private const val EXPLANATION = ".explanation"

        /** The key of an enum constant's label: `ep.label.<EnumSimpleName>.<CONSTANT>`. */
        fun labelKey(enumSimpleName: String, constant: String): String = "ep.label.$enumSimpleName.$constant"
    }
}

/** Registers `#labels` in every template, bound to the rendering request's locale. */
@Component
class LabelsDialect(private val translator: Translator) :
    AbstractDialect("epistola-labels"),
    IExpressionObjectDialect {
    override fun getExpressionObjectFactory(): IExpressionObjectFactory = object : IExpressionObjectFactory {
        override fun getAllExpressionObjectNames(): Set<String> = setOf("labels")

        override fun buildObject(context: IExpressionContext, expressionObjectName: String): Any? = if (expressionObjectName == "labels") LocalizedLabels(translator, context.locale) else null

        override fun isCacheable(expressionObjectName: String): Boolean = false
    }
}

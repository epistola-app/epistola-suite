// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.generation.expression.CompositeExpressionEvaluator
import app.epistola.generation.marking.DataFault
import app.epistola.generation.marking.DataPointers
import app.epistola.generation.marking.DataTracer
import app.epistola.generation.marking.Traced
import app.epistola.generation.marking.TracedScope
import app.epistola.template.model.ExpressionLanguage
import com.itextpdf.kernel.colors.Color
import com.itextpdf.kernel.colors.DeviceRgb
import com.itextpdf.kernel.font.PdfFont
import com.itextpdf.layout.borders.Border
import com.itextpdf.layout.borders.DashedBorder
import com.itextpdf.layout.borders.DottedBorder
import com.itextpdf.layout.borders.SolidBorder
import com.itextpdf.layout.element.Div
import com.itextpdf.layout.element.IBlockElement
import com.itextpdf.layout.element.IElement
import com.itextpdf.layout.element.Image
import com.itextpdf.layout.element.Paragraph
import com.itextpdf.layout.element.Text
import com.itextpdf.layout.properties.BorderRadius
import com.itextpdf.layout.properties.Property
import com.itextpdf.layout.properties.UnitValue

/**
 * How a kind of marking looks: a soft highlight, with little else, so the document stays readable. The
 * kinds do not differ by color alone, for a black-and-white print and a color-blind reader: missing and
 * invalid data say so in words, an invalid value has a solid line under it, and what only depends on
 * data a dotted one.
 */
internal enum class MarkStyle(val background: DeviceRgb, val color: DeviceRgb, val meaning: String) {
    MISSING(DeviceRgb(253, 228, 231), DeviceRgb(165, 22, 45), "missing data"),
    INVALID(DeviceRgb(255, 235, 208), DeviceRgb(146, 66, 0), "invalid data"),
    PRESENTED(DeviceRgb(255, 244, 176), DeviceRgb(96, 80, 0), "value from data"),
    EVALUATED(DeviceRgb(231, 240, 254), DeviceRgb(35, 80, 158), "shown or hidden by data"),
    ;

    /** The line beside, around or under what is marked. */
    fun line(): Border = when (this) {
        MISSING -> DashedBorder(color as Color, 0.8f)
        INVALID -> SolidBorder(color as Color, 1f)
        PRESENTED -> SolidBorder(color as Color, 0.8f)
        EVALUATED -> DottedBorder(color as Color, 1f)
    }
}

/**
 * The markings of one render pass: evaluates the template's expressions traced, and draws what the
 * trace says about each place (contract ADR 0013).
 *
 * Missing and invalid data win over used data; missing wins over invalid, and names both. Markings
 * may move lines and pages.
 */
class RenderMarking internal constructor(
    internal val tracer: DataTracer,
    internal val markUsage: Boolean,
    private val fontCache: FontCache,
) {
    /** The data an expression can name, with the engine's own [scopes] (`sys`, stencil parameters) over it. */
    internal fun scope(data: Map<String, Any?>, scopes: Map<String, Any?>): Map<String, Any?> = TracedScope(tracer, scopes, data)

    internal fun parameters(values: Map<String, Any?>, unsetIsAbsent: Boolean): Map<String, Any?> = TracedScope(tracer, values, emptyMap(), unsetIsAbsent)

    internal fun evaluate(
        evaluator: CompositeExpressionEvaluator,
        raw: String,
        language: ExpressionLanguage,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?>,
    ): Traced = evaluator.evaluateTraced(raw, language, TracedScope(tracer, loopContext, data), loopContext, tracer)

    /**
     * A value in running text, as the pieces of text to set. [text] makes a piece as this place would
     * set it, formatting included.
     */
    internal fun inline(outcome: Traced, text: (String) -> Text): List<Text> {
        val (whole, value) = tracer.text(outcome)
        return when {
            whole.missing.isNotEmpty() -> listOf(label(MarkStyle.MISSING, faultText(whole)))

            whole.invalid.isNotEmpty() -> if (whole.shown == null || value.isEmpty()) {
                listOf(label(MarkStyle.INVALID, faultText(whole)))
            } else {
                listOf(decorate(asSupplied(text, value), MarkStyle.INVALID), gap(), label(MarkStyle.INVALID, faultText(whole)))
            }

            !markUsage || !whole.usesData -> listOf(text(value))

            value.isEmpty() -> if (whole.evaluated) listOf(label(MarkStyle.EVALUATED, "nothing, because of ${names(whole)}")) else listOf(text(value))

            else -> listOf(used(text(value), whole))
        }
    }

    /** A value where only plain text fits, such as an outline entry. */
    internal fun plain(outcome: Traced): String {
        val (whole, value) = tracer.text(outcome)
        return if (whole.missing.isNotEmpty() || (whole.invalid.isNotEmpty() && whole.shown == null)) faultText(whole) else value
    }

    /** [text], which shows or depends on data, marked as such when this render marks that. */
    internal fun used(text: Text, outcome: Traced): Text {
        if (!markUsage || !outcome.usesData) return text
        if (!outcome.presented) return decorate(text, MarkStyle.EVALUATED)
        decorate(text, MarkStyle.PRESENTED)
        if (outcome.evaluated) text.setBorderBottom(MarkStyle.EVALUATED.line())
        return text
    }

    internal fun usedBox(element: Image, outcome: Traced) {
        if (!markUsage || !outcome.usesData) return
        element.setBorder((if (outcome.presented) MarkStyle.PRESENTED else MarkStyle.EVALUATED).line())
    }

    /** What is wrong: `missing: customer.name; invalid: amount`. */
    internal fun faultText(outcome: Traced): String = listOf("missing" to outcome.missing, "invalid" to outcome.invalid)
        .filter { (_, faults) -> faults.isNotEmpty() }
        .joinToString("; ") { (kind, faults) -> "$kind: ${list(faults.map { it.pointer })}" }

    /** Which data a place depends on. */
    internal fun names(outcome: Traced): String = list(outcome.pointers().toList())

    internal fun names(faults: List<DataFault>): String = list(faults.map { it.pointer })

    private fun list(pointers: List<String>): String = pointers.distinct().let { all ->
        all.take(MAX_NAMES).joinToString(", ") { DataPointers.readable(it).take(MAX_NAME_LENGTH) } + if (all.size > MAX_NAMES) " and ${all.size - MAX_NAMES} more" else ""
    }

    /** A line of its own, saying something about the content after it or in its place. */
    internal fun note(style: MarkStyle, message: String): Paragraph = Paragraph(label(style, message))
        .setMargin(0f)
        .setMarginTop(CAPTION_MARGIN)
        .setMarginBottom(CAPTION_MARGIN)
        .setMultipliedLeading(1.2f)

    /** [message] in a box of [width] by [height], where an image would have been. */
    internal fun box(style: MarkStyle, message: String, width: Float, height: Float): Div = Div()
        .setWidth(width)
        .setMinHeight(height)
        .setBackgroundColor(style.background)
        .setBorder(style.line())
        .add(note(style, message).setPadding(BOX_PADDING))

    /** [elements] after a [message], with a line along them. Page breaks and page furniture stay as they are. */
    internal fun framed(style: MarkStyle, message: String, elements: List<IElement>): List<IElement> {
        val framed = elements.map { element ->
            if (element is IBlockElement && element !is PageBandAnchor) {
                Div().setBorderLeft(style.line()).setPaddingLeft(FRAME_PADDING).add(element)
            } else {
                element
            }
        }
        val start = framed.indexOfFirst { it !is PageBandAnchor }.let { if (it < 0) framed.size else it }
        return framed.subList(0, start) + note(style, message) + framed.subList(start, framed.size)
    }

    internal fun invalidText(value: String, outcome: Traced): Paragraph = Paragraph()
        .add(decorate(asSupplied(::Text, value), MarkStyle.INVALID))
        .add(gap())
        .add(label(MarkStyle.INVALID, faultText(outcome)))

    private fun label(style: MarkStyle, message: String): Text {
        val font = fontCache.regular
        val text = Text(drawable(message, font)).setFont(font).setFontSize(LABEL_SIZE).setFontColor(style.color)
        text.setProperty(Property.PADDING_LEFT, UnitValue.createPointValue(LABEL_PADDING))
        text.setProperty(Property.PADDING_RIGHT, UnitValue.createPointValue(LABEL_PADDING))
        return highlight(text, style)
    }

    /** Between a value and its label, so that they do not run together. */
    private fun gap(): Text = Text(" ").setFont(fontCache.regular).setFontSize(LABEL_SIZE)

    private fun decorate(text: Text, style: MarkStyle): Text {
        highlight(text, style)
        if (style != MarkStyle.PRESENTED) text.setBorderBottom(style.line())
        return text
    }

    private fun highlight(text: Text, style: MarkStyle): Text = text.setBackgroundColor(style.background).also {
        CORNERS.forEach { corner -> it.setProperty(corner, BorderRadius(CORNER_RADIUS)) }
    }

    /**
     * A wrong value may hold anything, so it is set in a font known to draw it. The preview must not
     * fail over the very thing it is there to show.
     */
    private fun asSupplied(text: (String) -> Text, value: String): Text {
        val font = fontCache.regular
        return text(drawable(value, font)).setFont(font)
    }

    private fun drawable(value: String, font: PdfFont): String = buildString {
        value.codePoints().forEach { appendCodePoint(if (it == ' '.code || font.containsGlyph(it)) it else '?'.code) }
    }

    /** The kinds of marking this render can show, with what they mean, for a legend. */
    internal fun legend(): Paragraph? {
        val kinds = buildList {
            if (tracer.marks(DataFault.Kind.MISSING)) add(MarkStyle.MISSING)
            if (tracer.marks(DataFault.Kind.INVALID)) add(MarkStyle.INVALID)
            if (markUsage) {
                add(MarkStyle.PRESENTED)
                add(MarkStyle.EVALUATED)
            }
        }
        if (kinds.isEmpty()) return null
        return Paragraph().apply {
            kinds.forEachIndexed { index, style ->
                if (index > 0) add(Text("   ").setFont(fontCache.regular).setFontSize(LABEL_SIZE))
                add(if (style == MarkStyle.EVALUATED) label(style, style.meaning).setBorderBottom(style.line()) else label(style, style.meaning))
            }
        }
    }

    private companion object {
        const val LABEL_SIZE = 7f
        const val LABEL_PADDING = 3f
        const val BOX_PADDING = 5f
        const val FRAME_PADDING = 7f
        const val CAPTION_MARGIN = 2f
        const val CORNER_RADIUS = 2f
        val CORNERS = listOf(Property.BORDER_TOP_LEFT_RADIUS, Property.BORDER_TOP_RIGHT_RADIUS, Property.BORDER_BOTTOM_LEFT_RADIUS, Property.BORDER_BOTTOM_RIGHT_RADIUS)
        const val MAX_NAMES = 5
        const val MAX_NAME_LENGTH = 120
    }
}

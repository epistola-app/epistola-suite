// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.template.model.Expression
import app.epistola.template.model.Node
import app.epistola.template.model.TemplateDocument
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.itextpdf.io.image.ImageDataFactory
import com.itextpdf.kernel.pdf.tagging.StandardRoles
import com.itextpdf.layout.element.Div
import com.itextpdf.layout.element.IElement
import com.itextpdf.layout.element.Image
import org.slf4j.LoggerFactory
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/**
 * Renders a "qrcode" node by evaluating its value expression and embedding the generated symbol.
 *
 * QR codes have a maximum data capacity that depends on the encoding mode and error correction level.
 * This renderer enforces a limit of [MAX_VALUE_BYTES] bytes (UTF-8 encoded) to stay safely within
 * the QR specification. Values exceeding this limit cause document generation to fail with an
 * [IllegalArgumentException].
 */
class QrCodeNodeRenderer : NodeRenderer {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun render(
        node: Node,
        document: TemplateDocument,
        context: RenderContext,
        registry: NodeRendererRegistry,
    ): List<IElement> {
        val expression = extractExpression(node.props?.get("value"), context.defaultExpressionLanguage)
            ?: return emptyList()

        val sizePt = parseSizePt(node.props?.get("size"), context) ?: DEFAULT_SIZE_PT
        val marking = context.marking
        val outcome = marking?.evaluate(context.expressionEvaluator, expression.raw, expression.language, context.effectiveData, context.loopContext)
        if (marking != null && outcome != null && (outcome.missing.isNotEmpty() || outcome.invalid.isNotEmpty())) {
            // Never a code made from data that is wrong: scanning it would act on that data.
            val style = if (outcome.missing.isNotEmpty()) MarkStyle.MISSING else MarkStyle.INVALID
            return listOf(marking.box(style, marking.faultText(outcome), sizePt, sizePt))
        }
        val resolved = if (outcome != null) outcome.shown else context.expressionEvaluator.evaluate(expression, context.effectiveData, context.loopContext)
        val value = qrValue(resolved, node)
            ?: return if (marking != null && outcome != null && marking.markUsage && outcome.evaluated) {
                listOf(marking.note(MarkStyle.EVALUATED, "Left out, because of ${marking.names(outcome)}"))
            } else {
                emptyList()
            }

        val valueBytes = value.toByteArray(Charsets.UTF_8).size
        require(valueBytes <= MAX_VALUE_BYTES) {
            "QR code node ${node.id} value is $valueBytes bytes, exceeding limit of $MAX_VALUE_BYTES bytes"
        }

        val pngBytes = generateQrCodePng(value, sizePt)

        val image = Image(ImageDataFactory.create(pngBytes))
        image.setWidth(sizePt)
        image.setHeight(sizePt)
        if (marking != null && outcome != null) marking.usedBox(image, outcome)
        // PDF/UA-1 requires a Figure to have a text alternative, or to be an artifact (ISO 14289-1,
        // 7.3; #1307). A decorative code is one whose information is printed next to it.
        if (node.props?.get("decorative") == true) {
            image.accessibilityProperties.setRole(StandardRoles.ARTIFACT)
        } else {
            image.accessibilityProperties.setAlternateDescription(alternativeText(node.props?.get("alt"), value))
        }

        val div = Div()
        StyleApplicator.applyStylesWithPreset(
            div,
            node.styles?.filterNonNullValues(),
            node.stylePreset,
            context.blockStylePresets,
            context.inheritedStyles,
            context.fontCache,
            context.componentDefaults("qrcode"),
            context.renderingDefaults.baseFontSizePt,
            context.spacingUnit,
            mergedFontSelection = context.renderingDefaults.mergedFontSelection,
            applyLetterSpacing = context.renderingDefaults.applyLetterSpacing,
        )
        div.add(image)

        return listOf(div)
    }

    /**
     * What a screen reader announces instead of the code: the author's [alt] text when they wrote
     * one, saying what scanning it does. Otherwise a web link is what a scan would give, so it is
     * read out; anything else (a payment payload over several lines, an id) is noise read aloud, so
     * only the kind of image is named.
     */
    internal fun alternativeText(alt: Any?, value: String): String = (alt as? String)?.trim()?.takeIf { it.isNotEmpty() }
        ?: if (WEB_LINK.matches(value)) "QR code: $value" else "QR code"

    private fun qrValue(resolved: Any?, node: Node): String? = when (resolved) {
        null -> {
            log.debug("Skipping QR code node that resolved to null node={}", node.id)
            null
        }

        is String -> resolved.trim().takeIf { it.isNotEmpty() }

        is Number, is Boolean -> resolved.toString()

        else -> {
            log.warn(
                "Skipping QR code node that resolved to an unsupported type node={} type={}",
                node.id,
                resolved::class.simpleName,
            )
            null
        }
    }

    private fun parseSizePt(value: Any?, context: RenderContext): Float? = when (value) {
        is Number -> value.toFloat().takeIf { it > 0f }

        is String -> {
            SpacingScale.parseSp(value, context.spacingUnit)?.let { return it.takeIf { size -> size > 0f } }
            when {
                value.endsWith("pt") -> value.removeSuffix("pt").toFloatOrNull()?.takeIf { it > 0f }
                else -> value.toFloatOrNull()?.takeIf { it > 0f }
            }
        }

        else -> null
    }

    private fun generateQrCodePng(value: String, sizePt: Float): ByteArray {
        // The PDF scales the image to its size in points, so the pixel resolution only needs to keep
        // the modules crisp: bounded both ways, or a large size allocates its square in pixels.
        val pixelSize = sizePt.roundToInt().coerceIn(MIN_PIXEL_SIZE, MAX_PIXEL_SIZE)
        val matrix = QRCodeWriter().encode(
            value,
            BarcodeFormat.QR_CODE,
            pixelSize,
            pixelSize,
            mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 1,
            ),
        )

        val image = BufferedImage(matrix.width, matrix.height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                image.setRGB(x, y, if (matrix.get(x, y)) BLACK else WHITE)
            }
        }

        val output = ByteArrayOutputStream()
        ImageIO.write(image, "png", output)
        return output.toByteArray()
    }

    private companion object {
        private const val DEFAULT_SIZE_PT = 120f
        private const val MIN_PIXEL_SIZE = 128

        /** Over 10 pixels per module for the densest QR code (version 40, 177 modules). */
        private const val MAX_PIXEL_SIZE = 2048
        private const val MAX_VALUE_BYTES = 2500
        private val WEB_LINK = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
        private const val BLACK = -0x1000000
        private const val WHITE = -0x1
    }
}

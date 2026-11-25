// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import com.itextpdf.styledxmlparser.jsoup.nodes.DataNode
import com.itextpdf.styledxmlparser.jsoup.nodes.TextNode
import com.itextpdf.styledxmlparser.node.impl.jsoup.JsoupXmlParser
import com.itextpdf.styledxmlparser.node.impl.jsoup.node.JsoupDocumentNode
import java.io.ByteArrayInputStream
import java.util.Base64
import javax.imageio.ImageIO

/**
 * How large an image may be before anything decodes it, read from its header only.
 *
 * Embedding a raster image decodes it to its full pixel size, so a small file that declares a huge
 * size (a "decompression bomb") takes a render node's memory, and every tenant's documents with it.
 * The size is read with ImageIO, which never decodes the pixels; iText, which does decode them,
 * accepts files ImageIO cannot read (a PNG with an unknown filter-method byte, say). So a raster
 * image whose size cannot be read is refused rather than trusted (EPIS-2026-008).
 *
 * An SVG is measured by the raster images it embeds as `data:` URIs, which iText decodes too. A
 * nested SVG `data:` URI is refused: measuring it would mean recursing into it.
 *
 * Used where an image is received (core's upload and import checks) and again right before a render
 * decodes one, which also covers images stored before these checks existed.
 */
object ImageDecodeBudget {

    /** 40 million pixels: a 7,500 × 5,300 photograph; about 160 MB once decoded. */
    const val MAX_PIXELS: Long = 40_000_000

    /** The width and height a raster image declares in its header; null when no reader understands it. */
    fun dimensions(content: ByteArray): Pair<Int, Int>? = runCatching {
        ImageIO.createImageInputStream(content.inputStream()).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
            try {
                reader.setInput(input, true, true)
                reader.getWidth(0) to reader.getHeight(0)
            } finally {
                reader.dispose()
            }
        }
    }.getOrNull()

    /** Why a raster image may not be decoded, or null when it may. */
    fun rasterViolation(content: ByteArray): String? {
        val (width, height) = dimensions(content)
            ?: return "This image's size cannot be read, so it is not decoded. Save it again as an ordinary PNG, JPEG or WebP."
        if (width.toLong() * height > MAX_PIXELS) {
            return "This image is $width × $height pixels; an image may have at most 40 million. Make it smaller and upload it again."
        }
        return null
    }

    /** Why an SVG's embedded images may not be decoded, or null when they may. */
    fun svgViolation(svg: ByteArray): String? {
        for (uri in embeddedDataUris(svg)) {
            // iText picks the decoder from the bytes, not the declared type, so every data URI an
            // image could be loaded from is measured, whatever type it names.
            val match = base64DataUri.matchEntire(uri) ?: return "This SVG embeds an image that is not a base64 data URI."
            if (match.groupValues[1].lowercase().startsWith("image/svg")) return "This SVG embeds another SVG, which is not allowed."
            val bytes = runCatching { Base64.getMimeDecoder().decode(match.groupValues[2]) }.getOrNull()
                ?: return "This SVG embeds an image whose data cannot be read."
            rasterViolation(bytes)?.let { return "This SVG embeds an image that is not allowed: $it" }
        }
        return null
    }

    /** Throws [ImageDecodeBudgetException] unless [content] is a raster image within [MAX_PIXELS]. */
    fun requireRaster(content: ByteArray) {
        rasterViolation(content)?.let { throw ImageDecodeBudgetException(it) }
    }

    /** Throws [ImageDecodeBudgetException] unless every image [svg] embeds is within [MAX_PIXELS]. */
    fun requireSvg(svg: ByteArray) {
        svgViolation(svg)?.let { throw ImageDecodeBudgetException(it) }
    }

    /**
     * Every `data:` URI an image could be loaded from: an `href` (any namespace prefix), and a CSS
     * `url(...)` in a `style` attribute or a `<style>` element. Parsed with the parser iText uses,
     * so a URI spelled with character references is found too.
     */
    private fun embeddedDataUris(svg: ByteArray): List<String> {
        val document = (JsoupXmlParser().parse(ByteArrayInputStream(svg), null) as JsoupDocumentNode).document
        val found = mutableListOf<String>()
        for (element in document.allElements) {
            for (attribute in element.attributes()) {
                val name = attribute.key.substringAfter(':').lowercase()
                val value = attribute.value.trim()
                when {
                    name == "href" && value.startsWith("data:", ignoreCase = true) -> found += value
                    name == "style" -> found += cssDataUris(value)
                }
            }
            if (element.tagName().substringAfter(':').equals("style", ignoreCase = true)) {
                for (child in element.childNodes()) {
                    when (child) {
                        is DataNode -> found += cssDataUris(child.wholeData)
                        is TextNode -> found += cssDataUris(child.wholeText)
                    }
                }
            }
        }
        return found
    }

    private fun cssDataUris(css: String): List<String> = cssUrl.findAll(css).map { it.groupValues[1].trim().trim('"', '\'').trim() }
        .filter { it.startsWith("data:", ignoreCase = true) }
        .toList()

    private val cssUrl = Regex("""url\(\s*([^)]*)\)""", RegexOption.IGNORE_CASE)

    private val base64DataUri = Regex("""data:([a-z0-9.+-]+/[a-z0-9.+-]+)?(?:;[^,;]*)*;base64,([A-Za-z0-9+/=\s]*)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
}

/** An image that would be decoded past [ImageDecodeBudget.MAX_PIXELS], or whose size cannot be read. */
class ImageDecodeBudgetException(message: String) : RuntimeException(message)

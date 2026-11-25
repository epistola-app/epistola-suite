// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.assets

import app.epistola.generation.pdf.ImageDecodeBudget
import app.epistola.suite.validation.validate

/**
 * How large an image may be, in pixels, and its size read without decoding it.
 *
 * Every document that embeds an image decodes it to its full pixel size, so a small file that
 * declares a huge size (a "decompression bomb") would take a render node's memory, and with it every
 * tenant's documents. Its size is read from the file's header only, never by decoding the pixels.
 * A raster image whose size cannot be read is refused rather than trusted, and an SVG is measured by
 * the images it embeds as `data:` URIs ([ImageDecodeBudget], EPIS-2026-008). The renderer checks
 * again before it decodes, which also covers images stored before these checks.
 */
object ImagePixelPolicy {

    /** 40 million pixels: a 7,500 × 5,300 photograph; about 160 MB once decoded. */
    const val MAX_PIXELS: Long = ImageDecodeBudget.MAX_PIXELS

    /** The width and height [content] declares; null for an SVG, or a file whose header is unreadable. */
    fun dimensions(mediaType: AssetMediaType, content: ByteArray): Pair<Int, Int>? = if (SvgContentPolicy.isSvg(mediaType)) null else dimensions(content)

    /** The width and height a raster image declares in its header; null when there is none to read. */
    fun dimensions(content: ByteArray): Pair<Int, Int>? = ImageDecodeBudget.dimensions(content)

    /** Refuses an image a render could not decode within [MAX_PIXELS], or whose size cannot be read. */
    fun requireReasonable(mediaType: AssetMediaType, content: ByteArray) {
        if (mediaType.category != AssetMediaCategory.IMAGE) return
        val violation = if (SvgContentPolicy.isSvg(mediaType)) ImageDecodeBudget.svgViolation(content) else ImageDecodeBudget.rasterViolation(content)
        validate("content", violation == null) { violation.orEmpty() }
    }
}

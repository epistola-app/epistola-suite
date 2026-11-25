// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An image is decoded to its full pixel size, so its size is read from the header and refused above
 * [ImageDecodeBudget.MAX_PIXELS], or when it cannot be read at all (EPIS-2026-008).
 */
class ImageDecodeBudgetTest {

    @Test
    fun `an ordinary image passes`() {
        assertNull(ImageDecodeBudget.rasterViolation(realPng(1200, 800)))
        assertEquals(1200 to 800, ImageDecodeBudget.dimensions(realPng(1200, 800)))
    }

    @Test
    fun `an image declaring more pixels than a render can hold is refused`() {
        val violation = assertNotNull(ImageDecodeBudget.rasterViolation(png(50_000, 50_000, filterMethod = 0, rows = 1)))
        assertTrue(violation.contains("50000 × 50000"), violation)
    }

    @Test
    fun `an image whose size ImageIO cannot read is refused, though iText would decode it`() {
        assertNull(ImageDecodeBudget.dimensions(png(20_000, 20_000, filterMethod = 1, rows = 1)))
        assertNotNull(ImageDecodeBudget.rasterViolation(png(20_000, 20_000, filterMethod = 1, rows = 1)))
        assertNotNull(ImageDecodeBudget.rasterViolation("not an image".toByteArray()))
    }

    @Test
    fun `an SVG embedding an image past the budget is refused, however the URI is spelled`() {
        val bomb = Base64.getEncoder().encodeToString(png(50_000, 50_000, filterMethod = 0, rows = 1))
        assertNotNull(ImageDecodeBudget.svgViolation(svg("""<image width="10" height="10" href="data:image/png;base64,$bomb"/>""")))
        assertNotNull(ImageDecodeBudget.svgViolation(svg("""<image width="10" height="10" xlink:href="&#100;ata:image/png;base64,$bomb"/>""")))
        assertNotNull(ImageDecodeBudget.svgViolation(svg("""<image width="10" height="10" href="data:application/octet-stream;base64,$bomb"/>""")))
        assertNotNull(ImageDecodeBudget.svgViolation(svg("""<rect width="10" height="10" style="fill: url('data:image/png;base64,$bomb')"/>""")))
        assertNotNull(ImageDecodeBudget.svgViolation(svg("""<style>rect { fill: url(data:image/png;base64,$bomb) }</style><rect width="10" height="10"/>""")))
    }

    @Test
    fun `an SVG embedding another SVG, or an image not in base64, is refused`() {
        val inner = Base64.getEncoder().encodeToString(svg("<rect width=\"1\" height=\"1\"/>"))
        assertNotNull(ImageDecodeBudget.svgViolation(svg("""<image width="10" height="10" href="data:image/svg+xml;base64,$inner"/>""")))
        assertNotNull(ImageDecodeBudget.svgViolation(svg("""<image width="10" height="10" href="data:image/png,%89PNG"/>""")))
    }

    @Test
    fun `an SVG with small embedded images, or the word data in its text, passes`() {
        val small = Base64.getEncoder().encodeToString(realPng(20, 20))
        assertNull(ImageDecodeBudget.svgViolation(svg("""<image width="10" height="10" href="data:image/png;base64,$small"/>""")))
        assertNull(ImageDecodeBudget.svgViolation(svg("""<text x="0" y="10">metadata: none</text>""")))
        assertNull(ImageDecodeBudget.svgViolation(svg("""<rect width="10" height="10" fill="red"/>""")))
    }

    @Test
    fun `the renderer refuses a PNG bomb instead of decoding it`() {
        val bomb = png(20_000, 20_000, filterMethod = 1)
        val output = renderInChildJvm(bomb, "image/png")
        assertTrue(output.contains("PROBE refused"), output)
    }

    @Test
    fun `the renderer refuses an SVG embedding a PNG bomb instead of decoding it`() {
        val inner = Base64.getEncoder().encodeToString(png(20_000, 20_000, filterMethod = 0))
        val output = renderInChildJvm(svg("""<image width="100" height="100" href="data:image/png;base64,$inner"/>"""), "image/svg+xml")
        assertTrue(output.contains("PROBE refused"), output)
    }

    /**
     * Renders an image node with [content] in a JVM of its own with 512 MB, so a decode that runs
     * out of memory cannot take the test run with it. Unbounded, both bombs throw OutOfMemoryError.
     */
    private fun renderInChildJvm(content: ByteArray, mimeType: String): String {
        val file = Files.createTempFile("image", ".bin").toFile().apply { writeBytes(content) }
        val log = Files.createTempFile("render", ".log").toFile()
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(java, "-Xmx512m", "-cp", System.getProperty("java.class.path"), "app.epistola.generation.pdf.ImageDecodeBudgetTestKt", file.path, mimeType)
            .redirectErrorStream(true).redirectOutput(log).start()
        if (!process.waitFor(120, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
        return log.readText()
    }

    private fun realPng(width: Int, height: Int) = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

    private fun svg(body: String) = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="100" height="100">$body</svg>""".toByteArray()
}

/** An RGBA PNG of [width] × [height] black pixels, of which [rows] rows are written; [filterMethod] 0 is valid. */
internal fun png(width: Int, height: Int, filterMethod: Int, rows: Int = height): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { out ->
        fun chunk(type: String, data: ByteArray) {
            out.writeInt(data.size)
            out.write(type.toByteArray())
            out.write(data)
            out.writeInt(
                CRC32().apply {
                    update(type.toByteArray())
                    update(data)
                }.value.toInt(),
            )
        }
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
        chunk(
            "IHDR",
            ByteArrayOutputStream().also {
                DataOutputStream(it).apply {
                    writeInt(width)
                    writeInt(height)
                    write(8)
                    write(6)
                    write(0)
                    write(filterMethod)
                    write(0)
                }
            }.toByteArray(),
        )
        val idat = ByteArrayOutputStream()
        DeflaterOutputStream(idat, Deflater(9)).use { z ->
            val row = ByteArray(1 + 4 * width)
            repeat(rows) { z.write(row) }
        }
        chunk("IDAT", idat.toByteArray())
        chunk("IEND", ByteArray(0))
    }
    return bytes.toByteArray()
}

/** Child-JVM entry for [ImageDecodeBudgetTest]: render one image node, in strict mode. */
fun main(args: Array<String>) {
    val content = File(args[0]).readBytes()
    val document = TemplateDocument(
        root = "root",
        nodes = mapOf(
            "root" to Node(id = "root", type = "root", slots = listOf("slot-root")),
            "image" to Node(id = "image", type = "image", props = mapOf("imageKey" to "bomb")),
        ),
        slots = mapOf("slot-root" to Slot(id = "slot-root", nodeId = "root", name = "children", children = listOf("image"))),
    )
    try {
        DirectPdfRenderer().render(document, emptyMap(), ByteArrayOutputStream(), assetResolver = { _, _ -> AssetResolution(content, args[1]) }, renderMode = RenderMode.STRICT)
        println("PROBE rendered")
    } catch (e: ImageRenderException) {
        println("PROBE refused: ${e.message}")
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import com.itextpdf.kernel.geom.Vector
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.EventType
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener
import com.itextpdf.kernel.pdf.tagging.IStructureNode
import com.itextpdf.kernel.pdf.tagging.PdfStructElem
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * List markers line up (#1509), in every rendering defaults version: it was a bug, not a default. A list's text started after its own widest
 * marker, so a numbered, a roman and a bulleted list each started theirs elsewhere; and in centred
 * text the markers stayed at the left margin while the text was centred.
 */
class ListMarkerAlignmentRenderTest {

    @Test
    fun `in left-aligned text every list starts its text at the same place`() {
        val chunks = render(RenderingDefaults.CURRENT, align = null)

        val starts = listOf("Decimal 1", "Decimal 10", "Roman 3", "Bullet 1").map { chunks.x(it) }
        assertTrue(starts.all { abs(it - starts[0]) < 0.1f }, "text starts differ: $starts")
        // Markers stay right-aligned before the text, as the editor shows them.
        assertApprox(chunks.end("9. "), chunks.end("10. "), "end of 9. and 10.")
    }

    @Test
    fun `in centred text a list's markers move with its text`() {
        val chunks = render(RenderingDefaults.CURRENT, align = "center")

        for ((marker, text) in listOf("•  " to "Bullet 1", "1. " to "Decimal 1", "10. " to "Decimal 10")) {
            assertApprox(chunks.x(text), chunks.end(marker), "'$marker' directly before '$text'")
        }
        assertTrue(chunks.x("1. ") > 150f, "the marker left the left margin: x=${chunks.x("1. ")}")
    }

    @Test
    fun `a release cut with any earlier defaults version gets the fix too`() {
        for (version in 1..RenderingDefaults.CURRENT.version) {
            val defaults = RenderingDefaults.forVersion(version)
            val left = render(defaults, align = null)
            val starts = listOf("Decimal 1", "Roman 3", "Bullet 1").map { left.x(it) }
            assertTrue(starts.all { abs(it - starts[0]) < 0.1f }, "V$version text starts differ: $starts")

            val centred = render(defaults, align = "center")
            assertApprox(centred.x("Decimal 1"), centred.end("1. "), "V$version '1. ' directly before 'Decimal 1'")
        }
    }

    @Test
    fun `a tagged PDF still labels every item`() {
        val pdf = renderBytes(RenderingDefaults.CURRENT, align = null, pdfaCompliant = true)
        val roles = mutableListOf<String>()
        PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { document ->
            fun walk(node: IStructureNode) {
                (node as? PdfStructElem)?.let { roles += it.role.value }
                node.kids?.filterNotNull()?.forEach(::walk)
            }
            walk(document.structTreeRoot)
        }
        // Ten decimal, three roman and one bullet item, each a label and a body.
        assertEquals(14, roles.count { it == "Lbl" }, "roles: $roles")
        assertEquals(14, roles.count { it == "LBody" }, "roles: $roles")
        assertEquals(emptyList(), PdfMarkedContentInspector.unmarkedText(pdf), "text outside the structure")
    }

    private fun assertApprox(expected: Float, actual: Float, message: String) = assertTrue(abs(expected - actual) < 0.5f, "$message: expected ~$expected, got $actual")

    private class Chunks(private val byText: Map<String, Pair<Float, Float>>) {
        fun x(text: String) = byText[text]?.first ?: error("no '$text' in $byText")
        fun end(text: String) = byText[text]?.second ?: error("no '$text' in $byText")
    }

    private fun para(text: String) = mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to text)))

    private fun item(text: String) = mapOf("type" to "listItem", "content" to listOf(para(text)))

    private fun orderedList(type: String, label: String, count: Int) = mapOf(
        "type" to "orderedList",
        "attrs" to mapOf("listType" to type),
        "content" to (1..count).map { item("$label $it") },
    )

    private fun render(defaults: RenderingDefaults, align: String?): Chunks = chunks(renderBytes(defaults, align))

    private fun renderBytes(defaults: RenderingDefaults, align: String?, pdfaCompliant: Boolean = false): ByteArray {
        val content = listOf(
            orderedList("decimal", "Decimal", 10),
            orderedList("lower-roman", "Roman", 3),
            mapOf("type" to "bulletList", "attrs" to mapOf("listStyle" to "disc"), "content" to listOf(item("Bullet 1"))),
        )
        val text = Node(
            id = "text",
            type = "text",
            styles = align?.let { mapOf("textAlign" to it) },
            props = mapOf("content" to mapOf("type" to "doc", "content" to content)),
        )
        val document = TemplateDocument(
            root = "root",
            nodes = mapOf("root" to Node(id = "root", type = "root", slots = listOf("s")), "text" to text),
            slots = mapOf("s" to Slot(id = "s", nodeId = "root", name = "children", children = listOf("text"))),
        )
        val out = ByteArrayOutputStream()
        DirectPdfRenderer().render(document, emptyMap(), out, pdfaCompliant = pdfaCompliant, renderingDefaults = defaults)
        return out.toByteArray()
    }

    /** Each piece of text drawn on the first page, by its text: where it starts and ends (x). */
    private fun chunks(pdf: ByteArray): Chunks {
        val found = mutableMapOf<String, Pair<Float, Float>>()
        PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { document ->
            PdfCanvasProcessor(
                object : IEventListener {
                    override fun eventOccurred(data: IEventData?, type: EventType?) {
                        if (data is TextRenderInfo && data.text.isNotBlank()) {
                            found.putIfAbsent(data.text, data.baseline.startPoint.get(Vector.I1) to data.baseline.endPoint.get(Vector.I1))
                        }
                    }

                    override fun getSupportedEvents(): Set<EventType> = setOf(EventType.RENDER_TEXT)
                },
            ).processPageContent(document.firstPage)
        }
        return Chunks(found)
    }
}

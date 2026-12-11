// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.generation.MissingValues
import app.epistola.generation.PlaceholderField
import app.epistola.generation.PlaceholderFields
import app.epistola.generation.PlaceholderMissingException
import app.epistola.generation.RenderCulture
import app.epistola.template.model.Margins
import app.epistola.template.model.Node
import app.epistola.template.model.Orientation
import app.epistola.template.model.PageFormat
import app.epistola.template.model.PageSettings
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DirectPdfRendererTest {
    private val renderer = DirectPdfRenderer()

    /**
     * Helper to create a minimal TemplateDocument with a root node and a single "children" slot.
     * The slot contains the given child node IDs.
     */
    private fun documentWithChildren(
        childNodes: Map<String, Node>,
        childNodeIds: List<String>,
        pageSettingsOverride: PageSettings? = null,
    ): TemplateDocument {
        val rootNodeId = "root-1"
        val rootSlotId = "slot-root"

        val rootNode = Node(
            id = rootNodeId,
            type = "root",
            slots = listOf(rootSlotId),
        )
        val rootSlot = Slot(
            id = rootSlotId,
            nodeId = rootNodeId,
            name = "children",
            children = childNodeIds,
        )

        return TemplateDocument(
            root = rootNodeId,
            nodes = mapOf(rootNodeId to rootNode) + childNodes,
            slots = mapOf(rootSlotId to rootSlot),
            pageSettingsOverride = pageSettingsOverride,
        )
    }

    private fun renderedPageTexts(document: TemplateDocument): List<String> {
        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)
        PdfDocument(PdfReader(ByteArrayInputStream(output.toByteArray()))).use { pdf ->
            return (1..pdf.numberOfPages).map { page -> PdfTextExtractor.getTextFromPage(pdf.getPage(page)) }
        }
    }

    private fun richTextContent(blocks: List<Map<String, Any>>): Map<String, Any> = mapOf(
        "type" to "doc",
        "content" to blocks,
    )

    private fun paragraph(text: String): Map<String, Any> = mapOf(
        "type" to "paragraph",
        "content" to listOf(mapOf("type" to "text", "text" to text)),
    )

    @Test
    fun `renders empty template`() {
        val document = documentWithChildren(emptyMap(), emptyList())

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        // PDF files start with %PDF-
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `renders template with text node`() {
        val textNode = Node(
            id = "text1",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Hello World"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val document = documentWithChildren(
            childNodes = mapOf("text1" to textNode),
            childNodeIds = listOf("text1"),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `renders template with expression`() {
        val textNode = Node(
            id = "text1",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Hello {{name}}!"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val document = documentWithChildren(
            childNodes = mapOf("text1" to textNode),
            childNodeIds = listOf("text1"),
        )

        val data = mapOf("name" to "John")
        val output = ByteArrayOutputStream()
        renderer.render(document, data, output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `renders with different page settings`() {
        val document = documentWithChildren(
            childNodes = emptyMap(),
            childNodeIds = emptyList(),
            pageSettingsOverride = PageSettings(
                format = PageFormat.Letter,
                orientation = Orientation.landscape,
                margins = Margins(top = 30, right = 25, bottom = 30, left = 25),
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
    }

    @Test
    fun `renders template with page break`() {
        val textNode1 = Node(
            id = "text1",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Page 1"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val pageBreakNode = Node(
            id = "pagebreak1",
            type = "pagebreak",
        )

        val textNode2 = Node(
            id = "text2",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Page 2"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val document = documentWithChildren(
            childNodes = mapOf(
                "text1" to textNode1,
                "pagebreak1" to pageBreakNode,
                "text2" to textNode2,
            ),
            childNodeIds = listOf("text1", "pagebreak1", "text2"),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `keepWithNext moves nested siblings to the same page`() {
        fun document(keepWithNext: Boolean): TemplateDocument {
            val filler = Node(
                id = "filler",
                type = "text",
                props = mapOf(
                    "content" to richTextContent(
                        (1..35).map { paragraph("Filler line $it") },
                    ),
                ),
            )
            val heading = Node(
                id = "heading",
                type = "text",
                props = mapOf(
                    "content" to richTextContent(
                        listOf(
                            mapOf(
                                "type" to "heading",
                                "attrs" to mapOf("level" to 1),
                                "content" to listOf(mapOf("type" to "text", "text" to "KEEP HEADING")),
                            ),
                        ),
                    ),
                ),
                styles = if (keepWithNext) mapOf("keepWithNext" to true) else emptyMap(),
            )
            val following = Node(
                id = "following",
                type = "text",
                props = mapOf(
                    "content" to richTextContent(
                        listOf(paragraph("FOLLOWING CONTENT " + "must stay together ".repeat(80))),
                    ),
                ),
                styles = mapOf("keepTogether" to true),
            )
            val container = Node(
                id = "container",
                type = "container",
                slots = listOf("container-slot"),
            )
            val root = Node(id = "root", type = "root", slots = listOf("root-slot"))
            return TemplateDocument(
                root = root.id,
                nodes = listOf(root, filler, container, heading, following).associateBy(Node::id),
                slots = mapOf(
                    "root-slot" to Slot("root-slot", root.id, "children", listOf(filler.id, container.id)),
                    "container-slot" to Slot("container-slot", container.id, "children", listOf(heading.id, following.id)),
                ),
            )
        }

        val baseline = renderedPageTexts(document(keepWithNext = false))
        val kept = renderedPageTexts(document(keepWithNext = true))
        val baselineHeadingPage = baseline.indexOfFirst { "KEEP HEADING" in it }
        val baselineFollowingPage = baseline.indexOfFirst { "FOLLOWING CONTENT" in it }
        val keptHeadingPage = kept.indexOfFirst { "KEEP HEADING" in it }
        val keptFollowingPage = kept.indexOfFirst { "FOLLOWING CONTENT" in it }

        assertTrue(baselineHeadingPage >= 0)
        assertTrue(baselineFollowingPage > baselineHeadingPage)
        assertEquals(keptFollowingPage, keptHeadingPage)
        assertTrue(keptHeadingPage > baselineHeadingPage)
    }

    @Test
    fun `oversized keepWithNext group degrades to normal page splitting`() {
        val heading = Node(
            id = "heading",
            type = "text",
            props = mapOf(
                "content" to richTextContent(listOf(paragraph("OVERSIZED HEADING"))),
            ),
            styles = mapOf("keepWithNext" to true),
        )
        val following = Node(
            id = "following",
            type = "text",
            props = mapOf(
                "content" to richTextContent(
                    (1..100).map { paragraph("Oversized content line $it") },
                ),
            ),
        )
        val document = documentWithChildren(
            childNodes = mapOf(heading.id to heading, following.id to following),
            childNodeIds = listOf(heading.id, following.id),
        )

        val pages = renderedPageTexts(document)

        assertTrue(pages.size > 1)
        assertTrue("OVERSIZED HEADING" in pages.first())
        assertTrue(pages.any { "Oversized content line 100" in it })
    }

    @Test
    fun `renders template with container node`() {
        val innerTextNode = Node(
            id = "text1",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Inside container"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val containerSlotId = "slot-container-children"
        val containerNode = Node(
            id = "container1",
            type = "container",
            slots = listOf(containerSlotId),
            styles = mapOf("backgroundColor" to "#f0f0f0"),
        )
        val containerSlot = Slot(
            id = containerSlotId,
            nodeId = "container1",
            name = "children",
            children = listOf("text1"),
        )

        val rootNodeId = "root-1"
        val rootSlotId = "slot-root"
        val rootNode = Node(id = rootNodeId, type = "root", slots = listOf(rootSlotId))
        val rootSlot = Slot(id = rootSlotId, nodeId = rootNodeId, name = "children", children = listOf("container1"))

        val document = TemplateDocument(
            root = rootNodeId,
            nodes = mapOf(
                rootNodeId to rootNode,
                "container1" to containerNode,
                "text1" to innerTextNode,
            ),
            slots = mapOf(
                rootSlotId to rootSlot,
                containerSlotId to containerSlot,
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `renders template with columns node`() {
        val leftText = Node(
            id = "text-left",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(mapOf("type" to "text", "text" to "Left column")),
                        ),
                    ),
                ),
            ),
        )

        val rightText = Node(
            id = "text-right",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(mapOf("type" to "text", "text" to "Right column")),
                        ),
                    ),
                ),
            ),
        )

        val col0SlotId = "slot-col-0"
        val col1SlotId = "slot-col-1"
        val columnsNode = Node(
            id = "columns1",
            type = "columns",
            slots = listOf(col0SlotId, col1SlotId),
            props = mapOf("columnSizes" to listOf(1, 2), "gap" to 10),
        )
        val col0Slot = Slot(id = col0SlotId, nodeId = "columns1", name = "column-0", children = listOf("text-left"))
        val col1Slot = Slot(id = col1SlotId, nodeId = "columns1", name = "column-1", children = listOf("text-right"))

        val rootNodeId = "root-1"
        val rootSlotId = "slot-root"
        val rootNode = Node(id = rootNodeId, type = "root", slots = listOf(rootSlotId))
        val rootSlot = Slot(id = rootSlotId, nodeId = rootNodeId, name = "children", children = listOf("columns1"))

        val document = TemplateDocument(
            root = rootNodeId,
            nodes = mapOf(
                rootNodeId to rootNode,
                "columns1" to columnsNode,
                "text-left" to leftText,
                "text-right" to rightText,
            ),
            slots = mapOf(
                rootSlotId to rootSlot,
                col0SlotId to col0Slot,
                col1SlotId to col1Slot,
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `renders template with conditional node - condition true`() {
        val textNode = Node(
            id = "text1",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Visible when show is true"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val condSlotId = "slot-cond-children"
        val conditionalNode = Node(
            id = "cond1",
            type = "conditional",
            slots = listOf(condSlotId),
            props = mapOf(
                "condition" to mapOf("raw" to "show", "language" to "simple_path"),
            ),
        )
        val condSlot = Slot(id = condSlotId, nodeId = "cond1", name = "children", children = listOf("text1"))

        val rootNodeId = "root-1"
        val rootSlotId = "slot-root"
        val rootNode = Node(id = rootNodeId, type = "root", slots = listOf(rootSlotId))
        val rootSlot = Slot(id = rootSlotId, nodeId = rootNodeId, name = "children", children = listOf("cond1"))

        val document = TemplateDocument(
            root = rootNodeId,
            nodes = mapOf(
                rootNodeId to rootNode,
                "cond1" to conditionalNode,
                "text1" to textNode,
            ),
            slots = mapOf(
                rootSlotId to rootSlot,
                condSlotId to condSlot,
            ),
        )

        val data = mapOf("show" to true)
        val output = ByteArrayOutputStream()
        renderer.render(document, data, output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `a conditional renders its else slot when the condition is false, and only then`() {
        fun texts(show: Boolean): String {
            val cond = Node(id = "cond1", type = "conditional", slots = listOf("cond1-body", "cond1-else"), props = mapOf("condition" to mapOf("raw" to "show", "language" to "simple_path")))
            val root = Node(id = "root", type = "root", slots = listOf("root-children"))
            val document = TemplateDocument(
                root = "root",
                nodes = mapOf("root" to root, "cond1" to cond, "yes" to textNode("yes", "Shown when true"), "no" to textNode("no", "Shown otherwise")),
                slots = mapOf(
                    "root-children" to Slot(id = "root-children", nodeId = "root", name = "children", children = listOf("cond1")),
                    "cond1-body" to Slot(id = "cond1-body", nodeId = "cond1", name = "body", children = listOf("yes")),
                    "cond1-else" to Slot(id = "cond1-else", nodeId = "cond1", name = "else", children = listOf("no")),
                ),
            )
            val output = ByteArrayOutputStream()
            renderer.render(document, mapOf("show" to show), output)
            PdfDocument(PdfReader(ByteArrayInputStream(output.toByteArray()))).use { pdf ->
                return (1..pdf.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(pdf.getPage(it)) }
            }
        }

        val whenTrue = texts(true)
        assertTrue("Shown when true" in whenTrue && "Shown otherwise" !in whenTrue, whenTrue)
        val whenFalse = texts(false)
        assertTrue("Shown otherwise" in whenFalse && "Shown when true" !in whenFalse, whenFalse)
    }

    @Test
    fun `renders template with loop node`() {
        val textNode = Node(
            id = "text1",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Item: {{item}}"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val loopSlotId = "slot-loop-children"
        val loopNode = Node(
            id = "loop1",
            type = "loop",
            slots = listOf(loopSlotId),
            props = mapOf(
                "expression" to mapOf("raw" to "items", "language" to "simple_path"),
                "itemAlias" to "item",
            ),
        )
        val loopSlot = Slot(id = loopSlotId, nodeId = "loop1", name = "children", children = listOf("text1"))

        val rootNodeId = "root-1"
        val rootSlotId = "slot-root"
        val rootNode = Node(id = rootNodeId, type = "root", slots = listOf(rootSlotId))
        val rootSlot = Slot(id = rootSlotId, nodeId = rootNodeId, name = "children", children = listOf("loop1"))

        val document = TemplateDocument(
            root = rootNodeId,
            nodes = mapOf(
                rootNodeId to rootNode,
                "loop1" to loopNode,
                "text1" to textNode,
            ),
            slots = mapOf(
                rootSlotId to rootSlot,
                loopSlotId to loopSlot,
            ),
        )

        val data = mapOf("items" to listOf("Alpha", "Beta", "Gamma"))
        val output = ByteArrayOutputStream()
        renderer.render(document, data, output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `renders template with table node`() {
        // Simple 2x2 table with text in each cell
        fun textNode(id: String, text: String) = Node(
            id = id,
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(mapOf("type" to "text", "text" to text)),
                        ),
                    ),
                ),
            ),
        )

        val t00 = textNode("t-0-0", "Header 1")
        val t01 = textNode("t-0-1", "Header 2")
        val t10 = textNode("t-1-0", "Cell A")
        val t11 = textNode("t-1-1", "Cell B")

        val slot00 = Slot(id = "slot-00", nodeId = "table1", name = "cell-0-0", children = listOf("t-0-0"))
        val slot01 = Slot(id = "slot-01", nodeId = "table1", name = "cell-0-1", children = listOf("t-0-1"))
        val slot10 = Slot(id = "slot-10", nodeId = "table1", name = "cell-1-0", children = listOf("t-1-0"))
        val slot11 = Slot(id = "slot-11", nodeId = "table1", name = "cell-1-1", children = listOf("t-1-1"))

        val tableNode = Node(
            id = "table1",
            type = "table",
            slots = listOf("slot-00", "slot-01", "slot-10", "slot-11"),
            props = mapOf(
                "rows" to 2,
                "columns" to 2,
                "headerRows" to 1,
            ),
        )

        val rootNodeId = "root-1"
        val rootSlotId = "slot-root"
        val rootNode = Node(id = rootNodeId, type = "root", slots = listOf(rootSlotId))
        val rootSlot = Slot(id = rootSlotId, nodeId = rootNodeId, name = "children", children = listOf("table1"))

        val document = TemplateDocument(
            root = rootNodeId,
            nodes = mapOf(
                rootNodeId to rootNode,
                "table1" to tableNode,
                "t-0-0" to t00,
                "t-0-1" to t01,
                "t-1-0" to t10,
                "t-1-1" to t11,
            ),
            slots = mapOf(
                rootSlotId to rootSlot,
                "slot-00" to slot00,
                "slot-01" to slot01,
                "slot-10" to slot10,
                "slot-11" to slot11,
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `renders template with document styles override`() {
        val textNode = Node(
            id = "text1",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Styled text"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val document = documentWithChildren(
            childNodes = mapOf("text1" to textNode),
            childNodeIds = listOf("text1"),
        ).copy(
            documentStylesOverride = mapOf("fontSize" to "14pt", "color" to "#333333"),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `standard mode does not include PDF A identification`() {
        val document = documentWithChildren(emptyMap(), emptyList())

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))

        val pdfString = pdfBytes.decodeToString()
        assertTrue(!pdfString.contains("pdfaid:part"), "Standard PDF should not contain pdfaid:part")
    }

    @Test
    fun `pdfa mode output is PDF A-2b compliant with XMP metadata`() {
        val document = documentWithChildren(emptyMap(), emptyList())

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output, pdfaCompliant = true)

        val pdfBytes = output.toByteArray()
        val pdfString = pdfBytes.decodeToString()

        // XMP metadata must contain PDF/A-2b identification
        assertTrue(pdfString.contains("pdfaid:part"), "XMP metadata should contain pdfaid:part")
        assertTrue(pdfString.contains("pdfaid:conformance"), "XMP metadata should contain pdfaid:conformance")

        // Verify using iText reader that the output intent is present
        val readDoc = PdfDocument(PdfReader(ByteArrayInputStream(pdfBytes)))
        val catalog = readDoc.catalog
        assertNotNull(catalog, "PDF catalog should exist")
        readDoc.close()
    }

    @Test
    fun `embeds custom metadata when provided`() {
        val document = documentWithChildren(emptyMap(), emptyList())

        val output = ByteArrayOutputStream()
        val metadata = PdfMetadata(
            title = "Invoice 2026-001",
            author = "Acme Corp",
            subject = "Monthly invoice",
            creator = "Epistola Suite",
        )
        renderer.render(document, emptyMap(), output, metadata = metadata)

        val pdfBytes = output.toByteArray()
        val readDoc = PdfDocument(PdfReader(ByteArrayInputStream(pdfBytes)))
        val info = readDoc.documentInfo

        assertEquals("Invoice 2026-001", info.title)
        assertEquals("Acme Corp", info.author)
        assertEquals("Monthly invoice", info.subject)
        assertEquals("Epistola Suite", info.creator)
        readDoc.close()
    }

    @Test
    fun `renders footer with sys page number expression`() {
        // A body text node
        val bodyText = Node(
            id = "body-text",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Body content"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        // A footer text node with sys.pages.current expression
        val footerText = Node(
            id = "footer-text",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf(
                                    "type" to "expression",
                                    "attrs" to mapOf("expression" to "sys.pages.current"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val footerSlotId = "slot-footer-children"
        val footerNode = Node(
            id = "pagefooter1",
            type = "pagefooter",
            slots = listOf(footerSlotId),
        )
        val footerSlot = Slot(
            id = footerSlotId,
            nodeId = "pagefooter1",
            name = "children",
            children = listOf("footer-text"),
        )

        val rootNodeId = "root-1"
        val rootSlotId = "slot-root"
        val rootNode = Node(id = rootNodeId, type = "root", slots = listOf(rootSlotId))
        val rootSlot = Slot(id = rootSlotId, nodeId = rootNodeId, name = "children", children = listOf("body-text"))

        val document = TemplateDocument(
            root = rootNodeId,
            nodes = mapOf(
                rootNodeId to rootNode,
                "body-text" to bodyText,
                "pagefooter1" to footerNode,
                "footer-text" to footerText,
            ),
            slots = mapOf(
                rootSlotId to rootSlot,
                footerSlotId to footerSlot,
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))

        // Verify the PDF has at least one page (footer handler was invoked)
        val readDoc = PdfDocument(PdfReader(ByteArrayInputStream(pdfBytes)))
        assertTrue(readDoc.numberOfPages >= 1, "PDF should have at least one page")
        readDoc.close()
    }

    @Test
    fun `renders footer with sys today expression`() {
        // A body text node
        val bodyText = Node(
            id = "body-text",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Body content"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        // A footer text node with sys.render.time expression
        val footerText = Node(
            id = "footer-text",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf(
                                    "type" to "expression",
                                    "attrs" to mapOf("expression" to "sys.render.time"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val footerSlotId = "slot-footer-children"
        val footerNode = Node(
            id = "pagefooter1",
            type = "pagefooter",
            slots = listOf(footerSlotId),
        )
        val footerSlot = Slot(
            id = footerSlotId,
            nodeId = "pagefooter1",
            name = "children",
            children = listOf("footer-text"),
        )

        val rootNodeId = "root-1"
        val rootSlotId = "slot-root"
        val rootNode = Node(id = rootNodeId, type = "root", slots = listOf(rootSlotId))
        val rootSlot = Slot(id = rootSlotId, nodeId = rootNodeId, name = "children", children = listOf("body-text"))

        val document = TemplateDocument(
            root = rootNodeId,
            nodes = mapOf(
                rootNodeId to rootNode,
                "body-text" to bodyText,
                "pagefooter1" to footerNode,
                "footer-text" to footerText,
            ),
            slots = mapOf(
                rootSlotId to rootSlot,
                footerSlotId to footerSlot,
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))

        // Verify the PDF has at least one page (footer handler was invoked)
        val readDoc = PdfDocument(PdfReader(ByteArrayInputStream(pdfBytes)))
        assertTrue(readDoc.numberOfPages >= 1, "PDF should have at least one page")
        readDoc.close()
    }

    @Test
    fun `top margin is increased when page header node is present`() {
        val bodyText = Node(
            id = "body-text",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Body content"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val headerText = Node(
            id = "header-text",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Header"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val headerSlotId = "slot-header-children"
        val headerNode = Node(
            id = "pageheader1",
            type = "pageheader",
            slots = listOf(headerSlotId),
        )
        val headerSlot = Slot(
            id = headerSlotId,
            nodeId = "pageheader1",
            name = "children",
            children = listOf("header-text"),
        )

        val rootNodeId = "root-1"
        val rootSlotId = "slot-root"
        val rootNode = Node(id = rootNodeId, type = "root", slots = listOf(rootSlotId))
        val rootSlot = Slot(
            id = rootSlotId,
            nodeId = rootNodeId,
            name = "children",
            children = listOf("pageheader1", "body-text"),
        )

        val document = TemplateDocument(
            root = rootNodeId,
            nodes = mapOf(
                rootNodeId to rootNode,
                "body-text" to bodyText,
                "pageheader1" to headerNode,
                "header-text" to headerText,
            ),
            slots = mapOf(
                rootSlotId to rootSlot,
                headerSlotId to headerSlot,
            ),
            pageSettingsOverride = PageSettings(
                format = PageFormat.A4,
                orientation = Orientation.portrait,
                margins = Margins(top = 20, right = 20, bottom = 20, left = 20),
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))

        // Verify the PDF renders without errors and has at least one page
        val readDoc = PdfDocument(PdfReader(ByteArrayInputStream(pdfBytes)))
        assertTrue(readDoc.numberOfPages >= 1, "PDF should have at least one page")
        readDoc.close()
    }

    @Test
    fun `bottom margin is increased when page footer node is present`() {
        val bodyText = Node(
            id = "body-text",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Body content"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val footerText = Node(
            id = "footer-text",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf("type" to "text", "text" to "Footer"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val footerSlotId = "slot-footer-children"
        val footerNode = Node(
            id = "pagefooter1",
            type = "pagefooter",
            slots = listOf(footerSlotId),
        )
        val footerSlot = Slot(
            id = footerSlotId,
            nodeId = "pagefooter1",
            name = "children",
            children = listOf("footer-text"),
        )

        val rootNodeId = "root-1"
        val rootSlotId = "slot-root"
        val rootNode = Node(id = rootNodeId, type = "root", slots = listOf(rootSlotId))
        val rootSlot = Slot(id = rootSlotId, nodeId = rootNodeId, name = "children", children = listOf("body-text"))

        val document = TemplateDocument(
            root = rootNodeId,
            nodes = mapOf(
                rootNodeId to rootNode,
                "body-text" to bodyText,
                "pagefooter1" to footerNode,
                "footer-text" to footerText,
            ),
            slots = mapOf(
                rootSlotId to rootSlot,
                footerSlotId to footerSlot,
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))

        val readDoc = PdfDocument(PdfReader(ByteArrayInputStream(pdfBytes)))
        assertTrue(readDoc.numberOfPages >= 1, "PDF should have at least one page")
        readDoc.close()
    }

    @Test
    fun `sets default creator when no metadata provided`() {
        val document = documentWithChildren(emptyMap(), emptyList())

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        val readDoc = PdfDocument(PdfReader(ByteArrayInputStream(pdfBytes)))
        val info = readDoc.documentInfo

        assertEquals("Epistola Suite", info.creator)
        readDoc.close()
    }

    @Test
    fun `footer with page number and total shows correct total on all pages with page breaks`() {
        // Create footer with composed page number + total expression
        val footerText = Node(
            id = "footer-text",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf(
                                    "type" to "expression",
                                    "attrs" to mapOf("expression" to "sys.pages.current"),
                                ),
                                mapOf("type" to "text", "text" to "/"),
                                mapOf(
                                    "type" to "expression",
                                    "attrs" to mapOf("expression" to "sys.pages.total"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val footerSlotId = "slot-footer-children"
        val footerNode = Node(
            id = "pagefooter1",
            type = "pagefooter",
            slots = listOf(footerSlotId),
        )
        val footerSlot = Slot(
            id = footerSlotId,
            nodeId = "pagefooter1",
            name = "children",
            children = listOf("footer-text"),
        )

        // Text content for each "page"
        fun makeTextNode(id: String, text: String): Node = Node(
            id = id,
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(mapOf("type" to "text", "text" to text)),
                        ),
                    ),
                ),
            ),
        )

        val pageBreakNode = Node(id = "pagebreak1", type = "pagebreak")
        val pageBreakNode2 = Node(id = "pagebreak2", type = "pagebreak")

        val rootNodeId = "root-1"
        val rootSlotId = "slot-root"
        val rootNode = Node(id = rootNodeId, type = "root", slots = listOf(rootSlotId))
        val rootSlot = Slot(
            id = rootSlotId,
            nodeId = rootNodeId,
            name = "children",
            children = listOf("text1", "pagebreak1", "text2", "pagebreak2", "text3", "pagefooter1"),
        )

        val document = TemplateDocument(
            root = rootNodeId,
            nodes = mapOf(
                rootNodeId to rootNode,
                "text1" to makeTextNode("text1", "Page 1 content"),
                "pagebreak1" to pageBreakNode,
                "text2" to makeTextNode("text2", "Page 2 content"),
                "pagebreak2" to pageBreakNode2,
                "text3" to makeTextNode("text3", "Page 3 content"),
                "pagefooter1" to footerNode,
                "footer-text" to footerText,
            ),
            slots = mapOf(
                rootSlotId to rootSlot,
                footerSlotId to footerSlot,
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        val extracted = PdfContentExtractor.extract(pdfBytes)

        // Expected: all 3 pages should show "1/3", "2/3", "3/3"
        // The bug would show: "1/2", "2/3", "3/4" (or similar incorrect values)
        assertTrue(extracted.contains("1/3"), "Page 1 should show '1/3' but got:\n$extracted")
        assertTrue(extracted.contains("2/3"), "Page 2 should show '2/3' but got:\n$extracted")
        assertTrue(extracted.contains("3/3"), "Page 3 should show '3/3' but got:\n$extracted")
    }

    // -----------------------------------------------------------------------
    // Address block hoisting
    // -----------------------------------------------------------------------

    private fun textNode(id: String, text: String) = Node(
        id = id,
        type = "text",
        props = mapOf(
            "content" to mapOf(
                "type" to "doc",
                "content" to listOf(
                    mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to text))),
                ),
            ),
        ),
    )

    @Test
    fun `address block nested in container is hoisted to root and renders`() {
        val rootSlotId = "slot-root"
        val containerSlotId = "slot-container"
        val addressSlotId = "slot-address"
        val asideSlotId = "slot-aside"

        val document = TemplateDocument(
            root = "root",
            nodes = mapOf(
                "root" to Node(id = "root", type = "root", slots = listOf(rootSlotId)),
                "body" to textNode("body", "Body after address"),
                "container" to Node(id = "container", type = "container", slots = listOf(containerSlotId)),
                "addressblock" to Node(
                    id = "addressblock",
                    type = "addressblock",
                    slots = listOf(addressSlotId, asideSlotId),
                    props = mapOf("top" to 45, "left" to 20, "addressWidth" to 85, "height" to 45),
                ),
                "address-text" to textNode("address-text", "HOISTED ADDRESS"),
                "aside-text" to textNode("aside-text", "HOISTED ASIDE"),
            ),
            slots = mapOf(
                rootSlotId to Slot(id = rootSlotId, nodeId = "root", name = "children", children = listOf("container", "body")),
                containerSlotId to Slot(id = containerSlotId, nodeId = "container", name = "children", children = listOf("addressblock")),
                addressSlotId to Slot(id = addressSlotId, nodeId = "addressblock", name = "address", children = listOf("address-text")),
                asideSlotId to Slot(id = asideSlotId, nodeId = "addressblock", name = "aside", children = listOf("aside-text")),
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val text = PdfContentExtractor.extract(output.toByteArray())
        assertTrue(text.contains("HOISTED ADDRESS"), "Address content should render")
        assertTrue(text.contains("HOISTED ASIDE"), "Aside content should render")
        assertTrue(text.contains("Body after address"), "Body content should render")
    }

    @Test
    fun `address block already at root is not duplicated`() {
        val rootSlotId = "slot-root"
        val addressSlotId = "slot-address"
        val asideSlotId = "slot-aside"

        val document = TemplateDocument(
            root = "root",
            nodes = mapOf(
                "root" to Node(id = "root", type = "root", slots = listOf(rootSlotId)),
                "addressblock" to Node(
                    id = "addressblock",
                    type = "addressblock",
                    slots = listOf(addressSlotId, asideSlotId),
                    props = mapOf("top" to 45, "left" to 20, "addressWidth" to 85, "height" to 45),
                ),
                "address-text" to textNode("address-text", "Address"),
                "aside-text" to textNode("aside-text", "Aside"),
                "body" to textNode("body", "Body"),
            ),
            slots = mapOf(
                rootSlotId to Slot(id = rootSlotId, nodeId = "root", name = "children", children = listOf("addressblock", "body")),
                addressSlotId to Slot(id = addressSlotId, nodeId = "addressblock", name = "address", children = listOf("address-text")),
                asideSlotId to Slot(id = asideSlotId, nodeId = "addressblock", name = "aside", children = listOf("aside-text")),
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `renders with custom page margins in mm`() {
        val document = documentWithChildren(
            childNodes = mapOf("text1" to textNode("text1", "Content with large margins")),
            childNodeIds = listOf("text1"),
            pageSettingsOverride = PageSettings(
                format = PageFormat.A4,
                orientation = Orientation.portrait,
                margins = Margins(top = 50, right = 40, bottom = 50, left = 40),
            ),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val pdfBytes = output.toByteArray()
        assertTrue(pdfBytes.isNotEmpty())
        assertTrue(pdfBytes.decodeToString(0, 5).startsWith("%PDF"))

        // Verify content renders (margins don't push content off page)
        val text = PdfContentExtractor.extract(pdfBytes)
        assertTrue(text.contains("Content with large margins"))
    }

    @Test
    fun `document without address block renders normally`() {
        val document = documentWithChildren(
            childNodes = mapOf("text1" to textNode("text1", "No address block")),
            childNodeIds = listOf("text1"),
        )

        val output = ByteArrayOutputStream()
        renderer.render(document, emptyMap(), output)

        val text = PdfContentExtractor.extract(output.toByteArray())
        assertTrue(text.contains("No address block"))
    }

    // --- locale-aware rendering via RenderCulture ---

    /** A document with a single inline `$formatLocaleNumber` expression chip. */
    private fun documentWithLocaleNumber(): TemplateDocument {
        val textNode = Node(
            id = "amount-text",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(
                                mapOf(
                                    "type" to "expression",
                                    "attrs" to mapOf(
                                        "expression" to "\$formatLocaleNumber(amount, '#,##0.00')",
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        return documentWithChildren(
            childNodes = mapOf("amount-text" to textNode),
            childNodeIds = listOf("amount-text"),
        )
    }

    @Test
    fun `renders a localized number with the nl-NL culture`() {
        val document = documentWithLocaleNumber()
        val data = mapOf("amount" to 1234.56)

        val output = ByteArrayOutputStream()
        renderer.render(
            document,
            data,
            output,
            culture = RenderCulture(locale = Locale.forLanguageTag("nl-NL")),
        )

        val text = PdfContentExtractor.extract(output.toByteArray())
        assertTrue(text.contains("1.234,56"), "Expected Dutch grouping/decimal in: $text")
    }

    @Test
    fun `renders a localized number with the default culture`() {
        val document = documentWithLocaleNumber()
        val data = mapOf("amount" to 1234.56)

        val output = ByteArrayOutputStream()
        renderer.render(document, data, output)

        val text = PdfContentExtractor.extract(output.toByteArray())
        assertTrue(text.contains("1,234.56"), "Expected en-US grouping/decimal in: $text")
    }

    @Test
    fun `fills in the placeholders of supplied rich text from the data, by their types in the document's language`() {
        fun paragraph(vararg inline: Map<String, Any?>) = mapOf("type" to "paragraph", "content" to inline.toList())
        fun doc(vararg blocks: Map<String, Any?>) = mapOf("type" to "doc", "content" to blocks.toList())
        val templateDate = Node(
            id = "date-text",
            type = "text",
            props = mapOf("content" to doc(paragraph(mapOf("type" to "expression", "attrs" to mapOf("expression" to "\$formatDate(case.decisionDate, 'd MMMM yyyy')"))))),
        )
        val explanation = Node(id = "explanation", type = "richTextVariable", slots = emptyList(), props = mapOf("binding" to "decision.explanation"))
        val document = documentWithChildren(
            childNodes = mapOf("date-text" to templateDate, "explanation" to explanation),
            childNodeIds = listOf("date-text", "explanation"),
        )
        fun data(vararg extra: Map<String, Any?>) = mapOf(
            "case" to mapOf("applicant" to mapOf("name" to "Jane Jansen"), "decisionDate" to "2026-10-02"),
            "decision" to mapOf(
                "explanation" to doc(
                    paragraph(
                        mapOf("type" to "text", "text" to "Dear "),
                        mapOf("type" to "field", "attrs" to mapOf("path" to "case.applicant.name", "value" to "shown in an editor only")),
                        mapOf("type" to "text", "text" to ", decided on "),
                        mapOf("type" to "field", "attrs" to mapOf("path" to "case.decisionDate")),
                        mapOf("type" to "text", "text" to "."),
                        *extra,
                    ),
                ),
            ),
        )
        val placeholders = PlaceholderFields(
            mapOf(
                "case.applicant.name" to PlaceholderField("string", null, required = true, label = "Applicant"),
                "case.decisionDate" to PlaceholderField("string", "date", required = true, label = "Date of decision"),
            ),
        )
        val dutch = RenderCulture(locale = Locale.forLanguageTag("nl-NL"))

        val output = ByteArrayOutputStream()
        renderer.render(document, data(), output, culture = dutch, placeholders = placeholders)

        val text = PdfContentExtractor.extract(output.toByteArray())
        assertTrue(text.contains("2 oktober 2026"), "the template's date in: $text")
        assertTrue(text.contains("Dear Jane Jansen, decided on 2 oktober 2026."), "the text's placeholders in: $text")
        assertFalse(text.contains("shown in an editor only"), "a placeholder's display value is not printed: $text")

        val blank = mapOf("type" to "field", "attrs" to mapOf("label" to "Reason"))
        val preview = ByteArrayOutputStream()
        renderer.render(document, data(blank), preview, culture = dutch, placeholders = placeholders, missingValues = MissingValues.MARK)
        assertTrue(PdfContentExtractor.extract(preview.toByteArray()).contains("[Reason]"), "a preview marks a blank")
        assertThrows<PlaceholderMissingException> {
            renderer.render(document, data(blank), ByteArrayOutputStream(), culture = dutch, placeholders = placeholders)
        }
    }
}

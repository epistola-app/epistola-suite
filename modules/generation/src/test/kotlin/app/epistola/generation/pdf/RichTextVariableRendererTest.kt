// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.generation.ProseMirrorConverter
import app.epistola.generation.expression.CompositeExpressionEvaluator
import app.epistola.generation.expression.JsonataEvaluator
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRef
import com.itextpdf.layout.element.AbstractElement
import com.itextpdf.layout.element.Div
import com.itextpdf.layout.element.IElement
import com.itextpdf.layout.element.ListItem
import com.itextpdf.layout.element.Text
import com.itextpdf.layout.properties.Property
import com.itextpdf.layout.properties.UnitValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import com.itextpdf.layout.element.List as PdfList

class RichTextVariableRendererTest {
    private val evaluator = CompositeExpressionEvaluator(jsonataEvaluator = JsonataEvaluator())
    private val fontCache = FontCache(pdfaCompliant = false)
    private val converter = ProseMirrorConverter(evaluator)
    private val renderer = RichTextVariableRenderer()

    private fun docWith(node: Node): TemplateDocument = TemplateDocument(
        modelVersion = 1,
        root = "n-root",
        nodes = mapOf(
            "n-root" to Node(id = "n-root", type = "root", slots = listOf("s-root")),
            node.id to node,
        ),
        slots = mapOf(
            "s-root" to Slot(id = "s-root", nodeId = "n-root", name = "children", children = listOf(node.id)),
        ),
        themeRef = ThemeRef.Inherit,
    )

    private fun contextWith(data: Map<String, Any?>, doc: TemplateDocument) = RenderContext(
        data = data,
        expressionEvaluator = evaluator,
        proseMirrorConverter = converter,
        fontCache = fontCache,
        document = doc,
    )

    @Test
    fun `renders empty Div when binding is missing`() {
        val node = Node(id = "n-rt", type = "richTextVariable", slots = emptyList(), props = mapOf("binding" to ""))
        val doc = docWith(node)
        val result = renderer.render(node, doc, contextWith(emptyMap(), doc), NodeRendererRegistry(emptyMap()))
        assertEquals(1, result.size)
        val div = assertIs<Div>(result[0])
        assertTrue(div.children.isEmpty(), "expected empty Div when binding is empty")
    }

    @Test
    fun `renders block elements when binding resolves to a doc`() {
        val node = Node(
            id = "n-rt",
            type = "richTextVariable",
            slots = emptyList(),
            props = mapOf("binding" to "bio"),
            styles = mapOf("listItemSpacing" to "1sp"),
        )
        val doc = docWith(node)
        val data: Map<String, Any?> = mapOf(
            "bio" to mapOf(
                "type" to "doc",
                "content" to listOf(
                    mapOf(
                        "type" to "paragraph",
                        "content" to listOf(
                            mapOf("type" to "text", "text" to "Hello "),
                            mapOf("type" to "text", "text" to "world", "marks" to listOf(mapOf("type" to "strong"))),
                        ),
                    ),
                    mapOf(
                        "type" to "bullet_list",
                        "content" to listOf("first", "second").map { value ->
                            mapOf(
                                "type" to "list_item",
                                "content" to listOf(
                                    mapOf(
                                        "type" to "paragraph",
                                        "content" to listOf(mapOf("type" to "text", "text" to value)),
                                    ),
                                ),
                            )
                        },
                    ),
                ),
            ),
        )

        val result = renderer.render(node, doc, contextWith(data, doc), NodeRendererRegistry(emptyMap()))
        assertEquals(1, result.size)
        val div = assertIs<Div>(result[0])
        // Expect a paragraph and a list (2 block children) under the Div.
        assertEquals(2, div.children.size, "expected paragraph + list inside Div")
        val list = assertIs<PdfList>(div.children[1])
        val margins = list.children.map {
            assertIs<ListItem>(it).getProperty<UnitValue>(Property.MARGIN_BOTTOM).value
        }
        assertEquals(listOf(4f, 0f), margins)
    }

    @Test
    fun `renders empty Div when binding resolves to a non-doc value`() {
        val node = Node(
            id = "n-rt",
            type = "richTextVariable",
            slots = emptyList(),
            props = mapOf("binding" to "name"),
        )
        val doc = docWith(node)
        val data: Map<String, Any?> = mapOf("name" to "plain string, not a doc")
        val result = renderer.render(node, doc, contextWith(data, doc), NodeRendererRegistry(emptyMap()))
        assertEquals(1, result.size)
        val div = assertIs<Div>(result[0])
        assertTrue(div.children.isEmpty(), "expected empty Div for non-doc binding values")
    }

    @Test
    fun `prints supplied text as written, without evaluating braces in it`() {
        // #1564: the text a client sends is data, so `{{secret}}` must not read the document's data.
        val typed = "Hi {{secret}} / {{1+1}}"
        val bio = docOf(
            paragraph(text(typed)),
            mapOf("type" to "heading", "attrs" to mapOf("level" to 2), "content" to listOf(text(typed))),
            mapOf("type" to "bullet_list", "content" to listOf(mapOf("type" to "list_item", "content" to listOf(paragraph(text(typed)))))),
        )

        val div = renderBio(mapOf("secret" to "S3CRET", "bio" to bio))

        assertEquals(listOf(typed, typed, typed), div.children.map { textOf(it) })
    }

    @Test
    fun `leaves out an expression node in supplied text, which its schema does not allow`() {
        val bio = docOf(paragraph(text("Hi "), mapOf("type" to "expression", "attrs" to mapOf("expression" to "secret")), text("!")))

        val div = renderBio(mapOf("secret" to "S3CRET", "bio" to bio))

        assertEquals("Hi !", textOf(div.children.single()))
    }

    private fun renderBio(data: Map<String, Any?>): Div {
        val node = Node(id = "n-rt", type = "richTextVariable", slots = emptyList(), props = mapOf("binding" to "bio"))
        val doc = docWith(node)
        return assertIs<Div>(renderer.render(node, doc, contextWith(data, doc), NodeRendererRegistry(emptyMap())).single())
    }

    private fun docOf(vararg blocks: Map<String, Any>) = mapOf("type" to "doc", "content" to blocks.toList())

    private fun paragraph(vararg inline: Map<String, Any>) = mapOf("type" to "paragraph", "content" to inline.toList())

    private fun text(value: String) = mapOf("type" to "text", "text" to value)

    /** The text [element] shows: its own, or that of the elements inside it. */
    private fun textOf(element: IElement): String = when (element) {
        is Text -> element.text
        is AbstractElement<*> -> element.children.joinToString("") { textOf(it) }
        else -> ""
    }
}

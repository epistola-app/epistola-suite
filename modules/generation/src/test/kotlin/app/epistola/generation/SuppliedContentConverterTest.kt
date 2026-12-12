// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation

import app.epistola.generation.expression.CompositeExpressionEvaluator
import app.epistola.generation.expression.JsonataEvaluator
import app.epistola.generation.pdf.BookmarkEntry
import app.epistola.generation.pdf.FontCache
import com.itextpdf.layout.element.Div
import com.itextpdf.layout.element.IElement
import com.itextpdf.layout.element.Paragraph
import com.itextpdf.layout.element.Text
import kotlin.test.Test
import kotlin.test.assertEquals
import com.itextpdf.layout.element.List as PdfList

/**
 * Rich text a caller supplies is data (#1564): [ProseMirrorConverter.forSuppliedContent] prints its
 * `{{…}}` and drops its `expression` nodes in every shape of content, while the converter an author's
 * template text goes through keeps evaluating.
 */
class SuppliedContentConverterTest {
    private val converter = ProseMirrorConverter(CompositeExpressionEvaluator(jsonataEvaluator = JsonataEvaluator()))
    private val supplied = converter.forSuppliedContent()
    private val fontCache = FontCache(pdfaCompliant = false)
    private val data: Map<String, Any?> = mapOf("secret" to "S3CRET", "name" to "Ada")

    private fun text(value: String) = mapOf("type" to "text", "text" to value)

    private fun expression(value: String) = mapOf("type" to "expression", "attrs" to mapOf("expression" to value))

    private fun paragraph(vararg inline: Map<String, Any>) = mapOf("type" to "paragraph", "content" to inline.toList())

    private fun doc(vararg blocks: Map<String, Any>) = mapOf("type" to "doc", "content" to blocks.toList())

    private fun plain(element: IElement): String = when (element) {
        is Text -> element.text
        is Paragraph -> element.children.joinToString("") { plain(it) }
        is PdfList -> element.children.joinToString("\n") { plain(it) }
        is Div -> element.children.joinToString("\n") { plain(it) }
        else -> ""
    }

    private fun render(converter: ProseMirrorConverter, doc: Map<String, Any>, bookmarks: MutableList<BookmarkEntry>? = null): String = converter
        .convert(doc, data, emptyMap(), fontCache, emptyMap(), bookmarks)
        .joinToString("\n") { plain(it) }

    @Test
    fun `a paragraph prints its braces as typed`() {
        assertEquals("Hi {{secret}} / {{1+1}}", render(supplied, doc(paragraph(text("Hi {{secret}} / {{1+1}}")))))
    }

    @Test
    fun `a list item prints its braces as typed`() {
        val item = mapOf("type" to "list_item", "content" to listOf(paragraph(text("{{secret}}"))))
        val list = mapOf("type" to "bullet_list", "content" to listOf(item))
        assertEquals("{{secret}}", render(supplied, doc(list)))
    }

    @Test
    fun `an ordered list item prints its braces as typed`() {
        val item = mapOf("type" to "list_item", "content" to listOf(paragraph(text("{{1+1}}"))))
        val list = mapOf("type" to "ordered_list", "content" to listOf(item))
        assertEquals("{{1+1}}", render(supplied, doc(list)))
    }

    @Test
    fun `either side of a hard break prints its braces as typed`() {
        val hardBreak = mapOf("type" to "hard_break")
        val lines = render(supplied, doc(paragraph(text("{{secret}}"), hardBreak, text("{{1+1}}"))))
        assertEquals("{{secret}}\n{{1+1}}", lines)
    }

    @Test
    fun `a heading prints its braces as typed and its bookmark carries them too`() {
        val heading = mapOf("type" to "heading", "attrs" to mapOf("level" to 1), "content" to listOf(text("About {{secret}}")))
        val bookmarks = mutableListOf<BookmarkEntry>()

        assertEquals("About {{secret}}", render(supplied, doc(heading), bookmarks))
        assertEquals(listOf("About {{secret}}"), bookmarks.map { it.title })
    }

    @Test
    fun `an expression node in supplied content is dropped, not evaluated`() {
        val rendered = render(supplied, doc(paragraph(text("Dear "), expression("secret"), text("!"))))
        assertEquals("Dear !", rendered)
    }

    @Test
    fun `an expression node in a supplied heading is dropped from the bookmark too`() {
        val heading = mapOf("type" to "heading", "attrs" to mapOf("level" to 1), "content" to listOf(text("Hi "), expression("secret")))
        val bookmarks = mutableListOf<BookmarkEntry>()

        render(supplied, doc(heading), bookmarks)

        assertEquals(listOf("Hi"), bookmarks.map { it.title })
    }

    @Test
    fun `marks and structure of supplied content are kept`() {
        val bold = mapOf("type" to "text", "text" to "bold {{x}}", "marks" to listOf(mapOf("type" to "strong")))
        val rendered = converter.forSuppliedContent().convert(doc(paragraph(bold)), data, emptyMap(), fontCache)

        assertEquals(1, rendered.size)
        assertEquals("bold {{x}}", plain(rendered.single()))
    }

    @Test
    fun `a template's own text still evaluates its field references and expressions`() {
        assertEquals("Hi Ada / 2", render(converter, doc(paragraph(text("Hi {{name}} / {{1+1}}")))))
        assertEquals("Dear Ada", render(converter, doc(paragraph(text("Dear "), expression("name")))))
    }

    @Test
    fun `asking a supplied-content converter again returns the same one`() {
        assertEquals(supplied, supplied.forSuppliedContent())
    }
}

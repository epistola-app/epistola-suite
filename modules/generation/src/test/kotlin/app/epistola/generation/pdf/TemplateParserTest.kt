// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import kotlin.test.Test
import kotlin.test.assertEquals

class TemplateParserTest {

    private fun documentWithText(vararg blocks: Map<String, Any?>): TemplateDocument = TemplateDocument(
        root = "root",
        nodes = mapOf(
            "root" to Node(id = "root", type = "root", slots = listOf("slot-root")),
            "text" to Node(id = "text", type = "text", props = mapOf("content" to mapOf("type" to "doc", "content" to blocks.toList()))),
        ),
        slots = mapOf("slot-root" to Slot(id = "slot-root", nodeId = "root", name = "children", children = listOf("text"))),
    )

    private fun paragraph(vararg inline: Map<String, Any?>): Map<String, Any?> = mapOf("type" to "paragraph", "content" to inline.toList())

    private fun text(value: String, marks: List<Map<String, Any?>>? = null): Map<String, Any?> = buildMap {
        put("type", "text")
        put("text", value)
        if (marks != null) put("marks", marks)
    }

    private fun expression(raw: String, marks: List<Map<String, Any?>>? = null): Map<String, Any?> = buildMap {
        put("type", "expression")
        put("attrs", mapOf("expression" to raw))
        if (marks != null) put("marks", marks)
    }

    @Suppress("UNCHECKED_CAST")
    private fun TemplateDocument.textBlocks(): List<Map<String, Any?>> = (nodes.getValue("text").props!!["content"] as Map<String, Any?>)["content"] as List<Map<String, Any?>>

    @Test
    fun `splits braces in text into expression nodes`() {
        val split = TemplateParser.parse(documentWithText(paragraph(text("Dear {{name}}, you owe {{amount}}."))))

        assertEquals(
            listOf(paragraph(text("Dear "), expression("name"), text(", you owe "), expression("amount"), text("."))),
            split.textBlocks(),
        )
    }

    @Test
    fun `an expression split from marked text keeps its marks`() {
        val bold = listOf(mapOf("type" to "strong"))

        val split = TemplateParser.parse(documentWithText(paragraph(text("Hi {{name}}", bold))))

        assertEquals(listOf(paragraph(text("Hi ", bold), expression("name", bold))), split.textBlocks())
    }

    @Test
    fun `splits text inside lists and headings`() {
        val heading = mapOf("type" to "heading", "attrs" to mapOf("level" to 1), "content" to listOf(text("{{title}}")))
        val list = mapOf(
            "type" to "bullet_list",
            "content" to listOf(mapOf("type" to "list_item", "content" to listOf(paragraph(text("{{item}}"))))),
        )

        val split = TemplateParser.parse(documentWithText(heading, list))

        assertEquals(
            listOf(
                heading + ("content" to listOf(expression("title"))),
                mapOf(
                    "type" to "bullet_list",
                    "content" to listOf(mapOf("type" to "list_item", "content" to listOf(paragraph(expression("item"))))),
                ),
            ),
            split.textBlocks(),
        )
    }

    @Test
    fun `leaves text without a complete expression alone`() {
        val document = documentWithText(paragraph(text("Braces {{}} and {{ open")), paragraph(expression("name")))

        assertEquals(document, TemplateParser.parse(document))
    }
}

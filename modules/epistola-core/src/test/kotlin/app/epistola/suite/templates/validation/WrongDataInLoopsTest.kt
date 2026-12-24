// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.validation

import app.epistola.generation.marking.DataMarking
import app.epistola.generation.pdf.DirectPdfRenderer
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Data that breaks a data contract, all the way into the components that repeat over it: what the
 * contract finds wrong has to come out at the right item (contract ADR 0013).
 */
class WrongDataInLoopsTest {
    private val objectMapper = ObjectMapper()
    private val validator = JsonSchemaValidator(objectMapper)

    private fun json(text: String): ObjectNode = objectMapper.readValue(text, ObjectNode::class.java)

    private class Doc {
        val nodes = mutableMapOf<String, Node>()
        val slots = mutableMapOf<String, Slot>()

        fun node(type: String, props: Map<String, Any?>, vararg children: Pair<String, List<String>>): String = "n${nodes.size}-$type".also { id ->
            nodes[id] = Node(id, type, children.map { (name, ids) -> "$id-$name".also { slots[it] = Slot(it, id, name, ids) } }, props = props)
        }

        fun text(content: String) = node("text", mapOf("content" to mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to content)))))))

        fun repeat(type: String, expression: String, vararg body: String) = node(type, mapOf("expression" to mapOf("raw" to expression), "itemAlias" to "item"), "body" to body.toList())

        fun table(expression: String, vararg columns: Pair<String, String>) = node(
            "datatable",
            mapOf("expression" to mapOf("raw" to expression), "itemAlias" to "item"),
            "columns" to columns.map { (header, value) -> node("datatable-column", mapOf("header" to header, "width" to 50), "body" to listOf(text(value))) },
        )
    }

    private fun pdf(contract: ObjectNode, data: String, markUsage: Boolean = false, content: Doc.() -> List<String>): ByteArray {
        val doc = Doc()
        val children = doc.content()
        val root = doc.node("root", emptyMap(), "children" to children)
        val supplied = json(data)
        val marking = DataMarking(TemplateDataFaults(validator).find(contract.selfContained(), supplied), markUsage)

        @Suppress("UNCHECKED_CAST")
        val values = objectMapper.convertValue(supplied, Map::class.java) as Map<String, Any?>
        return ByteArrayOutputStream().also { DirectPdfRenderer().render(TemplateDocument(root = root, nodes = doc.nodes, slots = doc.slots), values, it, dataMarking = marking) }.toByteArray()
    }

    private val contract = json(
        """
        {"type": "object", "required": ["lines"], "properties": {"lines": {"type": "array", "minItems": 1, "maxItems": 3, "items": {
          "type": "object", "required": ["name", "price"], "properties": {"name": {"type": "string"}, "price": {"type": "number", "minimum": 0}}}}}}
        """,
    )

    /** What a loop, a list and a table each show for [lines], by component. */
    private fun shown(lines: String?): Map<String, String> = mapOf<String, Doc.() -> List<String>>(
        "loop" to { listOf(repeat("loop", "lines", text("Line {{item.name}} costs {{item.price}}."))) },
        "datalist" to { listOf(repeat("datalist", "lines", text("Line {{item.name}} costs {{item.price}}."))) },
        "datatable" to { listOf(table("lines", "Name" to "Line {{item.name}}", "Price" to "costs {{item.price}}.")) },
    ).mapValues { (_, content) ->
        PdfDocument(PdfReader(ByteArrayInputStream(pdf(contract, if (lines == null) "{}" else """{"lines": $lines}""", content = content)))).use { doc ->
            (1..doc.numberOfPages).joinToString(" ") { PdfTextExtractor.getTextFromPage(doc.getPage(it)) }
        }.replace(Regex("\\s+"), " ").replace(" .", ".")
    }

    private fun assertShown(lines: String?, vararg expected: String, rows: Int) = shown(lines).forEach { (component, text) ->
        assertThat(text).`as`("$component of $lines").contains(*expected)
        assertThat(Regex("Line ").findAll(text).count()).`as`("rows of $component of $lines").isEqualTo(rows)
    }

    @Test
    fun `complete lines carry no marking`() = shown("""[{"name": "Lamp", "price": 5}]""").forEach { (component, text) ->
        assertThat(text).`as`(component).contains("Line Lamp costs 5.").doesNotContain("missing", "invalid")
    }

    @Test
    fun `something other than a list gives one row, marked invalid`() {
        for (wrong in listOf("\"abc\"", "7", "true", """{"name": "Lamp", "price": 5}""")) {
            assertShown(wrong, "Line invalid: lines costs invalid: lines.", rows = 1)
        }
    }

    @Test
    fun `no list, null and too short a list give one row, marked missing`() {
        assertShown(null, "1 more item needed in lines", "Line missing: lines[0].name costs missing: lines[0].price.", rows = 1)
        assertShown("null", "missing: lines", "Line missing: lines", rows = 1)
        assertShown("[]", "1 more item needed in lines", "Line missing: lines[0].name costs missing: lines[0].price.", rows = 1)
    }

    @Test
    fun `an item of the wrong type is marked invalid in its own row, and a null one missing`() {
        assertShown("""[{"name": "Lamp", "price": 5}, "abc"]""", "Line Lamp costs 5.", "Line invalid: lines[1] costs invalid: lines[1].", rows = 2)
        assertShown("""[{"name": "Lamp", "price": 5}, null]""", "Line Lamp costs 5.", "Line missing: lines[1].name costs missing: lines[1].price.", rows = 2)
    }

    @Test
    fun `a wrong and a missing member are marked in their own cell`() {
        assertShown("""[{"name": "Lamp", "price": "a lot"}, {"price": -1}]""", "Line Lamp costs a lot invalid: lines[0].price.", "Line missing: lines[1].name costs -1 invalid: lines[1].price.", rows = 2)
    }

    @Test
    fun `more items than allowed all show, with the list marked`() {
        assertShown("""[{"name": "A", "price": 1}, {"name": "B", "price": 2}, {"name": "C", "price": 3}, {"name": "D", "price": 4}]""", "invalid: lines", "Line A costs 1.", "Line D costs 4.", rows = 4)
    }

    private fun textOf(contract: String, data: String, content: Doc.() -> List<String>): String = PdfDocument(PdfReader(ByteArrayInputStream(pdf(json(contract), data, content = content)))).use { PdfTextExtractor.getTextFromPage(it.getPage(1)) }.replace(Regex("\\s+"), " ")

    @Test
    fun `an item a loop builds itself is marked in the cell that is at fault only`() {
        val data = """{"lines": [{"name": "Lamp", "price": 5}, {"name": "Desk"}]}"""
        val text = textOf(contract.toString(), data) { listOf(repeat("loop", "lines.{'n': name, 'p': price}", text("Line {{item.n}} costs {{item.p}}"))) }
        assertThat(text).contains("Line Lamp costs 5", "Line Desk costs missing: lines[1].price").doesNotContain("Example item")
        assertThat(Regex("Line ").findAll(text).count()).isEqualTo(2)
    }

    @Test
    fun `a total over everything in an object is not shown while a part is missing`() {
        val costs = """{"type": "object", "properties": {"costs": {"type": "object", "required": ["rent", "tax"]}}}"""
        val total = "Total {{${'$'}sum(costs.*)}}"
        assertThat(textOf(costs, """{"costs": {"rent": 100}}""") { listOf(text(total)) }).contains("Total missing: costs.tax").doesNotContain("100")
        assertThat(textOf(costs, """{"costs": {"rent": 100, "tax": 21}}""") { listOf(text(total)) }).contains("Total 121")
    }

    @Test
    fun `an item that is there shows although its list is too short`() {
        val contacts = """{"type": "object", "properties": {"contacts": {"type": "array", "minItems": 2}}}"""
        val text = textOf(contacts, """{"contacts": [{"name": "Ann"}]}""") { listOf(text("Dear {{contacts[0].name}} and {{contacts[1].name}}")) }
        assertThat(text).contains("Dear Ann and missing: contacts")
    }
}

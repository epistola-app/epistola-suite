// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.generation.marking.DataFault
import app.epistola.generation.marking.DataMarking
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import com.itextpdf.kernel.geom.Rectangle
import com.itextpdf.kernel.geom.Vector
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.EventType
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData
import com.itextpdf.kernel.pdf.canvas.parser.data.PathRenderInfo
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A marked preview, by the rules and the tables of contract ADR 0013. */
class DataMarkingRenderTest {
    // region a small way to write templates

    private class Doc {
        val nodes = mutableMapOf<String, Node>()
        val slots = mutableMapOf<String, Slot>()
        private var next = 0

        fun node(type: String, props: Map<String, Any?> = emptyMap(), vararg children: Pair<String, List<String>>): String {
            val id = "n${next++}"
            nodes[id] = Node(
                id = id,
                type = type,
                props = props,
                slots = children.map { (name, ids) -> "$id-$name".also { slots[it] = Slot(id = it, nodeId = id, name = name, children = ids) } },
            )
            return id
        }

        fun text(content: String) = inline(mapOf("type" to "text", "text" to content))

        fun inline(vararg content: Map<String, Any?>) = node("text", mapOf("content" to mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to content.toList())))))

        fun conditional(condition: String, body: List<String>, otherwise: List<String>? = null) = node("conditional", mapOf("condition" to mapOf("raw" to condition)), "body" to body, *listOfNotNull(otherwise?.let { "else" to it }).toTypedArray())

        fun loop(type: String, expression: String, vararg body: String) = node(type, mapOf("expression" to mapOf("raw" to expression), "itemAlias" to "item"), "body" to body.toList())

        fun table(expression: String, vararg columns: Pair<String, String>) = node(
            "datatable",
            mapOf("expression" to mapOf("raw" to expression), "itemAlias" to "item"),
            "columns" to columns.map { (header, value) -> node("datatable-column", mapOf("header" to header, "width" to 50), "body" to listOf(text(value))) },
        )

        fun build(children: List<String>): TemplateDocument {
            val root = node("root", emptyMap(), "children" to children)
            return TemplateDocument(root = root, nodes = nodes, slots = slots)
        }
    }

    private class Result(val pdf: ByteArray) {
        /** The space the extraction sees in a label's padding is dropped before punctuation. */
        val text: String = PdfContentExtractor.extract(pdf).replace(Regex(" ([.,])"), "$1")
        private val marked: List<Pair<MarkStyle, String>> = markedText(pdf)

        /** What stands on the background of [style], without the legend. */
        fun on(style: MarkStyle): String = marked.filter { it.first == style }.joinToString("") { it.second }.replace(style.meaning, "").replace(Regex("\\s+"), " ").trim()
    }

    private fun render(data: Map<String, Any?>, marking: DataMarking?, pdfa: Boolean = false, build: Doc.() -> List<String>): Result {
        val doc = Doc()
        val output = ByteArrayOutputStream()
        val renderer = DirectPdfRenderer(parameterSchemaProvider = { node, _ ->
            @Suppress("UNCHECKED_CAST")
            node.props?.get("parameterSchemaSnapshot") as? Map<String, Any?>
        })
        renderer.render(doc.build(doc.build()), data, output, pdfaCompliant = pdfa, dataMarking = marking)
        return Result(output.toByteArray())
    }

    private fun missing(vararg pointers: String) = DataMarking(pointers.map { DataFault(it, DataFault.Kind.MISSING) })
    private fun invalid(vararg pointers: String) = DataMarking(pointers.map { DataFault(it, DataFault.Kind.INVALID) })
    private fun tooFew(pointer: String, count: Int) = DataMarking(listOf(DataFault(pointer, DataFault.Kind.MISSING, DataFault.Lacking.Items(count))))
    private val used = DataMarking(markUsage = true)

    // endregion

    // region missing

    @Test
    fun `a missing value shows its marking, inside the text and as an expression`() {
        val result = render(emptyMap(), missing("/customer", "/date")) {
            listOf(text("Dear {{customer.name}},"), inline(mapOf("type" to "expression", "attrs" to mapOf("expression" to "\$formatDate(date, 'dd-MM-yyyy')"))))
        }
        assertContains(result.text, "Dear missing: customer.name,")
        assertContains(result.text, "missing: date")
        assertContains(result.on(MarkStyle.MISSING), "customer.name")
    }

    @Test
    fun `an absent optional value is not marked`() {
        val result = render(mapOf("name" to "Ann"), missing("/other")) { listOf(text("Dear {{name}} {{nickname}}.")) }
        assertContains(result.text, "Dear Ann")
        assertFalse("missing: " in result.text)
    }

    @Test
    fun `a null, an empty text and an item that are missing are marked`() {
        val data = mapOf("a" to null, "b" to "", "list" to listOf("x", null))
        val result = render(data, missing("/a", "/b", "/list/1")) { listOf(text("{{a}} {{b}} {{\$join(list, ', ')}}")) }
        assertContains(result.text, "missing: a")
        assertContains(result.text, "missing: b")
        assertContains(result.text, "missing: list[1]")
    }

    @Test
    fun `a total of which one part is missing is never the total of the others`() {
        val data = mapOf("items" to listOf(mapOf("price" to 100), emptyMap()))
        val result = render(data, missing("/items/1/price")) { listOf(text("Total {{\$sum(items.price)}}.")) }
        assertContains(result.text, "Total missing: items[1].price.")
        assertFalse("100" in result.text)
    }

    @Test
    fun `a list with too few items renders them and one placeholder item`() {
        val data = mapOf("items" to listOf(mapOf("name" to "Lamp")))
        for (type in listOf("loop", "datalist")) {
            val result = render(data, tooFew("/items", 49)) { listOf(loop(type, "items", text("Item {{item.name}}"))) }
            assertContains(result.text, "Item Lamp")
            assertContains(result.text, "49 more items needed in items")
            assertEquals(1, Regex.fromLiteral("Item missing: items[1].name").findAll(result.text).count(), type)
        }
        val table = render(data, tooFew("/items", 1)) { listOf(table("items", "Name" to "{{item.name}}", "Price" to "{{item.price}}")) }
        assertContains(table.text, "Lamp")
        assertContains(table.text, "1 more item needed in items")
        assertContains(table.text, "missing: items[1].name")
        assertContains(table.text, "missing: items[1].price")
    }

    @Test
    fun `a missing list shows one placeholder item, and one inside it`() {
        val result = render(emptyMap(), missing("/items")) { listOf(loop("loop", "items", text("Item {{item.name}}"), node("loop", mapOf("expression" to mapOf("raw" to "item.lines"), "itemAlias" to "line"), "body" to listOf(text("Line {{line}}"))))) }
        assertContains(result.text, "missing: items")
        assertContains(result.text, "Item missing: items")
        assertContains(result.text, "Line missing: items")
    }

    @Test
    fun `an item that is missing is marked once, in its own place`() {
        val data = mapOf("items" to listOf(mapOf("name" to "Lamp"), null, mapOf("price" to 5)))
        val marking = missing("/items/1", "/items/2/name")
        val rows = render(data, marking) { listOf(loop("loop", "items", text("Item {{item.name}}."))) }
        val mapped = render(data, marking) { listOf(loop("loop", "items.name", text("Item {{item}}."))) }
        for (result in listOf(rows, mapped)) {
            listOf("Item Lamp.", "Item missing: items[1].name.", "Item missing: items[2].name.").forEach { assertContains(result.text, it) }
            assertEquals(3, Regex("Item ").findAll(result.text).count())
        }
    }

    @Test
    fun `naming the faults in a lot of data stays within the render's time`() {
        val count = 20_000
        val data = mapOf("items" to List(count) { mapOf("name" to "n$it") })
        val result = render(data, missing(*Array(count) { "/items/$it/price" })) { listOf(text("{{\$sum(items.price)}} {{\$string(items)}}"), table("items[[0..200]]", "Name" to "{{item.name}}")) }
        assertContains(result.text, "and 19995 more")
    }

    @Test
    fun `an empty list the contract allows renders as empty`() {
        val result = render(mapOf("items" to emptyList<Any>()), missing("/other")) { listOf(text("Before"), loop("loop", "items", text("Item"))) }
        assertFalse("Item" in result.text)
        assertFalse("missing: " in result.text)
    }

    @Test
    fun `a condition that cannot be decided shows both outcomes, marked`() {
        val result = render(emptyMap(), missing("/vip")) { listOf(conditional("vip", listOf(text("Body")), listOf(text("Alternative")))) }
        assertContains(result.text, "Shown, conditional on missing: vip")
        assertContains(result.text, "Body")
        assertContains(result.text, "Otherwise, conditional on missing: vip")
        assertContains(result.text, "Alternative")
    }

    @Test
    fun `a missing value the document does not reach is not marked`() {
        val result = render(mapOf("vip" to true), missing("/income")) { listOf(conditional("vip or income > 10", listOf(text("Body")))) }
        assertContains(result.text, "Body")
        assertFalse("missing: income" in result.text)
    }

    @Test
    fun `a barcode of a missing value is a marked box`() {
        val result = render(emptyMap(), missing("/url")) { listOf(node("qrcode", mapOf("value" to mapOf("raw" to "url"), "size" to 120))) }
        assertContains(result.on(MarkStyle.MISSING), "missing: url")
    }

    @Test
    fun `a missing value passed on through a stencil parameter is named by its place in the data`() {
        val result = render(emptyMap(), missing("/customer")) { listOf(stencil("customer.name", "Dear {{params.who}}")) }
        assertContains(result.text, "Dear missing: customer.name")
    }

    // endregion

    // region invalid

    @Test
    fun `an invalid value shows as it was supplied`() {
        val result = render(mapOf("amount" to "12,50", "address" to mapOf("city" to "Delft")), invalid("/amount", "/address")) { listOf(text("Pay {{amount}} at {{address}}")) }
        assertContains(result.text, "12,50 invalid: amount")
        assertContains(result.text, "{\"city\": \"Delft\"} invalid: address")
        assertContains(result.on(MarkStyle.INVALID), "12,50")
    }

    @Test
    fun `a result computed from an invalid value shows when there is one, and else the marking`() {
        val computed = render(mapOf("prices" to listOf(-5, 10)), invalid("/prices/0")) { listOf(text("Total {{\$sum(prices)}}")) }
        assertContains(computed.text, "Total 5 invalid: prices[0]")

        val failed = render(mapOf("prices" to listOf("x", 10)), invalid("/prices/0")) { listOf(text("Total {{\$sum(prices)}}.")) }
        assertContains(failed.text, "Total invalid: prices[0].")
    }

    @Test
    fun `too many items all render, and the list is marked`() {
        val result = render(mapOf("tags" to listOf("a1", "b2", "c3")), invalid("/tags")) { listOf(loop("loop", "tags", text("Tag {{item}}"))) }
        listOf("a1", "b2", "c3").forEach { assertContains(result.text, "Tag $it") }
        assertEquals("invalid: tags", result.on(MarkStyle.INVALID))
    }

    @Test
    fun `something that is not a list gives one placeholder item`() {
        val result = render(mapOf("items" to "abc"), invalid("/items")) { listOf(table("items", "Name" to "{{item.name}}", "All" to "{{item}}")) }
        assertContains(result.text, "Example item, because items is invalid")
        assertEquals(2, Regex.fromLiteral("invalid: items").findAll(result.text).count())
        assertFalse("abc" in result.text)
    }

    @Test
    fun `whatever stands where a list should be, each repeating component shows one item marked as wrong`() {
        for (wrong in listOf("abc", 7, false, mapOf("name" to "Lamp"))) {
            for (type in listOf("loop", "datalist")) {
                val result = render(mapOf("items" to wrong), invalid("/items")) { listOf(loop(type, "items", text("Item {{item.name}}")), text("After")) }
                assertEquals(1, Regex.fromLiteral("Item invalid: items").findAll(result.text).count(), "$type of $wrong")
                assertContains(result.text, "After")
            }
            val table = render(mapOf("items" to wrong), invalid("/items")) { listOf(table("items", "Name" to "{{item.name}}", "Price" to "{{item.price}}")) }
            assertEquals(2, Regex.fromLiteral("invalid: items").findAll(table.text).count(), "table of $wrong")
        }
    }

    @Test
    fun `an item of the wrong type marks its own row and leaves the others alone`() {
        for (wrong in listOf("abc", 7, listOf("x"))) {
            val data = mapOf("items" to listOf(mapOf("name" to "Lamp"), wrong, mapOf("name" to "Desk")))
            for (type in listOf("loop", "datalist")) {
                val result = render(data, invalid("/items/1")) { listOf(loop(type, "items", text("Item {{item.name}}."))) }
                listOf("Item Lamp.", "Item invalid: items[1].", "Item Desk.").forEach { assertContains(result.text, it, message = "$type with $wrong") }
                assertEquals(1, Regex.fromLiteral("invalid: items").findAll(result.text).count(), "only that item, $type with $wrong")
            }
            val table = render(data, invalid("/items/1")) { listOf(table("items", "Name" to "{{item.name}}")) }
            assertEquals(1, Regex.fromLiteral("invalid: items").findAll(table.text).count(), "table with $wrong")
            listOf("Lamp", "Desk").forEach { assertContains(table.text, it) }
        }
        val itself = render(mapOf("tags" to listOf("red", 7)), invalid("/tags/1")) { listOf(loop("loop", "tags", text("Tag {{item}}."))) }
        assertContains(itself.text, "Tag red.")
        assertContains(itself.text, "Tag 7 invalid: tags[1].")
    }

    @Test
    fun `a wrong value inside an item is marked in its own cell`() {
        val data = mapOf("items" to listOf(mapOf("name" to "Lamp", "price" to 5), mapOf("name" to "Desk", "price" to "x")))
        val result = render(data, invalid("/items/1/price")) { listOf(table("items", "Name" to "{{item.name}}", "Price" to "{{item.price}}"), text("Total {{\$sum(items.price)}}.")) }
        assertEquals(2, Regex.fromLiteral("invalid: items[1].price").findAll(result.text).count(), "the cell and the total")
        assertContains(result.text, "Total invalid: items[1].price.")
        assertContains(result.text, "Desk")
    }

    @Test
    fun `a filter or an order that wrong items decide says so, and never comes out empty in silence`() {
        val priced = mapOf("name" to "Lamp", "price" to 5)
        val cases = mapOf(
            "text in an item" to (listOf(priced, "abc") to "/items/1"),
            "a list as an item" to (listOf(priced, listOf(priced, priced)) to "/items/1"),
            "a text as the price" to (listOf(priced, mapOf("name" to "Desk", "price" to "x")) to "/items/1/price"),
            "an item that breaks a rule as a whole" to (listOf(priced, mapOf("name" to "Desk", "price" to 9)) to "/items/1"),
        )
        for ((name, case) in cases) {
            for (expression in listOf("items[price > 1]", "items^(price)")) {
                val result = render(mapOf("items" to case.first), invalid(case.second)) { listOf(loop("loop", expression, text("Item {{item.name}}"))) }
                assertContains(result.text, "invalid: items[1]", message = "$name in $expression")
                assertContains(result.text, "Item ", message = "$name in $expression")
            }
        }
    }

    @Test
    fun `a nested list that is wrong is marked inside its own item`() {
        val data = mapOf("groups" to listOf(mapOf("name" to "A", "rows" to listOf("a1")), mapOf("name" to "B", "rows" to "oops")))
        val result = render(data, invalid("/groups/1/rows")) {
            listOf(loop("loop", "groups", text("Group {{item.name}}"), node("loop", mapOf("expression" to mapOf("raw" to "item.rows"), "itemAlias" to "row"), "body" to listOf(text("Row {{row}}.")))))
        }
        listOf("Group A", "Row a1.", "Group B", "Row invalid: groups[1].rows.").forEach { assertContains(result.text, it) }
    }

    @Test
    fun `what is wrong with an object as a whole is marked where a part of it is used`() {
        val items = mapOf("items" to listOf(mapOf("price" to 5), mapOf("price" to 6)))
        assertContains(render(items, invalid("/items/1")) { listOf(text("Total {{\$sum(items.price)}}.")) }.text, "Total 11 invalid: items[1].")
        assertContains(render(mapOf("from" to 5), invalid("")) { listOf(text("From {{from}}.")) }.text, "From 5 invalid: the data.")
    }

    @Test
    fun `a value that is not an object marks each use of a member`() {
        val result = render(mapOf("customer" to "Ann"), invalid("/customer")) { listOf(text("{{customer.name}} from {{customer.city}}")) }
        assertEquals(2, Regex.fromLiteral("invalid: customer").findAll(result.text).count())
    }

    @Test
    fun `a condition on an invalid value is decided when it can be`() {
        fun condition(raw: String) = render(mapOf("age" to "abc", "flag" to "yes"), invalid("/age", "/flag")) { listOf(conditional(raw, listOf(text("Body")), listOf(text("Alternative")))) }.text

        val decided = condition("flag")
        assertContains(decided, "Shown, because of invalid: flag")
        assertFalse("Alternative" in decided)

        val undecided = condition("age > 18")
        assertContains(undecided, "Shown, conditional on invalid: age")
        assertContains(undecided, "Alternative")
    }

    @Test
    fun `no barcode and no link is made from an invalid value`() {
        val doc = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Click", "marks" to listOf(mapOf("type" to "link", "attrs" to mapOf("href" to "https://evil.example"))))))))
        val result = render(mapOf("url" to "https://evil.example", "body" to doc), invalid("/url", "/body/content/0/content/0/marks/0/attrs/href")) {
            listOf(node("qrcode", mapOf("value" to mapOf("raw" to "url"))), node("richTextVariable", mapOf("binding" to "body")), inline(mapOf("type" to "expression", "attrs" to mapOf("expression" to "body"))))
        }
        assertContains(result.text, "invalid: url")
        assertContains(result.text, "Click")
        PdfDocument(PdfReader(ByteArrayInputStream(result.pdf))).use { pdf -> assertTrue(pdf.getPage(1).annotations.isEmpty(), "no link annotation") }
    }

    @Test
    fun `missing wins over invalid and names both`() {
        val marking = DataMarking(missing("/first").faults + invalid("/last").faults, markUsage = true)
        val result = render(mapOf("last" to 5), marking) { listOf(text("{{first & last}}")) }
        assertContains(result.text, "missing: first; invalid: last")
        assertEquals("", result.on(MarkStyle.PRESENTED))
    }

    @Test
    fun `an invalid value no font can draw does not fail the preview`() {
        val result = render(mapOf("name" to "A\u0001\uD83D\uDE00B"), invalid("/name"), pdfa = true) { listOf(text("{{name}}")) }
        assertContains(result.text, "A??B invalid: name")
    }

    // endregion

    // region used

    @Test
    fun `presented data is highlighted and fixed text is not`() {
        val result = render(mapOf("name" to "Ann", "nights" to 3), used) { listOf(text("Dear {{name}}, you stay {{nights * 2}} nights.")) }
        assertEquals("Ann6", result.on(MarkStyle.PRESENTED).replace(" ", ""))
        assertEquals("", result.on(MarkStyle.EVALUATED))
        assertContains(result.text, "Dear Ann, you stay 6 nights.")
    }

    @Test
    fun `rich text supplied as data is printed as written in a marked preview too, and marked as data`() {
        // #1564: braces a client typed in the value must not read the document's data, whatever the render.
        val body = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Hi {{secret}}")))))
        val result = render(mapOf("secret" to "S3CRET", "body" to body), used) { listOf(node("richTextVariable", mapOf("binding" to "body"))) }
        assertContains(result.text, "Hi {{secret}}")
        assertFalse("S3CRET" in result.text, "the value's braces read the data: ${result.text}")
        assertContains(result.on(MarkStyle.PRESENTED), "Hi {{secret}}")
    }

    @Test
    fun `a choice between fixed texts is marked as depending on data`() {
        val result = render(mapOf("vip" to true, "partner" to mapOf("name" to "Bo")), used) { listOf(text("{{vip ? 'Friend' : 'Sir'}} and {{vip ? partner.name : 'none'}}")) }
        assertEquals("Friend", result.on(MarkStyle.EVALUATED))
        assertEquals("Bo", result.on(MarkStyle.PRESENTED))
    }

    @Test
    fun `a condition marks its content, or the place it left empty`() {
        fun condition(vip: Boolean) = render(mapOf("vip" to vip), used) { listOf(conditional("vip", listOf(text("Body")))) }
        assertContains(condition(true).text, "Shown, because of vip")
        assertContains(condition(true).text, "Body")
        assertContains(condition(false).text, "Left out, because of vip")
        assertFalse("Body" in condition(false).text)
    }

    @Test
    fun `a condition without data is not marked`() {
        val result = render(emptyMap(), used) { listOf(conditional("1 = 1", listOf(text("Body")))) }
        assertContains(result.text, "Body")
        assertFalse("because" in result.text)
    }

    @Test
    fun `a list is evaluated and its values are presented`() {
        val data = mapOf("items" to listOf(mapOf("name" to "Lamp")), "tags" to listOf("red"), "none" to emptyList<Any>())
        val result = render(data, used) { listOf(table("items", "Name" to "{{item.name}}"), loop("datalist", "tags", text("{{item}} {{item_index}}")), loop("loop", "none", text("x"))) }
        assertContains(result.text, "Repeats: items")
        assertContains(result.text, "Repeats: tags")
        assertContains(result.text, "Empty: none")
        assertEquals("Lampred", result.on(MarkStyle.PRESENTED).replace(" ", ""))
    }

    @Test
    fun `data passed through a stencil parameter is data, and a fixed one is not`() {
        val result = render(mapOf("name" to "Ann"), used) { listOf(stencil("name", "To {{params.who}}"), stencil("'Fixed'", "Also {{params.who}}")) }
        assertEquals("Ann", result.on(MarkStyle.PRESENTED))
        assertContains(result.text, "Also Fixed")
    }

    @Test
    fun `system values are not data`() {
        val result = render(emptyMap(), used) { listOf(text("On {{sys.render.time}}")) }
        assertEquals("", result.on(MarkStyle.PRESENTED))
    }

    @Test
    fun `rich text from the data is presented`() {
        val doc = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "From data")))))
        val result = render(mapOf("body" to doc), used) { listOf(node("richTextVariable", mapOf("binding" to "body")), inline(mapOf("type" to "text", "text" to "Inline "), mapOf("type" to "expression", "attrs" to mapOf("expression" to "body")))) }
        assertEquals("From dataFrom data", result.on(MarkStyle.PRESENTED))
    }

    // endregion

    @Test
    fun `without a marking nothing changes, whatever the data`() {
        val data = mapOf("name" to "Ann", "items" to listOf(1, 2))
        val template: Doc.() -> List<String> = { listOf(text("Dear {{name}} {{absent}}"), loop("loop", "items", text("{{item}}")), conditional("absent", listOf(text("Hidden")))) }
        val plain = render(data, null, build = template)
        val unmarked = render(data, DataMarking(), build = template)
        assertEquals(plain.text, unmarked.text)
        MarkStyle.entries.forEach { assertEquals("", plain.on(it)) }
        assertFalse("missing data" in plain.text)
    }

    @Test
    fun `a legend says what the markings in this render mean`() {
        assertContains(render(emptyMap(), missing("/a")) { listOf(text("x")) }.text, "missing data")
        val text = render(emptyMap(), used) { listOf(text("x")) }.text
        assertContains(text, "value from data")
        assertContains(text, "shown or hidden by data")
        assertFalse("missing data" in text)
    }

    private fun Doc.stencil(binding: String, content: String) = node(
        "stencil",
        mapOf(
            "stencilId" to "s",
            "parameterSchemaSnapshot" to mapOf("type" to "object", "properties" to mapOf("who" to mapOf("type" to "string"))),
            "parameterBindings" to mapOf("who" to binding),
        ),
        "children" to listOf(text(content)),
    )

    private companion object {
        /** Every piece of text on the background of a marking, in drawing order. */
        fun markedText(pdf: ByteArray): List<Pair<MarkStyle, String>> = PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { document ->
            (1..document.numberOfPages).flatMap { number ->
                val backgrounds = mutableListOf<Pair<MarkStyle, Rectangle>>()
                val texts = mutableListOf<Pair<MarkStyle, String>>()
                val listener = object : IEventListener {
                    override fun eventOccurred(data: IEventData, type: EventType) {
                        when (data) {
                            is PathRenderInfo -> if (data.operation and PathRenderInfo.FILL != 0) {
                                val points = data.path.subpaths.flatMap { it.piecewiseLinearApproximation }.map { Vector(it.x.toFloat(), it.y.toFloat(), 1f).cross(data.ctm) }
                                if (points.isEmpty()) return
                                val area = Rectangle(points.minOf { it.get(0) }, points.minOf { it.get(1) }, points.maxOf { it.get(0) } - points.minOf { it.get(0) }, points.maxOf { it.get(1) } - points.minOf { it.get(1) })
                                MarkStyle.entries.firstOrNull { style -> style.background.colorValue.zip(data.fillColor.colorValue).let { pairs -> pairs.size == 3 && pairs.all { (a, b) -> kotlin.math.abs(a - b) < 0.01 } } }
                                    ?.let { backgrounds += it to area }
                            }

                            is TextRenderInfo -> data.characterRenderInfos.forEach { char ->
                                val from = char.baseline.startPoint
                                val to = char.baseline.endPoint
                                val x = (from.get(0) + to.get(0)) / 2
                                backgrounds.lastOrNull { (_, area) -> x >= area.left && x <= area.right && from.get(1) + 1 >= area.bottom && from.get(1) <= area.top }?.let { texts += it.first to char.text }
                            }
                        }
                    }

                    override fun getSupportedEvents() = setOf(EventType.RENDER_PATH, EventType.RENDER_TEXT)
                }
                PdfCanvasProcessor(listener).processPageContent(document.getPage(number))
                texts
            }
        }
    }
}

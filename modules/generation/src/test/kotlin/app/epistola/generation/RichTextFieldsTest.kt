// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation

import org.junit.jupiter.api.assertThrows
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RichTextFieldsTest {
    private val english = RenderCulture(locale = Locale.ENGLISH)
    private val dutch = RenderCulture(locale = Locale.forLanguageTag("nl-NL"))
    private val fields = PlaceholderFields(
        mapOf(
            "case.applicant.name" to PlaceholderField("string", null, required = true, label = "Applicant"),
            "case.decisionDate" to PlaceholderField("string", "date", required = true, label = "Date of decision"),
            "case.hearingDate" to PlaceholderField("string", "date", required = false, label = "Date of hearing"),
            "case.amount" to PlaceholderField("number", null, required = false, label = "amount"),
            "decisions[].term" to PlaceholderField("string", null, required = true, label = "Term"),
        ),
    )

    @Test
    fun `a placeholder is replaced by the value at its path, a display value never printed`() {
        val data = mapOf(
            "case" to mapOf("applicant" to mapOf("name" to "Jane Jansen"), "amount" to 42.0, "member" to true),
            "letter" to doc(text("Dear "), field("case.applicant.name", value = "shown in an editor only"), text(", "), field("case.amount"), text(" "), field("case.member")),
        )

        assertEquals(listOf("Dear ", "Jane Jansen", ", ", "42", " ", "true"), textsOf(fill(data, english)["letter"]))
    }

    @Test
    fun `a value is written by its type in the document's language, or by the placeholder's own pattern`() {
        val data = mapOf(
            "case" to mapOf("applicant" to mapOf("name" to "Jane"), "decisionDate" to "2026-10-02", "amount" to 1200.5),
            "body" to doc(field("case.decisionDate"), text("|"), field("case.decisionDate", format = "d MMMM"), text("|"), field("case.amount"), text("|"), field("case.amount", format = "#,##0.00")),
        )

        assertEquals(listOf("2 oktober 2026", "|", "2 oktober", "|", "1200,5", "|", "1.200,50"), textsOf(fill(data, dutch)["body"]))
        assertEquals(listOf("2 October 2026", "|", "2 October", "|", "1200.5", "|", "1,200.50"), textsOf(fill(data, english)["body"]))
    }

    @Test
    fun `in a field inside a list, empty brackets read the item the value is in`() {
        val data = mapOf(
            "decisions" to listOf(
                mapOf("term" to "six weeks", "note" to doc(text("Within "), field("decisions[].term"))),
                mapOf("term" to "a year", "note" to doc(field("decisions[].term"))),
            ),
        )

        val decisions = fill(data, english)["decisions"] as List<*>

        assertEquals(listOf("Within ", "six weeks"), textsOf((decisions[0] as Map<*, *>)["note"]))
        assertEquals(listOf("a year"), textsOf((decisions[1] as Map<*, *>)["note"]))
    }

    @Test
    fun `a missing value prints nothing where it is optional, and a required one and a blank are marked in a preview`() {
        val data = mapOf(
            "case" to mapOf("decisionDate" to "2026-10-02"),
            "body" to doc(text("Heard on "), field("case.hearingDate"), text(". "), field(null, label = "Reason"), text(" "), field("case.applicant.name"), text(" "), field("unknown.path")),
        )

        assertEquals(listOf("Heard on ", ". ", "[Reason]", " ", "[Applicant]", " "), textsOf(fill(data, english, MissingValues.MARK)["body"]))
    }

    @Test
    fun `a final document is refused while a blank is left or a required value is missing`() {
        val blank = mapOf("case" to mapOf("applicant" to mapOf("name" to "Jane")), "body" to doc(field(null, label = "Reason")))
        val required = mapOf("case" to emptyMap<String, Any?>(), "body" to doc(field("case.applicant.name")))
        val listItem = mapOf("decisions" to listOf(mapOf("note" to doc(field("decisions[].term")))))
        val optional = mapOf("case" to emptyMap<String, Any?>(), "body" to doc(text("Heard on "), field("case.hearingDate")))

        assertTrue(assertThrows<PlaceholderMissingException> { fill(blank, english) }.message!!.contains("Reason"))
        assertTrue(assertThrows<PlaceholderMissingException> { fill(required, english) }.message!!.contains("Applicant"))
        assertThrows<PlaceholderMissingException> { fill(listItem, english) }
        assertEquals(listOf("Heard on "), textsOf(fill(optional, english)["body"]), "an optional value without one is generated empty")
    }

    @Test
    fun `what a final document would be refused for is listed with its place`() {
        val data = mapOf(
            "case" to emptyMap<String, Any?>(),
            "body" to doc(field("case.hearingDate"), field(null, label = "Reason"), field("case.applicant.name")),
            "decisions" to listOf(mapOf("term" to "a year", "note" to doc(field("decisions[].term"))), mapOf("note" to doc(field(null)))),
        )

        assertEquals(
            listOf(
                UnfilledPlaceholder("body", null, "Reason"),
                UnfilledPlaceholder("body", "case.applicant.name", "Applicant"),
                UnfilledPlaceholder("decisions[1].note", null, "…"),
            ),
            RichTextFields.unfilled(data, fields),
        )
    }

    @Test
    fun `a placeholder keeps the marks around it, in lists too`() {
        val bold = listOf(mapOf("type" to "strong"))
        val data = mapOf(
            "name" to "Jane",
            "body" to mapOf(
                "type" to "doc",
                "content" to listOf(
                    mapOf(
                        "type" to "bullet_list",
                        "content" to listOf(
                            mapOf("type" to "list_item", "content" to listOf(paragraph(mapOf("type" to "field", "attrs" to mapOf("path" to "name"), "marks" to bold)))),
                        ),
                    ),
                ),
            ),
        )

        val body = fill(data, english)["body"] as Map<*, *>
        val list = (body["content"] as List<*>).single() as Map<*, *>
        val item = (list["content"] as List<*>).single() as Map<*, *>
        val text = (((item["content"] as List<*>).single() as Map<*, *>)["content"] as List<*>).single()

        assertEquals(mapOf("type" to "text", "text" to "Jane", "marks" to bold), text)
    }

    @Test
    fun `data without placeholders comes back as it is`() {
        val data = mapOf("body" to doc(text("Plain")), "list" to listOf(mapOf("a" to 1)))

        assertSame(data, fill(data, english))
    }

    @Test
    fun `the value a placeholder would print is written as the document writes it, from the list item of the field`() {
        val data = mapOf("case" to mapOf("decisionDate" to "2026-10-02"), "decisions" to listOf(mapOf("term" to "six weeks"), mapOf("term" to "a year")))

        assertEquals("2 oktober 2026", RichTextFields.valueOf(data, "case.decisionDate", "body", fields, dutch))
        assertEquals("a year", RichTextFields.valueOf(data, "decisions[].term", "decisions[1].note", fields, dutch))
        assertEquals(null, RichTextFields.valueOf(data, "decisions[].term", "body", fields, dutch), "outside the list, no item")
        assertEquals(null, RichTextFields.valueOf(data, "case.hearingDate", "body", fields, dutch))
    }

    private fun fill(data: Map<String, Any?>, culture: RenderCulture, missing: MissingValues = MissingValues.REFUSE) = RichTextFields.fillIn(data, fields, culture, missing)

    private fun doc(vararg inline: Map<String, Any?>) = mapOf("type" to "doc", "content" to listOf(paragraph(*inline)))

    private fun paragraph(vararg inline: Map<String, Any?>) = mapOf("type" to "paragraph", "content" to inline.toList())

    private fun text(text: String) = mapOf("type" to "text", "text" to text)

    private fun field(path: String?, label: String? = null, format: String? = null, value: String? = null) = mapOf(
        "type" to "field",
        "attrs" to listOfNotNull(path?.let { "path" to it }, label?.let { "label" to it }, format?.let { "format" to it }, value?.let { "value" to it }).toMap(),
    )

    /** The texts of a rich-text document's first paragraph. */
    private fun textsOf(document: Any?): List<String?> {
        val paragraph = ((document as Map<*, *>)["content"] as List<*>).first() as Map<*, *>
        return (paragraph["content"] as List<*>).map { (it as Map<*, *>)["text"] as String? }
    }
}

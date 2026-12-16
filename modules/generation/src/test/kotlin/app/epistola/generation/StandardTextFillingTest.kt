// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation

import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class StandardTextFillingTest {
    private val english = RenderCulture(Locale.forLanguageTag("en"), ZoneId.of("Europe/Amsterdam"))
    private val dutch = RenderCulture(Locale.forLanguageTag("nl-NL"), ZoneId.of("Europe/Amsterdam"))

    private val fields = PlaceholderFields(
        mapOf(
            "applicant.name" to PlaceholderField("string", null, required = true, label = "Applicant"),
            "applicant.nickname" to PlaceholderField("string", null, required = false, label = "Nickname"),
            "caseReference" to PlaceholderField("string", null, required = false, label = "Case reference"),
            "decisionDate" to PlaceholderField("string", "date", required = true, label = "Decision date"),
            "heardAt" to PlaceholderField("string", "date-time", required = false, label = "Heard at"),
            "fee" to PlaceholderField("number", null, required = false, label = "Fee"),
            "paid" to PlaceholderField("boolean", null, required = false, label = "Paid"),
        ),
    )

    private val case = mapOf(
        "applicant" to mapOf("name" to "jane Jansen", "gender" to "f"),
        "caseReference" to "bz-2026-0142",
        "decisionDate" to "2026-10-02",
        "heardAt" to "2026-03-03T09:30:00",
        "fee" to 1234.5,
        "paid" to true,
        "documents" to listOf(mapOf("name" to "the objection"), mapOf("name" to "the mandate")),
    )

    private fun doc(vararg inline: Map<String, Any?>) = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to inline.toList())))

    private fun text(value: String) = mapOf("type" to "text", "text" to value)

    private fun field(vararg attrs: Pair<String, Any?>, marks: List<Any?>? = null): Map<String, Any?> = buildMap {
        put("type", "field")
        put(
            "attrs",
            buildMap {
                putAll(attrs)
                val path = remove("path") as? String
                if (path != null && !containsKey("expression")) {
                    val source = fields.byPath[path]!!
                    put("expression", path)
                    put("label", source.label)
                    put("optional", !source.required)
                    val pattern = remove("format") as? String
                    val type = when {
                        pattern in setOf("uppercase", "lowercase", "capitalized") -> pattern
                        source.format != null -> source.format
                        source.type == "number" || source.type == "boolean" -> source.type
                        else -> null
                    }
                    if (type != null) {
                        put(
                            "format",
                            buildMap {
                                put("type", type)
                                if (pattern != null && pattern != type) put("pattern", pattern)
                            },
                        )
                    }
                }
            },
        )
        marks?.let { put("marks", it) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun FilledText.inline(): List<Map<String, Any?>> = (blocks.single() as Map<String, Any?>)["content"] as List<Map<String, Any?>>

    private fun FilledText.printed(): String = inline().joinToString("") { it["text"] as String }

    private fun printed(culture: RenderCulture, vararg inline: Map<String, Any?>, source: Map<String, Any?>? = case) = StandardTextFilling.fill(doc(*inline), source, fields, culture, FillOutput.PRINTED)

    @Test
    fun `legacy local definitions are converted once without changing their identity`() {
        val content = doc(mapOf("type" to "field", "attrs" to mapOf("id" to "name", "path" to "applicant.name")))
        val upgraded = StandardTextFilling.upgradeLegacyContent(content, fields)
        assertEquals("jane Jansen", StandardTextFilling.fill(upgraded, case, PlaceholderFields.NONE, english, FillOutput.PRINTED).printed())
        assertEquals(upgraded, StandardTextFilling.upgradeLegacyContent(upgraded, PlaceholderFields.NONE))
    }

    @Test
    fun `computed formatting and optionality are independent of data type fields`() {
        val filled = StandardTextFilling.fill(doc(field("id" to "fee", "label" to "Total", "expression" to "fee * 2", "format" to mapOf("type" to "number", "pattern" to "#,##0.00"))), case, PlaceholderFields.NONE, dutch, FillOutput.PRINTED)
        assertEquals("2.469,00", filled.printed())
        val missing = StandardTextFilling.fill(doc(field("id" to "name", "label" to "Name", "expression" to "applicant.nickname")), case, fields, english, FillOutput.PRINTED)
        assertEquals(listOf("name"), missing.missing.map { it.id })
    }

    @Test
    fun `a value is written by its type and the letter's language, or by its own format`() {
        fun one(culture: RenderCulture, path: String, format: String? = null) = printed(culture, field("id" to "a", "path" to path, "format" to format)).printed()

        assertEquals("jane Jansen", one(english, "applicant.name"))
        assertEquals("2 October 2026", one(english, "decisionDate"))
        assertEquals("2 oktober 2026", one(dutch, "decisionDate"))
        assertEquals("vrijdag 2 oktober", one(dutch, "decisionDate", "EEEE d MMMM"))
        assertEquals("3 March 2026 09:30", one(english, "heardAt"))
        assertEquals("1234.5", one(english, "fee"))
        assertEquals("1234,5", one(dutch, "fee"))
        assertEquals("1.234,50", one(dutch, "fee", "#,##0.00"))
        assertEquals("yes", one(english, "paid"))
        assertEquals("ja", one(dutch, "paid"))
        assertEquals("BZ-2026-0142", one(english, "caseReference", "uppercase"))
        assertEquals("bz-2026-0142", one(english, "caseReference", "lowercase"))
        assertEquals("Jane Jansen", one(english, "applicant.name", "capitalized"))
    }

    @Test
    fun `an expression prints what it gives, read against the object of the text's data type`() {
        val filled = printed(
            english,
            text("Dear "),
            field("id" to "salutation", "expression" to "applicant.gender = 'f' ? 'Ms' : 'Mr'", "label" to "Salutation"),
            text(", we received "),
            field("id" to "documents", "expression" to "\$join(documents.name, ' and ')", "label" to "Documents"),
            text("."),
        )

        assertEquals("Dear Ms, we received the objection and the mandate.", filled.printed())
        assertEquals(emptyList(), filled.missing)
    }

    @Test
    fun `a value that may be empty prints nothing, and one that must be there is missing`() {
        val filled = printed(
            english,
            text("["),
            field("id" to "nick", "path" to "applicant.nickname"),
            text("]["),
            field("id" to "maybe", "expression" to "applicant.title", "label" to "Title", "optional" to true),
            text("] "),
            field("id" to "name", "path" to "applicant.name"),
            text(" "),
            field("id" to "must", "expression" to "applicant.title", "label" to "Title"),
            text(" "),
            field("id" to "reason", "label" to "Reason"),
            source = mapOf("applicant" to emptyMap<String, Any?>()),
        )

        assertEquals("[][] [Applicant] [Title] [Reason]", filled.printed())
        assertEquals(
            listOf(
                MissingPlaceholder("name", "Applicant", MissingReason.VALUE),
                MissingPlaceholder("must", "Title", MissingReason.VALUE),
                MissingPlaceholder("reason", "Reason", MissingReason.BLANK),
            ),
            filled.missing,
        )
    }

    @Test
    fun `for a screen each placeholder stays a mark with its id, its label and the value to show, and never a path or an expression`() {
        val bold = listOf(mapOf("type" to "strong"))
        val filled = StandardTextFilling.fill(
            doc(
                field("id" to "name", "path" to "applicant.name", marks = bold),
                field("id" to "nick", "path" to "applicant.nickname"),
                field("id" to "salutation", "expression" to "applicant.title", "label" to "Salutation"),
                field("id" to "reason", "label" to "Reason"),
            ),
            case,
            fields,
            english,
            FillOutput.MARKED,
        )

        assertEquals(
            listOf(
                mapOf("type" to "field", "attrs" to mapOf("id" to "name", "label" to "Applicant", "value" to "jane Jansen"), "marks" to bold),
                mapOf("type" to "field", "attrs" to mapOf("id" to "nick", "label" to "Nickname", "value" to "")),
                mapOf("type" to "field", "attrs" to mapOf("id" to "salutation", "label" to "Salutation")),
                mapOf("type" to "field", "attrs" to mapOf("id" to "reason", "label" to "Reason")),
            ),
            filled.inline(),
        )
        assertEquals(listOf("salutation" to MissingReason.VALUE, "reason" to MissingReason.BLANK), filled.missing.map { it.id to it.reason })
    }

    @Test
    fun `a person's version is filled in by what its text says of each mark, not by what the mark says`() {
        val upheld = doc(text("We agree with you, "), field("id" to "name", "path" to "applicant.name", "format" to "capitalized"), field("id" to "reason", "label" to "Reason"))
        val edited = listOf(
            mapOf(
                "type" to "paragraph",
                "content" to listOf(
                    text("You are right, "),
                    // What a client sent: a value it showed, and a path and an expression it made up.
                    field("id" to "name", "label" to "Applicant", "value" to "Somebody Else", "path" to "caseReference", "expression" to "'injected'"),
                    text(". "),
                    field("id" to "gone", "label" to "Old value"),
                ),
            ),
        )

        val filled = StandardTextFilling.fillEdited(edited, upheld, case, fields, english, FillOutput.PRINTED)

        assertEquals("You are right, Jane Jansen. [Old value]", filled.printed())
        assertEquals(listOf(MissingPlaceholder("gone", "Old value", MissingReason.UNKNOWN)), filled.missing)
    }

    @Test
    fun `a text without its data keeps every value that must be there as missing`() {
        val filled = printed(english, field("id" to "name", "path" to "applicant.name"), field("id" to "ref", "path" to "caseReference"), source = null)

        assertEquals("[Applicant]", filled.printed())
        assertEquals(listOf("name"), filled.missing.map { it.id })
    }

    @Test
    fun `an expression that cannot be read is told apart from one that can`() {
        assertNull(StandardTextFilling.expressionProblem("applicant.gender = 'f' ? 'Ms' : 'Mr'"))
        assertNotNull(StandardTextFilling.expressionProblem("applicant.gender = ("))
    }
}

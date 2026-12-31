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

    private val case = mapOf(
        "applicant" to mapOf("name" to "jane Jansen", "gender" to "f"),
        "caseReference" to "bz-2026-0142",
        "decisionDate" to "2026-10-02",
        "heardAt" to "2026-03-03T09:30:00",
        "fee" to 1234.5,
        "paid" to true,
        "documents" to listOf(mapOf("name" to "the objection"), mapOf("name" to "the mandate")),
    )

    private val letter = mapOf(
        "zaak" to case,
        "decisions" to listOf(
            mapOf("subject" to mapOf("name" to "First"), "note" to null),
            mapOf("subject" to mapOf("name" to "Second"), "note" to null),
        ),
        "case-file" to mapOf("entry" to mapOf("name" to "dashed")),
    )

    private fun printed(culture: RenderCulture, expression: String, format: Map<String, Any?>? = null) = StandardTextFilling.value(expression, format, false, case, culture)

    @Test
    fun `a value is written by its format and the letter's culture`() {
        fun one(culture: RenderCulture, expression: String, type: String? = null, pattern: String? = null) = (printed(culture, expression, type?.let { mapOf("type" to it, "pattern" to pattern) }) as PlaceholderValue.Found).text

        assertEquals("jane Jansen", one(english, "applicant.name"))
        assertEquals("2 October 2026", one(english, "decisionDate", "date"))
        assertEquals("2 oktober 2026", one(dutch, "decisionDate", "date"))
        assertEquals("vrijdag 2 oktober", one(dutch, "decisionDate", "date", "EEEE d MMMM"))
        assertEquals("3 March 2026 09:30", one(english, "heardAt", "date-time"))
        assertEquals("1234.5", one(english, "fee", "number"))
        assertEquals("1234,5", one(dutch, "fee", "number"))
        assertEquals("1.234,50", one(dutch, "fee", "number", "#,##0.00"))
        assertEquals("2.469,00", one(dutch, "fee * 2", "number", "#,##0.00"))
        assertEquals("yes", one(english, "paid", "boolean"))
        assertEquals("ja", one(dutch, "paid", "boolean"))
        assertEquals("BZ-2026-0142", one(english, "caseReference", "uppercase"))
        assertEquals("bz-2026-0142", one(english, "caseReference", "lowercase"))
        assertEquals("Jane Jansen", one(english, "applicant.name", "capitalized"))
    }

    @Test
    fun `an expression prints what it gives, read from the role's object`() {
        assertEquals(PlaceholderValue.Found("Ms"), printed(english, "applicant.gender = 'f' ? 'Ms' : 'Mr'"))
        assertEquals(PlaceholderValue.Found("the objection and the mandate"), printed(english, "\$join(documents.name, ' and ')"))
    }

    @Test
    fun `nothing is empty where the placeholder may be, and missing where it must be`() {
        assertEquals(PlaceholderValue.Missing, StandardTextFilling.value("applicant.title", null, false, case, english))
        assertEquals(PlaceholderValue.Empty, StandardTextFilling.value("applicant.title", null, true, case, english))
        assertEquals(PlaceholderValue.Missing, StandardTextFilling.value("applicant.name", null, false, null, english))
        assertEquals(PlaceholderValue.Missing, StandardTextFilling.value("applicant.name", null, false, "  ", english))
    }

    @Test
    fun `a binding is read from the object that holds the field, and $$ from the document`() {
        assertEquals(case, StandardTextFilling.role("zaak", letter, emptyList(), english))
        assertEquals(mapOf("name" to "Second"), StandardTextFilling.role("subject", letter, listOf("decisions", 1), english))
        assertEquals(case, StandardTextFilling.role("$$.zaak", letter, listOf("decisions", 1), english))
        assertEquals(mapOf("name" to "dashed"), StandardTextFilling.role("entry", letter, listOf("case-file"), english))
        assertNull(StandardTextFilling.role("nothing", letter, emptyList(), english))
    }

    @Test
    fun `an expression problem is named, and a readable one has none`() {
        assertNull(StandardTextFilling.expressionProblem("applicant.name"))
        assertNotNull(StandardTextFilling.expressionProblem("applicant.("))
    }
}

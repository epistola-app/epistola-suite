// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.suite.mediator.query
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.texts.queries.GetTextOptions
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * A template's rich-text field offers the texts its sources select, each in its own catalogs, by key
 * or by tag (ADR 0059, rule 2), that have wording for the variant generation would render (rule 6).
 * Each comes as blocks for the field, and with what the template and the data sent make of each
 * placeholder (rule 3): a value found or missing, or a blank because the template cannot give it or
 * the text leaves it to the person.
 */
class GetTextOptionsTest : StandardTextsTestBase() {
    private fun test(block: () -> Unit) = withMediator(block)

    private val data = mapOf(
        "case" to mapOf("applicant" to mapOf("name" to "Jane"), "decisionDate" to "2026-10-02"),
        "decisions" to listOf(mapOf("amount" to 1), mapOf("amount" to 1200.5, "appeal" to mapOf("applicant" to mapOf("name" to "Joe")))),
    )

    private fun found(id: String, label: String, value: String) = OfferedPlaceholder(id, label, PlaceholderStatus.FOUND, value)

    @Test
    fun `a value the data leaves out is found in the contract's default, as the document will print it`() = test {
        val tenant = released("text-options-default", offer = DECISIONS_ON_THE_CASE, office = "Den Haag")

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[1].note", variantKey = dutch, data = data).query()

        assertThat(options.texts.single { it.key == "local" }.placeholders).containsExactly(found("office", "Kantoor", "Den Haag"))
    }

    @Test
    fun `each text it offers comes with its values found in the data, and blanks for what cannot be filled`() = test {
        val tenant = released("text-options")

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[1].note", variantKey = dutch, data = data).query()

        assertThat(options.release).isEqualTo("1.0.0")
        assertThat(options.language).isEqualTo("nl-NL")
        assertThat(options.texts.map { it.key to it.catalog }).`as`("by name; other carries no offered tag, english-only has no Dutch").containsExactly(
            "computed" to null,
            "plain" to null,
            "reasoned" to null,
            "shared-note" to "shared",
            "titled" to null,
            "unbound" to null,
            "upheld" to null,
        )
        assertThat(options.total).isEqualTo(7)

        val upheld = options.texts.single { it.key == "upheld" }
        assertThat(upheld.content).`as`("the appeal of the decision the field is in").containsExactly(
            paragraph(words("Bezwaar van "), value("upheld", "name", "Naam"), words(", "), value("upheld", "when", "Besluitdatum"), words(".")),
        )
        assertThat(upheld.placeholders).`as`("its date may be empty").containsExactly(found("name", "Naam", "Joe"), found("when", "Besluitdatum", ""))
        assertThat(upheld.summary).isEqualTo(TextSummary(found = 2, missing = 0, blanks = 0))

        val reasoned = options.texts.single { it.key == "reasoned" }
        assertThat(reasoned.content).containsExactly(paragraph(words("Reden: "), blank("Reden")))
        assertThat(reasoned.placeholders).containsExactly(OfferedPlaceholder("reason", "Reden", PlaceholderStatus.BLANK))
        assertThat(reasoned.summary).isEqualTo(TextSummary(found = 0, missing = 0, blanks = 1))

        val titled = options.texts.single { it.key == "titled" }
        assertThat(titled.content).`as`("the case has no title, so the template can never give one").containsExactly(paragraph(blank("Titel"), words(" "), value("titled", "name", "Naam")))
        assertThat(titled.placeholders).containsExactly(OfferedPlaceholder("title", "Titel", PlaceholderStatus.UNMAPPED), found("name", "Naam", "Joe"))

        val unbound = options.texts.single { it.key == "unbound" }
        assertThat(unbound.content).`as`("the field binds no party").containsExactly(paragraph(words("Namens "), blank("Partij")))
        assertThat(unbound.placeholders).containsExactly(OfferedPlaceholder("party", "Partij", PlaceholderStatus.UNMAPPED))

        assertThat(options.texts.single { it.key == "computed" }.placeholders).containsExactly(found("loud", "Naam in hoofdletters", "JOE"))
        assertThat(options.texts.single { it.key == "plain" }.content).`as`("the longer language tag that fits").containsExactly(paragraph(words("Zonder gegevens, Nederland")))
        assertThat(options.texts.single { it.key == "plain" }.summary).isEqualTo(TextSummary(0, 0, 0))
    }

    @Test
    fun `without data a value it must have is missing, and the default variant offers its own language's wording`() = test {
        val tenant = released("text-options-default")

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[0].note").query()

        assertThat(options.language).isEqualTo("en-US")
        assertThat(options.texts.map { it.key }).`as`("only texts with English wording").containsExactly("english-only", "upheld")
        val upheld = options.texts.single { it.key == "upheld" }
        assertThat(upheld.content).`as`("still a value: the data it is generated with may give it").containsExactly(paragraph(words("Objection by "), value("upheld", "name", "Naam"), words(".")))
        assertThat(upheld.placeholders).containsExactly(OfferedPlaceholder("name", "Naam", PlaceholderStatus.MISSING))
        assertThat(upheld.summary).isEqualTo(TextSummary(found = 0, missing = 1, blanks = 0))
    }

    @Test
    fun `a binding may read the document's root with $$`() = test {
        val tenant = released("text-options-root", offer = """{ "sources": [{ "texts": ["upheld"] }], "roles": { "case": "$$.case" } }""")

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[1].note", variantKey = dutch, data = data).query()

        assertThat(options.texts.single().placeholders).containsExactly(found("name", "Naam", "Jane"), found("when", "Besluitdatum", "2 oktober 2026"))
    }

    @Test
    fun `tags, words and a limit narrow what is answered, and the total counts what passes them`() = test {
        val tenant = released("text-options-narrowed")
        val catalog = testCatalog(tenant, letters)

        assertThat(GetTextOptions(catalog, template, "decisions[0].note", variantKey = dutch, query = "UPHE").query().texts.map { it.key }).containsExactly("upheld")
        assertThat(GetTextOptions(catalog, template, "decisions[0].note", variantKey = dutch, tags = listOf("other")).query().texts).`as`("the field does not offer other").isEmpty()
        val limited = GetTextOptions(catalog, template, "decisions[0].note", variantKey = dutch, limit = 3).query()
        assertThat(limited.texts.map { it.key }).containsExactly("computed", "plain", "reasoned")
        assertThat(limited.total).isEqualTo(7)
    }

    @Test
    fun `the own catalog is offered only when a source names it`() = test {
        val tenant = released("text-options-shared-only", offer = """{ "sources": [{ "catalog": "shared" }] }""")

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[0].note", variantKey = dutch).query()

        assertThat(options.texts.map { it.catalog to it.key }).`as`("a source without selectors takes every text of its catalog, and only of it").containsExactly("shared" to "shared-note")
    }

    @Test
    fun `a source takes the texts it lists by key beside those carrying one of its tags`() = test {
        val tenant = released("text-options-keys", offer = """{ "sources": [{ "texts": ["other", "plain"], "tags": ["nothing-carries-this"] }] }""")

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[0].note", variantKey = dutch).query()

        assertThat(options.texts.map { it.key }).`as`("other carries no offered tag; listing it is enough").containsExactly("other", "plain")
    }

    @Test
    fun `a source for every catalog reaches the own and each declared one, and a text two sources take is offered once`() = test {
        val tenant = released("text-options-every", offer = """{ "sources": [{ "catalog": "*", "tags": ["decision"] }, { "tags": ["decision"] }, { "catalog": "shared", "texts": ["shared-note"] }] }""")

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[0].note", variantKey = dutch).query()

        assertThat(options.texts.map { it.key to it.catalog }).containsExactly(
            "computed" to null,
            "plain" to null,
            "reasoned" to null,
            "shared-note" to "shared",
            "titled" to null,
            "unbound" to null,
            "upheld" to null,
        )
    }

    @Test
    fun `a field that offers no texts, and a tenant with the feature off, are refused`() = test {
        val tenant = released("text-options-refused")
        val catalog = testCatalog(tenant, letters)
        assertThat(assertThrows<ValidationException> { GetTextOptions(catalog, template, "decisions[0].amount").query() }.code).isEqualTo(ValidationCode.TEXT_FIELD_INVALID)
        assertThat(assertThrows<ValidationException> { GetTextOptions(catalog, template, "remark").query() }.code).isEqualTo(ValidationCode.TEXT_FIELD_INVALID)

        val off = released("text-options-off", toggle = false)
        assertThat(assertThrows<ValidationException> { GetTextOptions(testCatalog(off, letters), template, "decisions[0].note").query() }.code).isEqualTo(ValidationCode.STANDARD_TEXTS_UNAVAILABLE)
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.generation.MissingPlaceholder
import app.epistola.generation.MissingReason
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
 * or by tag (ADR 0059, rule 2), that have wording in the language of the
 * variant generation would render (rule 3): once for each field of their data type the field can
 * reach, each filled in from the data with its values marked (rule 4), with what is missing and the
 * block to send.
 */
class GetTextOptionsTest : StandardTextsTestBase() {
    private fun test(block: () -> Unit) = withMediator(block)

    private val data = mapOf(
        "case" to mapOf("applicant" to mapOf("name" to "Jane"), "decisionDate" to "2026-10-02"),
        "decisions" to listOf(mapOf("amount" to 1), mapOf("amount" to 1200.5, "appeal" to mapOf("applicant" to mapOf("name" to "Joe")))),
    )

    private fun mark(id: String, label: String, value: String?): Map<String, Any?> = mapOf(
        "type" to "field",
        "attrs" to buildMap {
            put("id", id)
            put("label", label)
            value?.let { put("value", it) }
        },
    )

    @Test
    fun `each text it offers is filled in from the data, once per field of its data type, with the block to send`() = test {
        val tenant = released("text-options")

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[1].note", variantKey = dutch, data = data).query()

        assertThat(options.release).isEqualTo("1.0.0")
        assertThat(options.language).isEqualTo("nl-NL")
        assertThat(options.texts.map { Triple(it.key, it.catalog, it.about) }).`as`("by name; other carries no offered tag, english-only has no Dutch").containsExactly(
            Triple("computed", null, "case"),
            Triple("computed", null, "decisions[].appeal"),
            Triple("plain", null, null),
            Triple("reasoned", null, "case"),
            Triple("reasoned", null, "decisions[].appeal"),
            Triple("shared-note", "shared", null),
            Triple("upheld", null, "case"),
            Triple("upheld", null, "decisions[].appeal"),
        )
        assertThat(options.total).isEqualTo(8)

        val forCase = options.texts.single { it.key == "upheld" && it.about == "case" }
        assertThat(forCase.content).containsExactly(
            paragraph(words("Bezwaar van "), mark("name", "Naam", "Jane"), words(", "), mark("when", "decisionDate", "2 oktober 2026"), words(".")),
        )
        assertThat(forCase.missing).isEmpty()
        assertThat(forCase.block).`as`("two fields are of its data type, so the block says which").isEqualTo(mapOf("type" to "standardText", "attrs" to mapOf("text" to "upheld", "about" to "case")))

        val forAppeal = options.texts.single { it.key == "upheld" && it.about == "decisions[].appeal" }
        assertThat(forAppeal.content).`as`("the appeal of the decision the field is in; its date may be empty").containsExactly(
            paragraph(words("Bezwaar van "), mark("name", "Naam", "Joe"), words(", "), mark("when", "decisionDate", ""), words(".")),
        )

        val reasoned = options.texts.first { it.key == "reasoned" }
        assertThat(reasoned.content).containsExactly(paragraph(words("Reden: "), mark("reason", "Reden", null)))
        assertThat(reasoned.missing).containsExactly(MissingPlaceholder("reason", "Reden", MissingReason.BLANK))

        assertThat(options.texts.first { it.key == "computed" }.content).containsExactly(paragraph(mark("loud", "Naam in hoofdletters", "JANE")))
        assertThat(options.texts.single { it.key == "plain" }.content).`as`("the longer language tag that fits").containsExactly(paragraph(words("Zonder gegevens, Nederland")))
        assertThat(options.texts.single { it.key == "plain" }.block).isEqualTo(mapOf("type" to "standardText", "attrs" to mapOf("text" to "plain")))
        assertThat(options.texts.single { it.key == "shared-note" }.block).isEqualTo(mapOf("type" to "standardText", "attrs" to mapOf("text" to "shared-note", "catalog" to "shared")))
    }

    @Test
    fun `without data a value it must have is missing, and the default variant offers its own language's wording`() = test {
        val tenant = released("text-options-default")

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[0].note").query()

        assertThat(options.language).isEqualTo("en-US")
        assertThat(options.texts.map { it.key }).`as`("only texts with English wording").containsExactly("english-only", "english-only", "upheld", "upheld")
        val upheld = options.texts.first { it.key == "upheld" }
        assertThat(upheld.content).containsExactly(paragraph(words("Objection by "), mark("name", "Naam", null), words(".")))
        assertThat(upheld.missing).containsExactly(MissingPlaceholder("name", "Naam", MissingReason.VALUE))
    }

    @Test
    fun `tags, words and a limit narrow what is answered, and the total counts what passes them`() = test {
        val tenant = released("text-options-narrowed")
        val catalog = testCatalog(tenant, letters)

        assertThat(GetTextOptions(catalog, template, "decisions[0].note", variantKey = dutch, query = "UPHE").query().texts.map { it.key }).containsExactly("upheld", "upheld")
        assertThat(GetTextOptions(catalog, template, "decisions[0].note", variantKey = dutch, tags = listOf("other")).query().texts).`as`("the field does not offer other").isEmpty()
        val limited = GetTextOptions(catalog, template, "decisions[0].note", variantKey = dutch, limit = 3).query()
        assertThat(limited.texts.map { it.key }).containsExactly("computed", "computed", "plain")
        assertThat(limited.total).isEqualTo(8)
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

        assertThat(options.texts.map { it.key to it.about }).`as`("other carries no offered tag; listing it is enough").containsExactly(
            "other" to "case",
            "other" to "decisions[].appeal",
            "plain" to null,
        )
    }

    @Test
    fun `a source for every catalog reaches the own and each declared one, and a text two sources take is offered once`() = test {
        val tenant = released("text-options-every", offer = """{ "sources": [{ "catalog": "*", "tags": ["decision"] }, { "tags": ["decision"] }, { "catalog": "shared", "texts": ["shared-note"] }] }""")

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[0].note", variantKey = dutch).query()

        assertThat(options.texts.map { Triple(it.key, it.catalog, it.about) }).containsExactly(
            Triple("computed", null, "case"),
            Triple("computed", null, "decisions[].appeal"),
            Triple("plain", null, null),
            Triple("reasoned", null, "case"),
            Triple("reasoned", null, "decisions[].appeal"),
            Triple("shared-note", "shared", null),
            Triple("upheld", null, "case"),
            Triple("upheld", null, "decisions[].appeal"),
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

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.system.systemCatalog
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.CreateVariant
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.declares
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.texts.commands.CreateText
import app.epistola.suite.texts.queries.GetTextOptions
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * A template's rich-text field offers the texts of its catalog it names (ADR 0059) that have wording in
 * the language of the variant generation would render, once for each field of their data type the
 * field can reach, in the release it would render, with the placeholders a person may insert.
 */
class GetTextOptionsTest : IntegrationTestBase() {
    private val letters = CatalogKey.of("letters")
    private val json = ObjectMapper()
    private val template = TemplateKey.of("decisions")

    private fun test(block: () -> Unit) = withMediator(block)

    private fun content(words: String, vararg paths: String): Map<String, Any?> = mapOf(
        "type" to "doc",
        "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to words)) + paths.map { mapOf("type" to "field", "attrs" to mapOf("path" to it)) })),
    )

    /**
     * A released catalog: a data type `case`; texts on it in Dutch and English, one in English alone,
     * one with another tag, one without a data type; and a template with `case` at its root and in
     * each decision as `appeal`, whose `decisions[].note` offers the tag `decision` and the text
     * `plain`, with a Dutch variant.
     */
    private fun released(name: String, toggle: Boolean = true): TenantKey {
        val tenant = createTenant(name).id
        val catalog = testCatalog(tenant, letters)
        val templateId = TemplateId(template, catalog)
        val contract = json.readTree(
            """
            { "type": "object", "properties": {
                "case": { "${"$"}ref": "epistola:dataType/case" },
                "decisions": { "type": "array", "items": { "type": "object", "properties": {
                  "amount": { "type": "number", "title": "Bedrag" },
                  "appeal": { "${"$"}ref": "epistola:dataType/case" },
                  "note": {
                    "${"$"}ref": "https://epistola.app/schemas/richtext-block-v2.json",
                    "x-epistola-texts": { "tags": ["decision"], "texts": ["plain"] }
                  } } } } } }
            """.trimIndent(),
        ) as ObjectNode
        val case = mapOf(
            "type" to "object",
            "properties" to mapOf(
                "applicant" to mapOf("type" to "object", "properties" to mapOf("name" to mapOf("type" to "string", "title" to "Naam"))),
                "decisionDate" to mapOf("type" to "string", "format" to "date"),
            ),
        )
        withMediator {
            CreateCatalog(tenant, letters, "Letters").execute()
            declares(catalog, systemCatalog(tenant))
            CreateDataType(DataTypeId(DataTypeKey.of("case"), catalog), "Case", schema = case, catalogVersion = null).execute()
            fun text(key: String, vararg alternatives: TextAlternative, tags: List<String> = listOf("decision"), dataType: String? = "epistola:dataType/case") = CreateText(TextId(TextKey.of(key), catalog), key, tags = tags, dataType = dataType, alternatives = alternatives.toList(), catalogVersion = null).execute()
            text("upheld", TextAlternative("nl", content("Bezwaar van ", "applicant.name")), TextAlternative("en", content("Objection by ", "applicant.name")))
            text("english-only", TextAlternative("en", content("Only in English")))
            text("other", TextAlternative("nl", content("Ander")), tags = listOf("other"))
            text("plain", TextAlternative("nl", content("Zonder gegevens")), TextAlternative("nl-NL", content("Zonder gegevens, Nederland")), tags = emptyList(), dataType = null)
            CreateDocumentTemplate(id = templateId, name = "Decisions", catalogVersion = null).execute()
            UpdateDataContract(templateId, dataModel = contract, dataExamples = listOf(DataExample("jane", "Jane", json.readTree("""{ "case": { "applicant": { "name": "Jane" } }, "decisions": [] }""") as ObjectNode)), catalogVersion = null).execute()
            CreateVariant(VariantId(VariantKey.of("dutch"), templateId), "Dutch", null, attributes = mapOf("system.locale" to "nl-NL"), catalogVersion = null).execute()
            mediator.releaseNext(catalog)
            if (toggle) SaveFeatureToggle(tenant, KnownFeatures.STANDARD_TEXTS, enabled = true).execute()
        }
        return tenant
    }

    private fun placeholders(text: TextOffer.Text): List<Map<*, *>> = ((text.content["content"] as List<*>).single() as Map<*, *>)["content"].let { nodes ->
        (nodes as List<*>).map { it as Map<*, *> }.filter { it["type"] == "field" }.map { it["attrs"] as Map<*, *> }
    }

    @Test
    fun `the texts it names with wording in the letter's language are offered once per field of their data type`() = test {
        val tenant = released("text-options")
        val data = mapOf(
            "case" to mapOf("applicant" to mapOf("name" to "Jane"), "decisionDate" to "2026-10-02"),
            "decisions" to listOf(mapOf("amount" to 1), mapOf("amount" to 1200.5, "appeal" to mapOf("applicant" to mapOf("name" to "Joe")))),
        )

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[1].note", variantKey = VariantKey.of("dutch"), data = data).query()

        assertThat(options.release).isEqualTo("1.0.0")
        assertThat(options.variantKey).isEqualTo(VariantKey.of("dutch"))
        assertThat(options.language).isEqualTo("nl-NL")
        assertThat(options.texts.map { it.key to it.field }).containsExactlyInAnyOrder("upheld" to "case", "upheld" to "decisions[].appeal", "plain" to null)
        assertThat(options.placeholders).containsExactly(
            TextOffer.Placeholder("case.applicant.name", "Naam", "Jane"),
            TextOffer.Placeholder("case.decisionDate", "decisionDate", "2 oktober 2026"),
            TextOffer.Placeholder("decisions[].amount", "Bedrag", "1200,5"),
            TextOffer.Placeholder("decisions[].appeal.applicant.name", "Naam", "Joe"),
            TextOffer.Placeholder("decisions[].appeal.decisionDate", "decisionDate", null),
        )
        val forCase = options.texts.single { it.field == "case" }
        assertThat(placeholders(forCase)).containsExactly(mapOf("path" to "case.applicant.name", "label" to "Naam", "value" to "Jane"))
        val forAppeal = options.texts.single { it.field == "decisions[].appeal" }
        assertThat(placeholders(forAppeal)).containsExactly(mapOf("path" to "decisions[].appeal.applicant.name", "label" to "Naam", "value" to "Joe"))
        assertThat(options.texts.single { it.key == "plain" }.content).`as`("the longer language tag that fits").isEqualTo(content("Zonder gegevens, Nederland"))
    }

    @Test
    fun `without data the placeholders carry no value, and the default variant offers its own language's wording`() = test {
        val tenant = released("text-options-default")

        val options = GetTextOptions(testCatalog(tenant, letters), template, "decisions[0].note").query()

        assertThat(options.language).isEqualTo("en-US")
        assertThat(options.texts.map { it.key }).`as`("plain has no English wording, and Dutch does not stand in").containsExactlyInAnyOrder("upheld", "upheld", "english-only", "english-only")
        assertThat(options.placeholders.map { it.value }).containsOnlyNulls()
    }

    @Test
    fun `a field that is not rich text with placeholders, and a tenant with the feature off, are refused`() = test {
        val tenant = released("text-options-refused")
        val notAField = assertThrows<ValidationException> { GetTextOptions(testCatalog(tenant, letters), template, "decisions[0].amount").query() }
        assertThat(notAField.code).isEqualTo(ValidationCode.TEXT_FIELD_INVALID)

        val off = released("text-options-off", toggle = false)
        assertThat(assertThrows<ValidationException> { GetTextOptions(testCatalog(off, letters), template, "decisions[0].note").query() }.code).isEqualTo(ValidationCode.STANDARD_TEXTS_UNAVAILABLE)
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextDataType
import app.epistola.catalog.protocol.TextRole
import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.default
import app.epistola.suite.texts.commands.CreateText
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.node.ObjectNode

/**
 * The data contract editor offers rich text with fields only while standard texts, an alpha
 * feature, are on for the tenant: the page tells the editor so, and hands it the catalog's texts to
 * choose a field's offer from.
 */
class DataContractTextFieldsHtmxTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Test
    fun `the editor is told whether standard texts are on`() = fixture {
        lateinit var off: String
        lateinit var on: String
        lateinit var offTemplate: DocumentTemplate
        lateinit var onTemplate: DocumentTemplate
        given {
            val a = tenant("Contract texts off")
            val b = tenant("Contract texts on")
            off = a.id.value
            on = b.id.value
            offTemplate = template(a, "Letter")
            onTemplate = template(b, "Letter")
            SaveFeatureToggle(b.id, KnownFeatures.STANDARD_TEXTS, enabled = true).execute()
            CreateDataType(
                DataTypeId(DataTypeKey.of("case"), CatalogId.default(TenantId(b.id))),
                "Case",
                schema = mapOf("type" to "object", "properties" to mapOf("name" to mapOf("type" to "string"))),
                catalogVersion = null,
            ).execute()
            CreateText(
                id = TextId(TextKey.of("granted"), CatalogId.default(TenantId(b.id))),
                name = "Granted",
                tags = listOf("decision"),
                roles = mapOf("case" to TextRole("The case", TextDataType("epistola:dataType/case"))),
                alternatives = listOf(TextAlternative(mapOf("system.locale" to "nl"), mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph"))))),
                catalogVersion = null,
            ).execute()
        }
        whenever {
            fun page(tenant: String, t: DocumentTemplate) = restTemplate.getForEntity(
                "/tenants/$tenant/catalogs/default/templates/${t.id}/data-contract?edit=true",
                String::class.java,
            ).body!!
            page(off, offTemplate) to page(on, onTemplate)
        }
        then {
            val (withoutTexts, withTexts) = result<Pair<String, String>>()
            assertThat(withoutTexts).contains("data-text-fields=\"false\"")
            assertThat(withTexts).contains("data-text-fields=\"true\"")
            // The catalogs a source can name and their texts, for choosing what a rich-text field offers;
            // none while the feature is off. Which catalogs and texts those are is ListOfferableTextsTest's.
            fun texts(page: String) = page.substringAfter("id=\"data-contract-texts\" type=\"application/json\">").substringBefore("</script>").trim()
            assertThat(texts(withoutTexts)).isEqualTo("null")
            assertThat(texts(withTexts)).contains(""""texts":[{"key":"granted","catalog":null,"name":"Granted","tags":["decision"],"roles":[{"name":"case","label":"The case","type":"epistola:dataType/case","typeName":"Case"}],"languages":["nl"]}]""")
            assertThat(texts(withTexts)).startsWith("""{"catalogs":[{"alias":null,"name":"""")
        }
    }

    @Test
    fun `the contract shows each source a rich-text field offers standard texts from`() = fixture {
        lateinit var tenant: String
        lateinit var letter: DocumentTemplate
        given {
            val t = tenant("Contract offer sources")
            tenant = t.id.value
            letter = template(t, "Letter")
            UpdateDataContract(
                templateId = TemplateId(letter.id, CatalogId.default(TenantId(t.id))),
                dataModel = contractJson.readTree(
                    """
                    { "type": "object", "properties": { "explanation": {
                      "${'$'}ref": "https://epistola.app/schemas/richtext-block-v2.json",
                      "x-epistola-texts": { "sources": [{ "tags": ["decision"] }, { "catalog": "*" }] }
                    } } }
                    """.trimIndent(),
                ) as ObjectNode,
                dataExamples = listOf(DataExample("empty", "Empty", contractJson.createObjectNode())),
                catalogVersion = null,
            ).execute()
        }
        whenever {
            restTemplate.getForEntity("/tenants/$tenant/catalogs/default/templates/${letter.id}/data-contract", String::class.java).body!!
        }
        then {
            val page = result<String>()
            assertThat(page.split("data-testid=\"field-offer-source\"")).hasSize(3)
            assertThat(page).contains("From this catalog:").contains("decision")
            assertThat(page).contains("From this catalog and every catalog it depends on:").contains("every standard text")
        }
    }

    private val contractJson = tools.jackson.databind.json.JsonMapper.builder().build()
}

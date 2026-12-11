// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.default
import app.epistola.suite.texts.commands.CreateText
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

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
            CreateText(
                id = TextId(TextKey.of("granted"), CatalogId.default(TenantId(b.id))),
                name = "Granted",
                tags = listOf("decision"),
                alternatives = listOf(TextAlternative("nl", mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph"))))),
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
            // The catalog's texts, for choosing what a rich-text field offers; none while the feature is off.
            fun texts(page: String) = page.substringAfter("id=\"data-contract-texts\" type=\"application/json\">").substringBefore("</script>").trim()
            assertThat(texts(withoutTexts)).isEqualTo("null")
            assertThat(texts(withTexts)).isEqualTo("""[{"key":"granted","name":"Granted","tags":["decision"],"dataType":null,"dataTypeName":null,"languages":["nl"]}]""")
        }
    }
}

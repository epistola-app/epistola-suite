// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates

import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.default
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.JsonNodeFactory

/**
 * The editors start from JSON the page holds in a `<script type="application/json">` element and
 * read with `JSON.parse`. A value with `<!--` in it was written as `<\!--`, which is not JSON, so
 * the editor did not open for anyone (#1499). Parsing the element here, as strictly as the browser
 * does, shows the value comes back as it was typed.
 */
class EditorDataIslandHtmxTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    private val json = JsonMapper.builder().build()

    @Test
    fun `an example value holding markup reaches the template and data contract editors intact`() = fixture {
        val note = "Call first <!-- not after five --> </script> & <b>"
        lateinit var tenantKey: String
        lateinit var templateKey: String
        given {
            val tenant = tenant("Editor Data Island")
            tenantKey = tenant.id.value
            val template = template(tenant, "Letter")
            templateKey = template.id.value
            val nodes = JsonNodeFactory.instance
            withMediator {
                UpdateDataContract(
                    templateId = TemplateId(template.id, CatalogId.default(TenantId(tenant.id))),
                    dataModel = nodes.objectNode().put("type", "object").also { schema ->
                        schema.putObject("properties").putObject("note").put("type", "string")
                    },
                    dataExamples = listOf(DataExample(id = "example-1", name = "Example", data = nodes.objectNode().put("note", note))),
                    catalogVersion = null,
                ).execute()
            }
        }
        whenever {
            val base = "/tenants/$tenantKey/catalogs/default/templates/$templateKey"
            listOf("$base/variants/initial/editor", "$base/data-contract?edit=true")
                .map { restTemplate.getForEntity(it, String::class.java).body!! }
        }
        then {
            val (editorPage, contractPage) = result<List<String>>()
            assertThat(island(editorPage, "editor-config").at("/dataExamples/0/data/note").asString()).isEqualTo(note)
            assertThat(island(contractPage, "data-contract-examples").at("/0/data/note").asString()).isEqualTo(note)
        }
    }

    private fun island(page: String, id: String): JsonNode {
        val text = page.substringAfter("id=\"$id\"").substringAfter(">").substringBefore("</script>")
        return runCatching { json.readTree(text) }
            .getOrElse { throw AssertionError("element $id does not hold JSON: ${text.take(300)}", it) }
    }
}

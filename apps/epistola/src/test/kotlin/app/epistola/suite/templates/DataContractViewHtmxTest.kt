// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates

import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.default
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.JsonNodeFactory
import tools.jackson.databind.node.ObjectNode

/**
 * The read-only data contract shows each field with the type the contract editor gives it, a date
 * as "Date" rather than "string", and indents a nested field's name rather than widening its
 * background (#1517).
 */
class DataContractViewHtmxTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    private val schema = JsonMapper.builder().build().readTree(
        """
        {
          "type": "object",
          "properties": {
            "born": { "type": "string", "format": "date" },
            "address": { "type": "object", "properties": { "city": { "type": "string" } } },
            "tags": { "type": "array", "items": { "type": "string" } }
          }
        }
        """,
    ) as ObjectNode

    @Test
    fun `fields show the editor's type names and nested names are indented`() = fixture {
        lateinit var url: String
        given {
            val tenant = tenant("Contract View")
            val template = template(tenant, "Letter")
            withMediator {
                UpdateDataContract(
                    templateId = TemplateId(template.id, CatalogId.default(TenantId(tenant.id))),
                    dataModel = schema,
                    dataExamples = listOf(DataExample(id = "example-1", name = "Example", data = JsonNodeFactory.instance.objectNode().put("born", "1990-01-01"))),
                    catalogVersion = null,
                ).execute()
            }
            url = "/tenants/${tenant.id.value}/catalogs/default/templates/${template.id.value}/data-contract"
        }
        whenever {
            restTemplate.getForEntity(url, String::class.java).body!!
        }
        then {
            val page = result<String>()
            assertThat(typeOf(page, "born")).isEqualTo("Date")
            assertThat(typeOf(page, "city")).isEqualTo("Text")
            assertThat(typeOf(page, "tags")).isEqualTo("List of Text")
            assertThat(nameStyle(page, "city")).isEqualTo("margin-left: 20px")
            assertThat(nameStyle(page, "born")).isEqualTo("margin-left: 0px")
        }
    }

    @Test
    fun `a field of a data type shows the data type's fields`() = fixture {
        lateinit var url: String
        given {
            val tenant = tenant("Contract View Data Type")
            val template = template(tenant, "Letter")
            val catalog = CatalogId.default(TenantId(tenant.id))
            withMediator {
                CreateDataType(
                    DataTypeId(DataTypeKey.of("address"), catalog),
                    "Address",
                    schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string"))),
                    catalogVersion = null,
                ).execute()
                UpdateDataContract(
                    templateId = TemplateId(template.id, catalog),
                    dataModel = JsonMapper.builder().build().readTree("""{"type":"object","properties":{"to":{"${'$'}ref":"epistola:dataType/address"}}}""") as ObjectNode,
                    dataExamples = listOf(DataExample(id = "example-1", name = "Example", data = JsonMapper.builder().build().readTree("""{"to":{"city":"Utrecht"}}""") as ObjectNode)),
                    catalogVersion = null,
                ).execute()
            }
            url = "/tenants/${tenant.id.value}/catalogs/default/templates/${template.id.value}/data-contract"
        }
        whenever {
            restTemplate.getForEntity(url, String::class.java).body!!
        }
        then {
            assertThat(typeOf(result<String>(), "city")).isEqualTo("Text")
        }
    }

    @Test
    fun `the contract editor gets the data types the contract can name, each linking to its page`() = fixture {
        lateinit var url: String
        given {
            val tenant = tenant("Contract Editor Data Types")
            val template = template(tenant, "Letter")
            withMediator {
                CreateDataType(
                    DataTypeId(DataTypeKey.of("address"), CatalogId.default(TenantId(tenant.id))),
                    "Address",
                    schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string"))),
                    catalogVersion = null,
                ).execute()
            }
            url = "/tenants/${tenant.id.value}/catalogs/default/templates/${template.id.value}/data-contract"
        }
        whenever {
            restTemplate.getForEntity("$url?edit=true", String::class.java).body!! to restTemplate.getForEntity(url, String::class.java).body!!
        }
        then {
            val (edit, view) = result<Pair<String, String>>()
            val reach = JsonMapper.builder().build().readTree(edit.substringAfter("id=\"data-contract-data-types\" type=\"application/json\">").substringBefore("</script>"))
            val root = reach.get("catalogs").get(reach.get("root").asString())
            val address = root.get("dataTypes").single()
            assertThat(address.get("key").asString()).isEqualTo("address")
            assertThat(address.get("href").asString()).endsWith("/default/data-types/address")
            assertThat(address.at("/schema/properties/city/type").asString()).isEqualTo("string")
            assertThat(root.at("/catalog/key").asString()).isEqualTo("default")
            // Only the editor reads them.
            assertThat(view).doesNotContain("data-contract-data-types")
        }
    }

    /** The type badge in the row whose name is [name]. */
    private fun typeOf(page: String, name: String): String = page.substringAfter(">$name</code>").substringAfter("badge-outline").substringAfter(">").substringBefore("<").trim()

    /** The style on the `<code>` holding [name]. */
    private fun nameStyle(page: String, name: String): String = page.substringBefore(">$name</code>").substringAfterLast("<code").substringAfter("style=\"").substringBefore("\"")
}

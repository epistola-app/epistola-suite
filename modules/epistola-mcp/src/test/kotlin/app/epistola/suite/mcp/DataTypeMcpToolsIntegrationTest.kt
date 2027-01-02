// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.datatypes.queries.GetDataType
import app.epistola.suite.mcp.dto.DataTypeUsageInfo
import app.epistola.suite.mcp.tools.DataContractMcpTools
import app.epistola.suite.mcp.tools.DataTypeMcpTools
import app.epistola.suite.mcp.tools.ReadyMcpTools
import app.epistola.suite.mcp.tools.TemplateMcpTools
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.EpistolaPrincipal
import app.epistola.suite.security.TenantRole
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.default
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/**
 * The MCP data type tools (contract ADR 0009): a data type is created, read, changed and marked
 * ready; what includes it is listed; a contract including it is bundled; and a template's
 * `checkFormats` is set through `update_data_contract`.
 */
class DataTypeMcpToolsIntegrationTest : IntegrationTestBase() {

    @Autowired private lateinit var dataTypeTools: DataTypeMcpTools

    @Autowired private lateinit var contractTools: DataContractMcpTools

    @Autowired private lateinit var templateTools: TemplateMcpTools

    @Autowired private lateinit var readyTools: ReadyMcpTools

    private val address = """{"type":"object","properties":{"street":{"type":"string"},"city":{"type":"string"}}}"""

    /** Like the API-key filter: a tenant-scoped service principal whose `users` row exists, as a write records who made it. */
    private fun <T> runAsApiKey(tenantId: TenantId, block: () -> T): T = UUID.randomUUID().let { keyId ->
        runAs(
            EpistolaPrincipal(
                userId = UserKey.of(keyId),
                externalId = "apikey:$keyId",
                email = "apikey-$keyId@npa.epistola",
                displayName = "Test API Key",
                tenantMemberships = mapOf(tenantId.key to TenantRole.entries.toSet()),
                globalRoles = emptySet(),
                platformRoles = emptySet(),
                currentTenantId = tenantId.key,
            ),
            block,
        )
    }

    @Test
    fun `a data type is created, changed and marked ready, and a contract that includes it is listed as a use and bundled`() {
        val tenantId = TenantId(createTenant("MCP Data Type Tenant").id)
        runAsApiKey(tenantId) {
            val created = dataTypeTools.createDataType(
                catalogId = "default",
                dataTypeId = "address",
                name = "Address",
                schema = address,
                description = "Where letters go",
                tags = listOf("party"),
                dataExamples = """[{"key":"utrecht","name":"Utrecht","data":{"city":"Utrecht"}}]""",
            )
            assertThat(created.dataExamples.map { it.key }).containsExactly("utrecht")

            // Only the name is given: the rest is kept.
            val renamed = dataTypeTools.updateDataType(catalogId = "default", dataTypeId = "address", name = "Postal address", description = null, tags = null, schema = null, dataExamples = null, expectedRevision = created.revision)
            assertThat(renamed.name).isEqualTo("Postal address")
            assertThat(renamed.description).isEqualTo("Where letters go")
            assertThat(renamed.schema).isEqualTo(created.schema)
            assertThat(dataTypeTools.listDataTypes(catalogId = "default", search = null, tag = "party", page = null).map { it.id }).containsExactly("address")

            val changes = readyTools.markDataTypeReady(catalogId = "default", dataTypeId = "address")
            assertThat(changes.resources.single { it.type == "dataType" && it.key == "address" }.ready).isTrue()

            templateTools.createTemplate(catalogId = "default", templateId = "letter", name = "Letter", themeId = null, themeCatalogId = null, variantAttributes = null)
            val contract = contractTools.updateDataContract(
                catalogId = "default",
                templateId = "letter",
                dataModel = """{"type":"object","properties":{"to":{"${'$'}ref":"epistola:dataType/address","required":["city"]}}}""",
                dataExamples = """[{"key":"first","name":"First","data":{"to":{"city":"Utrecht"}}}]""",
                checkFormats = false,
            )
            assertThat(contract.checkFormats).isFalse()

            assertThat(dataTypeTools.listDataTypeUsages(catalogId = "default", dataTypeId = "address", page = null))
                .containsExactly(DataTypeUsageInfo("template", "letter", "Letter", narrowed = true))
            val bundled = contractTools.getBundledDataContract(catalogId = "default", templateId = "letter")!!
            assertThat(bundled.at("/properties/to/\$ref").asString()).isEqualTo("#/\$defs/address")
            assertThat(bundled.at("/\$defs/address/properties/city/type").asString()).isEqualTo("string")
        }
    }

    @Test
    fun `a change without a revision keeps what another change stored while it waited`() {
        val tenantId = TenantId(createTenant("MCP Data Type Race Tenant").id)
        runAsApiKey(tenantId) { dataTypeTools.createDataType(catalogId = "default", dataTypeId = "address", name = "Address", schema = address, description = null, tags = null, dataExamples = null) }
        val stricter = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string", "minLength" to 1)))
        val id = DataTypeId(DataTypeKey.of("address"), CatalogId.default(tenantId))

        val renamed = whileHeldOpen(
            hold = { UpdateDataType(id, "Address", schema = stricter, catalogVersion = null).execute() },
            contend = {
                runAsApiKey(tenantId) {
                    dataTypeTools.updateDataType(catalogId = "default", dataTypeId = "address", name = "Postal address", description = null, tags = null, schema = null, dataExamples = null)
                }
            },
        )

        assertThat(renamed.name).isEqualTo("Postal address")
        val stored = withMediator { GetDataType(id, catalogVersion = null).query() }!!
        assertThat(stored.schema).`as`("the schema stored while the rename waited").isEqualTo(stricter)
    }

    @Test
    fun `a data type that is not there reads as null, and its usages are refused`() {
        val tenantId = TenantId(createTenant("MCP Missing Data Type Tenant").id)

        assertThat(runAsApiKey(tenantId) { dataTypeTools.getDataType(catalogId = "default", dataTypeId = "missing") }).isNull()
        assertThatThrownBy { runAsApiKey(tenantId) { dataTypeTools.listDataTypeUsages(catalogId = "default", dataTypeId = "missing", page = null) } }
            .hasMessageContaining("missing")
    }
}

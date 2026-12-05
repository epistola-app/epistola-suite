// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker.BreakingChangeType
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.contracts.queries.CheckDataContractChange
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.default
import app.epistola.suite.testing.withRequiredDataExample
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/** The editor's breaking-change warning: a draft schema measured against the stored contract. */
class CheckDataContractChangeTest : IntegrationTestBase() {

    private val objectMapper = ObjectMapper()
    private lateinit var templateId: TemplateId

    private fun schema(json: String): ObjectNode = objectMapper.readValue(json, ObjectNode::class.java)

    private val stored = """{"type":"object","properties":{"name":{"type":"string"},"note":{"type":["string","null"]}}}"""

    private fun check(dataModel: String?) = withMediator {
        CheckDataContractChange(templateId, dataModel?.let { schema(it) }, catalogVersion = null).query()
    }

    @BeforeEach
    fun createTemplate() {
        val tenant = createTenant("Contract change")
        templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(TenantId(tenant.id)))
        withMediator { CreateDocumentTemplate(id = templateId, name = "contract", catalogVersion = null).execute().withRequiredDataExample() }
    }

    @Test
    fun `a template without a schema has nothing to break`() {
        assertThat(check("""{"type":"object","required":["name"],"properties":{"name":{"type":"string"}}}""")!!.breakingChanges).isEmpty()
    }

    @Test
    fun `measures the draft against the stored contract`() {
        withMediator { UpdateDataContract(templateId, dataModel = schema(stored), catalogVersion = null).execute() }

        val result = check("""{"type":"object","required":["name"],"properties":{"name":{"type":"string"},"note":{"type":"string"}}}""")!!

        assertThat(result.breakingChanges.map { it.type to it.description }).containsExactly(
            BreakingChangeType.MADE_REQUIRED to "\"name\" is now required",
            BreakingChangeType.CONSTRAINT_NARROWED to "\"note\" no longer accepts null",
        )
    }

    @Test
    fun `the stored contract itself and a wider one break nothing`() {
        withMediator { UpdateDataContract(templateId, dataModel = schema(stored), catalogVersion = null).execute() }

        assertThat(check(stored)!!.breakingChanges).isEmpty()
        assertThat(check("""{"type":"object","properties":{"name":{"type":["string","null"]},"note":{"type":["string","null"]},"extra":{"type":"integer"}}}""")!!.breakingChanges).isEmpty()
    }

    @Test
    fun `saving no schema removes the contract`() {
        withMediator { UpdateDataContract(templateId, dataModel = schema(stored), catalogVersion = null).execute() }

        assertThat(check(null)!!.breakingChanges.map { it.description }).containsExactly("Schema removed entirely")
    }
}

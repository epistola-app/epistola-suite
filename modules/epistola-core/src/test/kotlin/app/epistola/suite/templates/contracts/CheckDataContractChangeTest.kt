// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.suite.catalog.CatalogKey
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.EpistolaPrincipal
import app.epistola.suite.security.PermissionDeniedException
import app.epistola.suite.security.TenantRole
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.contracts.queries.CheckDataContractChange
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withRequiredDataExample
import app.epistola.suite.testing.withoutSystemCatalog
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.util.UUID

/**
 * The contract editor's check, dispatched: the schema about to be saved measured against the
 * contract in the draft's base release, the one the release's number is measured against, rather
 * than against what the draft stored before.
 */
class CheckDataContractChangeTest : IntegrationTestBase() {

    private val letters = CatalogKey.of("letters")
    private val json = ObjectMapper()

    private fun schema(value: String): ObjectNode = json.readValue(value, ObjectNode::class.java)
    private fun catalog(tenant: TenantKey) = testCatalog(TenantId(tenant), letters)
    private fun invoice(tenant: TenantKey) = TemplateId(TemplateKey.of("invoice"), catalog(tenant))

    private val releasedContract = """{"type":"object","properties":{"name":{"type":"string"},"note":{"type":["string","null"]}}}"""
    private val noteNotNull = """{"type":"object","properties":{"name":{"type":"string"},"note":{"type":"string"}}}"""

    /** A tenant whose catalog `letters` holds template `invoice` with [contract], released as 1.0.0 when [release]. */
    private fun tenantWith(name: String, contract: String?, release: Boolean = true): TenantKey = withMediator {
        val tenant = createTenant(name).id
        CreateCatalog(tenant, letters, "Letters").execute()
        withoutSystemCatalog(catalog(tenant))
        CreateDocumentTemplate(invoice(tenant), "Invoice", catalogVersion = null).execute().withRequiredDataExample()
        if (contract != null) UpdateDataContract(invoice(tenant), dataModel = schema(contract), catalogVersion = null).execute()
        if (release) mediator.releaseNext(catalog(tenant))
        tenant
    }

    private fun save(tenant: TenantKey, contract: String) = withMediator {
        UpdateDataContract(invoice(tenant), dataModel = schema(contract), catalogVersion = null).execute()
    }

    private fun check(tenant: TenantKey, next: String?, template: TemplateId = invoice(tenant)) = withMediator {
        CheckDataContractChange(template, next?.let { schema(it) }).query()
    }

    @Test
    fun `a catalog never released has nothing to measure against, so nothing breaks`() {
        val tenant = tenantWith("Contract check unreleased", releasedContract, release = false)

        val result = check(tenant, """{"type":"object","properties":{"name":{"type":"integer"}}}""")

        assertThat(result.base).isNull()
        assertThat(result.breakingChanges).isEmpty()
    }

    @Test
    fun `measures the next schema against the released contract`() {
        val tenant = tenantWith("Contract check released", releasedContract)

        val result = check(tenant, noteNotNull)

        assertThat(result.base).isEqualTo("1.0.0")
        assertThat(result.breakingChanges.map { it.description }).containsExactly("\"note\" no longer accepts null")
        assertThat(result.added).isEqualTo(result.breakingChanges)
    }

    @Test
    fun `a field added since the release and changed again breaks nobody`() {
        val tenant = tenantWith("Contract check new field", releasedContract)
        save(tenant, """{"type":"object","properties":{"name":{"type":"string"},"note":{"type":["string","null"]},"amount":{"type":"string"}}}""")

        // Against the saved draft this is a type change; no caller of release 1.0.0 sends `amount`.
        val result = check(tenant, """{"type":"object","properties":{"name":{"type":"string"},"note":{"type":["string","null"]},"amount":{"type":"number"}}}""")

        assertThat(result.base).isEqualTo("1.0.0")
        assertThat(result.breakingChanges).isEmpty()
    }

    @Test
    fun `a break the stored draft already makes stays, but is not what the save adds`() {
        val tenant = tenantWith("Contract check saved break", releasedContract)
        save(tenant, noteNotNull)

        val result = check(tenant, """{"type":"object","properties":{"name":{"type":"string"},"note":{"type":"string"},"extra":{"type":"string"}}}""")

        assertThat(result.breakingChanges.map { it.description }).containsExactly("\"note\" no longer accepts null")
        assertThat(result.added).isEmpty()
    }

    @Test
    fun `undoing a saved break leaves nothing to warn about`() {
        val tenant = tenantWith("Contract check undone break", releasedContract)
        save(tenant, noteNotNull)

        assertThat(check(tenant, releasedContract).breakingChanges).isEmpty()
    }

    @Test
    fun `a template the base release does not have breaks nobody`() {
        val tenant = tenantWith("Contract check new template", releasedContract)
        val reminder = TemplateId(TemplateKey.of("reminder"), catalog(tenant))
        withMediator { CreateDocumentTemplate(reminder, "Reminder", catalogVersion = null).execute() }

        val result = check(tenant, noteNotNull, reminder)

        assertThat(result.base).isEqualTo("1.0.0")
        assertThat(result.breakingChanges).isEmpty()
    }

    @Test
    fun `comparing a schema of one's own is for who may edit the template`() {
        val tenant = tenantWith("Contract check permission", releasedContract)
        fun member(vararg roles: TenantRole) = EpistolaPrincipal(
            userId = UserKey.of(UUID.randomUUID().toString()),
            externalId = "contract-check-${UUID.randomUUID()}",
            email = "member@example.com",
            displayName = "Member",
            tenantMemberships = mapOf(tenant to roles.toSet()),
            currentTenantId = tenant,
        )

        assertThatThrownBy { runAs(member(TenantRole.CONTENT_VIEWER)) { CheckDataContractChange(invoice(tenant), schema(noteNotNull)).query() } }
            .isInstanceOf(PermissionDeniedException::class.java)
        assertThat(runAs(member(TenantRole.CONTENT_VIEWER, TenantRole.CONTENT_AUTHOR)) { CheckDataContractChange(invoice(tenant), schema(noteNotNull)).query() }.breakingChanges).hasSize(1)
    }

    @Test
    fun `adding a contract to a template released without one is breaking, as the release counts it`() {
        val tenant = tenantWith("Contract check added contract", contract = null)

        val result = check(tenant, releasedContract)

        assertThat(result.breakingChanges.map { it.description }).containsExactly("A data contract was added, which rejects input accepted before")
        assertThat(check(tenant, null).breakingChanges).isEmpty()
    }
}

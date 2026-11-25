// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.audit

import app.epistola.suite.audit.queries.ListAuditEntries
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.EpistolaPrincipal
import app.epistola.suite.security.PlatformRole
import app.epistola.suite.security.TenantRole
import app.epistola.suite.tenants.commands.CreateTenant
import app.epistola.suite.testing.IntegrationTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * A tenant's Audit viewer shows that tenant's rows only. Installation-level actions (creating or
 * deleting a tenant) are recorded without a tenant and name other tenants and platform staff, so
 * only a platform role reads them (EPIS-2026-012).
 */
class AuditTenantScopeIT : IntegrationTestBase() {

    private fun principal(tenantKey: TenantKey, platformRoles: Set<PlatformRole> = emptySet()) = EpistolaPrincipal(
        userId = UserKey.of(UUID.randomUUID().toString()),
        externalId = "audit-scope-${UUID.randomUUID()}",
        email = "auditor@example.com",
        displayName = "Auditor",
        tenantMemberships = mapOf(tenantKey to setOf(TenantRole.TENANT_ADMINISTRATOR)),
        platformRoles = platformRoles,
        currentTenantId = tenantKey,
    )

    @Test
    fun `a tenant administrator does not see another tenant's creation`() {
        val tenant = createTenant("Audit Scope")
        val other = TenantKey.of("scope-${UUID.randomUUID().toString().take(8)}")
        withMediator { CreateTenant(id = other, name = "Someone else").execute() }

        val asAdmin = runAs(principal(tenant.id)) { ListAuditEntries(tenantId = tenant.id, action = "CreateTenant", limit = 200).query() }
        assertThat(asAdmin.map { it.entityId }).doesNotContain(other.value)
        assertThat(asAdmin).allSatisfy { assertThat(it.tenantKey).isEqualTo(tenant.id) }

        val asObserver = runAs(principal(tenant.id, setOf(PlatformRole.PLATFORM_OBSERVER))) {
            ListAuditEntries(tenantId = tenant.id, action = "CreateTenant", limit = 200).query()
        }
        assertThat(asObserver.map { it.entityId }).contains(other.value)
    }
}

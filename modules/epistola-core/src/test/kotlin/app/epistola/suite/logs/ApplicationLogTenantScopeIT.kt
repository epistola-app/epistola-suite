// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.logs

import app.epistola.suite.common.UUIDv7
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.logs.queries.ListApplicationLogs
import app.epistola.suite.mediator.query
import app.epistola.suite.observability.NodeIdentity
import app.epistola.suite.security.EpistolaPrincipal
import app.epistola.suite.security.PlatformRole
import app.epistola.suite.security.TenantRole
import app.epistola.suite.testing.IntegrationTestBase
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import java.time.OffsetDateTime
import java.util.UUID

/**
 * A tenant's Logs viewer shows that tenant's rows only. A row without a tenant is written by
 * installation-level work — a sign-in before its tenant is known, a worker that serves every
 * tenant — and may name anyone, so only a platform role reads it (EPIS-2026-012).
 */
class ApplicationLogTenantScopeIT : IntegrationTestBase() {

    @Autowired private lateinit var jdbi: Jdbi

    @Autowired private lateinit var nodeIdentity: NodeIdentity

    @Autowired private lateinit var objectMapper: ObjectMapper

    private fun principal(tenantKey: app.epistola.suite.common.ids.TenantKey, platformRoles: Set<PlatformRole> = emptySet()) = EpistolaPrincipal(
        userId = UserKey.of(UUID.randomUUID().toString()),
        externalId = "log-scope-${UUID.randomUUID()}",
        email = "viewer@example.com",
        displayName = "Viewer",
        tenantMemberships = mapOf(tenantKey to setOf(TenantRole.TENANT_ADMINISTRATOR)),
        platformRoles = platformRoles,
        currentTenantId = tenantKey,
    )

    @Test
    fun `a tenant administrator sees the tenant's rows and none without a tenant`() {
        val tenant = createTenant("Log Scope")
        val marker = "scope-${UUID.randomUUID()}"
        val ingestor = ApplicationLogIngestor(jdbi, nodeIdentity, objectMapper, SimpleMeterRegistry(), ApplicationLogProperties())
        fun record(tenantKey: String?, message: String) = ApplicationLogRecord(
            id = UUIDv7.generate(),
            occurredAt = OffsetDateTime.now(testClock),
            level = "INFO",
            logger = "scope.test",
            message = "$marker $message",
            thread = "test",
            tenantKey = tenantKey,
            traceId = null,
            spanId = null,
            exception = null,
            attributes = null,
        )
        ingestor.enqueue(record(tenant.id.value, "own row"))
        ingestor.enqueue(record(null, "OIDC login provisioned user user=someone@other-org.example"))
        ingestor.enqueue(record("some-other-tenant", "another tenant's row"))
        ingestor.flush()

        val asAdmin = runAs(principal(tenant.id)) { ListApplicationLogs(tenantId = tenant.id, search = marker, limit = 50).query() }
        assertThat(asAdmin.map { it.message }).containsExactly("$marker own row")

        val asObserver = runAs(principal(tenant.id, setOf(PlatformRole.PLATFORM_OBSERVER))) {
            ListApplicationLogs(tenantId = tenant.id, search = marker, limit = 50).query()
        }
        assertThat(asObserver.map { it.message }).containsExactlyInAnyOrder(
            "$marker own row",
            "$marker OIDC login provisioned user user=someone@other-org.example",
        )
    }
}

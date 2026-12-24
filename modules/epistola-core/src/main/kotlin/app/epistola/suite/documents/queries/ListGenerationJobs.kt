// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.queries

import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.documents.DocumentVisibility
import app.epistola.suite.documents.interactive.InteractiveStates
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.model.RequestStatus
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.mapTo
import org.springframework.stereotype.Component

/**
 * Query to list generation jobs for a tenant.
 *
 * @property tenantId Tenant that owns the jobs
 * @property status Optional status filter
 * @property limit Maximum number of results (default: 50)
 * @property offset Pagination offset (default: 0)
 */
data class ListGenerationJobs(
    val tenantId: TenantKey,
    val status: RequestStatus? = null,
    val limit: Int = 50,
    val offset: Int = 0,
) : Query<List<DocumentGenerationRequest>>,
    RequiresPermission {
    override val permission get() = Permission.DOCUMENT_VIEW
    override val tenantKey get() = tenantId
}

@Component
class ListGenerationJobsHandler(
    private val jdbi: Jdbi,
    private val interactiveStates: InteractiveStates,
) : QueryHandler<ListGenerationJobs, List<DocumentGenerationRequest>> {

    override fun handle(query: ListGenerationJobs): List<DocumentGenerationRequest> = jdbi.withHandle<List<DocumentGenerationRequest>, Exception> { handle ->
        val sql = StringBuilder(
            """
            SELECT id, batch_id, tenant_key, catalog_key, registry, namespace, template_key, variant_key, version_key, environment_key, release_version, draft_id, draft_label, catalog_version_id,
                   data, filename, correlation_id, routing_key, context, document_key, status, claimed_by, claimed_at,
                   error_message, created_at, started_at, completed_at, expires_at, cancel_reason, submitted_at, is_interactive
            FROM document_generation_requests
            WHERE tenant_key = :tenantId
            """,
        )

        if (query.status != null) {
            sql.append(" AND status = :status")
        }
        val visibility = DocumentVisibility.current()
        sql.append(" ").append(visibility.predicate("application_id"))

        sql.append(" ORDER BY created_at DESC")
        sql.append(" LIMIT :limit OFFSET :offset")

        val q = handle.createQuery(sql.toString())
            .bind("tenantId", query.tenantId)
            .bind("limit", query.limit)
            .bind("offset", query.offset)
            .let(visibility::bindTo)

        if (query.status != null) {
            q.bind("status", query.status.name)
        }

        interactiveStates.attach(handle, q.mapTo<DocumentGenerationRequest>().list(), withLinks = false)
    }
}

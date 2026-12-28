// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.queries

import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.documents.DocumentVisibility
import app.epistola.suite.documents.interactive.InteractiveStates
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.mapTo
import org.springframework.stereotype.Component

/**
 * Result of GetGenerationJob query.
 *
 * In the flattened structure, each request IS a complete job (contains all data).
 * The `items` list contains a single element (the request itself) for API compatibility.
 */
data class GenerationJobResult(
    val request: DocumentGenerationRequest,
    val items: List<DocumentGenerationRequest>,
)

/**
 * Query to get a generation job.
 *
 * @property tenantId Tenant that owns the job
 * @property requestId The generation request ID
 */
data class GetGenerationJob(
    val tenantId: TenantKey,
    val requestId: GenerationRequestKey,
) : Query<GenerationJobResult?>,
    RequiresPermission {
    override val permission get() = Permission.DOCUMENT_VIEW
    override val tenantKey get() = tenantId
}

@Component
class GetGenerationJobHandler(
    private val jdbi: Jdbi,
    private val interactiveStates: InteractiveStates,
) : QueryHandler<GetGenerationJob, GenerationJobResult?> {

    override fun handle(query: GetGenerationJob): GenerationJobResult? = jdbi.withHandle<GenerationJobResult?, Exception> { handle ->
        val visibility = DocumentVisibility.current()
        // Get request with all data (in flattened structure, request IS the item)
        val request = handle.createQuery(
            """
            SELECT id, batch_id, tenant_key, catalog_key, registry, namespace, template_key, variant_key, version_key, environment_key, release_version, draft_id, draft_label, catalog_version_id, recoveries,
                   data, filename, correlation_id, routing_key, context, document_key, status, claimed_by, claimed_at,
                   error_message, created_at, started_at, completed_at, expires_at, cancel_reason, submitted_at, is_interactive
            FROM document_generation_requests
            WHERE id = :requestId
              AND tenant_key = :tenantId
              ${visibility.predicate("application_id")}
            """,
        )
            .bind("requestId", query.requestId)
            .bind("tenantId", query.tenantId)
            .let(visibility::bindTo)
            .mapTo<DocumentGenerationRequest>()
            .findOne()
            .orElse(null)
            ?.let { interactiveStates.attach(handle, listOf(it), withLinks = true).single() }
            ?: return@withHandle null

        // For API compatibility, return request as both the job and a single-item list
        GenerationJobResult(request, listOf(request))
    }
}

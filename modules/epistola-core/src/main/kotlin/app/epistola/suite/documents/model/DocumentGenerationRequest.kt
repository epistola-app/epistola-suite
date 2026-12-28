// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.model

import app.epistola.suite.common.ids.BatchKey
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DocumentKey
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.common.ids.VersionKey
import app.epistola.suite.documents.interactive.InteractiveState
import org.jdbi.v3.json.Json
import tools.jackson.databind.node.ObjectNode
import java.time.OffsetDateTime

/**
 * A document generation request.
 *
 * Each request represents a SINGLE document to generate.
 * Multiple requests can be grouped together using [batchId] for batch tracking.
 *
 * This flattened structure enables:
 * - True horizontal scaling (each request can be claimed independently by any instance)
 * - Simpler execution model (no item-level concurrency complexity)
 * - Better failure isolation (one failed document doesn't affect others)
 *
 * @property id Unique request identifier (UUIDv7)
 * @property batchId Optional batch identifier grouping related requests
 * @property tenantId Tenant that submitted this request
 * @property templateId Template to use for generation
 * @property variantId Variant of the template to use
 * @property versionId Explicit version ID (mutually exclusive with environmentId)
 * @property environmentId Environment to determine version from (mutually exclusive with versionId)
 * @property data JSON data to populate the template
 * @property filename Requested filename for the generated document
 * @property correlationId Client-provided ID for tracking documents across systems
 * @property routingKey Optional routing key for the v0.3 result-collection mechanism;
 *   determines which consumer node receives the result (via `murmur3(routingKey) % 64`).
 *   Null means "let the emitter default to the request id" — the row in `generation_results`
 *   always gets a non-null partition computed from this field or its fallback.
 * @property documentId ID of the generated document (set when completed successfully)
 * @property status Current status of the request
 * @property claimedBy Instance identifier (hostname-pid) that claimed this job
 * @property claimedAt When the job was claimed by an instance
 * @property errorMessage Error message if the request failed
 * @property createdAt When the request was created
 * @property startedAt When processing started
 * @property completedAt When processing completed (success or failure)
 * @property expiresAt When this request should be cleaned up
 */
data class DocumentGenerationRequest(
    val id: GenerationRequestKey,
    val batchId: BatchKey?,
    val tenantKey: TenantKey,
    val catalogKey: CatalogKey,
    val templateKey: TemplateKey,
    val variantKey: VariantKey,
    val versionKey: VersionKey?,
    val environmentKey: EnvironmentKey?,
    /**
     * The registry and namespace of [catalogKey] when the request was accepted (stored with it).
     * Defaulted, like [releaseVersion], so a SELECT that does not ask for them still maps.
     */
    val registry: String? = null,
    val namespace: String? = null,
    /**
     * The catalog release this request renders, bound when it was accepted. Null for requests
     * accepted before 2.0, which name a [versionKey] or an [environmentKey] instead. Defaulted, like
     * [routingKey], so a SELECT that does not ask for `release_version` still maps.
     */
    val releaseVersion: String? = null,
    /** The draft this request renders, live, when its environment follows one; null for a release. */
    val draftId: String? = null,
    /** The draft's name when the request was accepted. */
    val draftLabel: String? = null,
    /** The id of the catalog version rendered, a release's or a draft's (contract `versionId`); null before 2.0. */
    val catalogVersionId: String? = null,
    /** Times it was taken back from a node that stopped while rendering it (stale-job recovery). */
    val recoveries: Int = 0,
    @Json val data: ObjectNode,
    val filename: String?,
    val correlationId: String?,
    /**
     * Default null so existing SELECT statements that don't yet ask for `routing_key`
     * continue to map cleanly. Queries that need the value should add it to their
     * column list explicitly.
     */
    val routingKey: String? = null,
    val documentKey: DocumentKey?,
    val status: RequestStatus,
    val claimedBy: String?,
    val claimedAt: OffsetDateTime?,
    val errorMessage: String?,
    val createdAt: OffsetDateTime,
    val startedAt: OffsetDateTime?,
    val completedAt: OffsetDateTime?,
    val expiresAt: OffsetDateTime?,
    /** Why it was cancelled; null unless [status] is CANCELLED, and for requests cancelled before 2.1. */
    val cancelReason: CancelReason? = null,
    /** When its form was submitted; null for a request that never waited for input. */
    val submittedAt: OffsetDateTime? = null,
    /**
     * Whether it was created with `interactive`, so it has a form row. Every other request skips the
     * form table entirely. Defaulted so a SELECT that does not ask for `is_interactive` still maps; a query
     * whose caller decides on it must select it.
     */
    val isInteractive: Boolean = false,
    /**
     * The form of a request created with `interactive`, when the reading query loaded it; null for a
     * request without one (contract ADR 0011). Never mapped from a column.
     */
    val interactive: InteractiveState? = null,
    /**
     * The caller's own context (contract 2.2, `context`), returned unchanged with the result; null when
     * it gave none. Defaulted so a SELECT that does not ask for `context` still maps: only the queries
     * that answer it select it.
     */
    @Json val context: Map<String, String>? = null,
) {
    /** Its catalog, by the name recorded on acceptance (ADR 0034, section 9). */
    val catalogId: app.epistola.suite.common.ids.CatalogId get() = app.epistola.suite.common.ids.CatalogId(requireNotNull(namespace) { "Request $id names no namespace" }, catalogKey, app.epistola.suite.common.ids.TenantId(tenantKey))
    init {
        require(versionKey != null || environmentKey != null || releaseVersion != null || draftId != null) {
            "A request renders a release, an environment's deployment, or (before 2.0) a version"
        }
    }

    /**
     * Check if the request is in a terminal state (cannot be modified).
     */
    val isTerminal: Boolean
        get() = status in setOf(RequestStatus.COMPLETED, RequestStatus.FAILED, RequestStatus.CANCELLED)

    /**
     * Check if the request can be cancelled.
     */
    val isCancellable: Boolean
        get() = status in setOf(RequestStatus.AWAITING_INPUT, RequestStatus.PENDING, RequestStatus.IN_PROGRESS)

    /**
     * Check if this request is part of a batch.
     */
    val isPartOfBatch: Boolean
        get() = batchId != null
}

/** Every column [DocumentGenerationRequest] maps, for a query that reads or returns a whole request. */
const val GENERATION_REQUEST_COLUMNS = """
    id, batch_id, tenant_key, catalog_key, registry, namespace, template_key, variant_key, version_key, environment_key,
    release_version, draft_id, draft_label, catalog_version_id, recoveries, data, filename, correlation_id, routing_key, document_key, status,
    claimed_by, claimed_at, error_message, created_at, started_at, completed_at, expires_at, cancel_reason, submitted_at, is_interactive
"""

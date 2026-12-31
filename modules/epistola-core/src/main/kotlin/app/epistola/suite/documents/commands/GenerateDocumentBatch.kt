// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.commands

import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.common.NotAudited
import app.epistola.suite.common.NotEventLogged
import app.epistola.suite.common.ids.BatchKey
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.documents.CallerContexts
import app.epistola.suite.documents.DefaultVariantNotFoundException
import app.epistola.suite.documents.DocumentVisibility
import app.epistola.suite.documents.EnvironmentNotFoundException
import app.epistola.suite.documents.NoPublishedVersionException
import app.epistola.suite.documents.TemplateVariantNotFoundException
import app.epistola.suite.documents.VersionNotFoundException
import app.epistola.suite.documents.model.RequestStatus
import app.epistola.suite.environments.DeploymentUsage
import app.epistola.suite.generation.release.ReleaseRef
import app.epistola.suite.generation.release.ReleaseTargetResolver
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.templates.services.VariantResolver
import app.epistola.suite.templates.services.VariantSelectionCriteria
import app.epistola.suite.texts.StandardTexts
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.mapTo
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * Individual item in a batch generation request.
 *
 * Variant can be specified either explicitly via [variantId] or resolved automatically
 * via [variantSelectionCriteria]. Exactly one of the two must be set.
 *
 * The release is chosen as for [GenerateDocument]: [releaseVersion] is a version selector, and
 * [environmentId] limits the candidates to the releases that environment serves. [context] is the
 * caller's own, stored and returned as for [GenerateDocument]; [GenerateDocumentBatch] checks it,
 * because only the batch knows the item's place in it.
 */
data class BatchGenerationItem(
    /** The template's catalog, by its address (ADR 0034, section 9). */
    val catalog: CatalogId,
    val templateId: TemplateKey,
    val variantId: VariantKey? = null,
    val variantSelectionCriteria: VariantSelectionCriteria? = null,
    val releaseVersion: String? = null,
    val environmentId: EnvironmentKey? = null,
    val data: ObjectNode,
    val filename: String?,
    val correlationId: String? = null,
    val routingKey: String? = null,
    val context: Map<String, String>? = null,
) {
    val catalogKey: CatalogKey get() = catalog.key

    init {
        require(variantId == null || variantSelectionCriteria == null) {
            "Cannot specify both variantId and variantSelectionCriteria"
        }
    }
}

/**
 * Exception thrown when batch validation fails due to duplicate correlationIds or filenames.
 */
class BatchValidationException(
    val duplicateCorrelationIds: List<String>,
    val duplicateFilenames: List<String>,
) : IllegalArgumentException(buildMessage(duplicateCorrelationIds, duplicateFilenames)) {
    companion object {
        private fun buildMessage(correlationIds: List<String>, filenames: List<String>): String {
            val parts = mutableListOf<String>()
            if (correlationIds.isNotEmpty()) {
                parts.add("Duplicate correlationIds: ${correlationIds.joinToString(", ")}")
            }
            if (filenames.isNotEmpty()) {
                parts.add("Duplicate filenames: ${filenames.joinToString(", ")}")
            }
            return parts.joinToString("; ")
        }
    }
}

/**
 * Command to generate multiple documents asynchronously in a batch.
 *
 * Creates N requests (one per item) grouped by a batch_id.
 *
 * @property tenantId Tenant that owns the templates
 * @property items List of items to generate
 */
data class GenerateDocumentBatch(
    val tenantId: TenantKey,
    val items: List<BatchGenerationItem>,
    /**
     * Default routing key applied to items that don't specify their own. Per the v0.3 spec:
     * item-level wins; this is the batch-level fallback; if both are absent the emitter
     * uses the request id at terminal-state time.
     */
    val batchRoutingKey: String? = null,
) : Command<BatchKey>,
    RequiresPermission,
    NotAudited,
    NotEventLogged {
    override val permission get() = Permission.DOCUMENT_GENERATE
    override val tenantKey get() = tenantId

    init {
        require(items.isNotEmpty()) { "At least one item is required" }
        require(items.all { it.catalog.tenantKey == tenantId }) { "Every item's catalog is of the tenant" }
        items.forEachIndexed { index, item -> CallerContexts.validate("items[$index].context", item.context) }
        validateUniqueness()
    }

    private fun validateUniqueness() {
        val duplicateCorrelationIds = items.mapNotNull { it.correlationId }
            .groupingBy { it }.eachCount().filter { it.value > 1 }.keys.toList()
        val duplicateFilenames = items.mapNotNull { it.filename }
            .groupingBy { it }.eachCount().filter { it.value > 1 }.keys.toList()

        if (duplicateCorrelationIds.isNotEmpty() || duplicateFilenames.isNotEmpty()) {
            throw BatchValidationException(duplicateCorrelationIds, duplicateFilenames)
        }
    }
}

@Component
class GenerateDocumentBatchHandler(
    private val jdbi: Jdbi,
    private val releaseTargetResolver: ReleaseTargetResolver,
    private val usage: DeploymentUsage,
    private val standardTexts: StandardTexts,
    private val objectMapper: ObjectMapper,
) : CommandHandler<GenerateDocumentBatch, BatchKey> {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun handle(command: GenerateDocumentBatch): BatchKey {
        log.info("Generating batch documents={} tenant={}", command.items.size, command.tenantId)
        // Every item renders a release, resolved once per (version selector, environment, catalog) for
        // the whole batch: the highest candidate satisfying the selector, among the releases its
        // environment serves or, without one, every release that kept its content. A release cut or
        // deployed while the batch is being accepted does not split it across releases.
        val selections = command.items
            .map { Triple(it.releaseVersion, it.environmentId, it.catalog) }
            .distinct()
            .associateWith { (selector, environment, catalog) ->
                releaseTargetResolver.select(catalog, environment, selector)
            }
        val targets = command.items.map { item ->
            releaseTargetResolver.resolveIn(
                item.catalog,
                selections.getValue(Triple(item.releaseVersion, item.environmentId, item.catalog)),
                item.templateId,
                item.variantId,
                item.variantSelectionCriteria,
            )
        }

        // Each standard text an item names, filled in from its data (ADR 0059, rule 5); one that cannot
        // be refuses the batch, naming the item.
        val letters = command.items.mapIndexed { index, item ->
            val letter = standardTexts.fill(TemplateId(item.templateId, item.catalog), targets[index].variantKey, StandardTexts.at(item.catalog, targets[index]), item.data)
            letter.problems.firstOrNull()?.let { throw ValidationException("items[$index].data" + (if (it.field.isEmpty()) "" else ".${it.field}"), it.message, it.code) }
            letter
        }

        return jdbi.inTransaction<BatchKey, Exception> { handle ->
            val batchId = BatchKey.generate()
            handle.createUpdate(
                """
                INSERT INTO document_generation_batches (
                    id, tenant_key, total_count
                )
                VALUES (:batchId, :tenantId, :totalCount)
                """,
            )
                .bind("batchId", batchId)
                .bind("tenantId", command.tenantId)
                .bind("totalCount", command.items.size)
                .execute()

            val batch = handle.prepareBatch(
                """
                INSERT INTO document_generation_requests (
                    id, batch_id, tenant_key, catalog_key, registry, namespace, template_key, variant_key, version_key,
                    environment_key, release_version, draft_id, draft_label, catalog_version_id, template_resource_id, data, filename, correlation_id, routing_key, document_key, status,
                    application_id, context, standard_texts
                )
                VALUES (:id, :batchId, :tenantId, :catalogKey,
                        (SELECT registry FROM catalogs WHERE tenant_key = :tenantId AND catalog_id = epistola_catalog_id(:tenantId, :catalogKey_ns, :catalogKey)),
                        (SELECT namespace FROM catalogs WHERE tenant_key = :tenantId AND catalog_id = epistola_catalog_id(:tenantId, :catalogKey_ns, :catalogKey)),
                        :templateId, :variantId, NULL, :environmentId,
                        :releaseVersion, :draftId, :draftLabel,
                        COALESCE(:draftId, (SELECT r.version_key FROM catalog_versions r JOIN catalogs c ON c.tenant_key = r.tenant_key AND c.catalog_id = r.catalog_id
                         WHERE r.state = 'released' AND c.tenant_key = :tenantId AND c.catalog_id = epistola_catalog_id(:tenantId, :catalogKey_ns, :catalogKey) AND r.version = :releaseVersion)),
                        :templateResourceId, :data::jsonb, :filename, :correlationId, :routingKey, NULL, :status,
                        :applicationId, :context::jsonb, :standardTexts::jsonb)
                """,
            )

            // From the credential, never the request body (ADR 0054).
            val applicationId = DocumentVisibility.submittingApplication()?.value
            for ((index, item) in command.items.withIndex()) {
                // Routing-key precedence: item-level wins, then batch-level default,
                // then null (emitter falls back to request id at terminal state).
                val effectiveRoutingKey = item.routingKey ?: command.batchRoutingKey
                batch.bind("id", GenerationRequestKey.generate())
                    .bind("batchId", batchId)
                    .bind("tenantId", command.tenantId)
                    .bindCatalog("catalogKey", item.catalog)
                    .bind("templateId", item.templateId)
                    .bind("variantId", targets[index].variantKey)
                    .bind("environmentId", item.environmentId)
                    .bind("releaseVersion", targets[index].releaseVersion)
                    .bind("draftId", targets[index].draft?.draftId)
                    .bind("draftLabel", targets[index].draft?.label)
                    .bind("templateResourceId", targets[index].templateResourceId)
                    .bind("data", letters[index].data.toString())
                    .bind("standardTexts", letters[index].uses.takeIf { it.isNotEmpty() }?.let(objectMapper::writeValueAsString))
                    .bind("filename", item.filename)
                    .bind("correlationId", item.correlationId)
                    .bind("applicationId", applicationId)
                    .bind("routingKey", effectiveRoutingKey)
                    .bind("status", RequestStatus.PENDING.name)
                    .bind("context", item.context?.let { objectMapper.writeValueAsString(it) })
                    .add()
            }

            val inserted = batch.execute().sum()
            log.info("Created batch batch={} requests={} tenant={}", batchId.value, inserted, command.tenantId)

            // Requests stay in PENDING status - the JobPoller drains them on its next poll.
            batchId
        }.also {
            // How much each deployed version is used, for deciding when to undeploy it.
            command.items.indices
                .mapNotNull { i -> command.items[i].environmentId?.let { env -> targets[i].releaseVersion?.let { Triple(env, command.items[i].catalog, it) } } }
                .groupingBy { it }
                .eachCount()
                .forEach { (key, count) -> usage.record(key.first, key.second, key.third, count) }
        }
    }
}

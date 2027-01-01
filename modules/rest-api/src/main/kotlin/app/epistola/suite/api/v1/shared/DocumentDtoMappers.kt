// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1.shared

import app.epistola.api.model.DocumentDto
import app.epistola.api.model.DocumentGenerationItemDto
import app.epistola.api.model.DocumentGenerationJobDto
import app.epistola.api.model.GenerateBatchRequest
import app.epistola.api.model.GenerateDocumentRequest
import app.epistola.api.model.GenerationItemStatus
import app.epistola.api.model.GenerationJobResponse
import app.epistola.api.model.GenerationJobStatus
import app.epistola.api.model.GenerationJobType
import app.epistola.api.model.PreviewDocumentRequest
import app.epistola.api.model.PreviewFaultHandling
import app.epistola.api.model.PreviewUsageHandling
import app.epistola.api.model.VariantSelectionAttribute
import app.epistola.suite.catalog.Catalog
import app.epistola.suite.catalog.CatalogName
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ResolvedCatalogRelease
import app.epistola.suite.common.ids.BatchKey
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.preview.PreviewDataHandling
import app.epistola.suite.documents.queries.DocumentMetadata
import app.epistola.suite.documents.queries.GenerationJobResult
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.templates.services.VariantSelectionCriteria
import app.epistola.suite.time.EpistolaClock
import app.epistola.suite.validation.ValidationException
import tools.jackson.databind.ObjectMapper

/*
 * Extension functions for mapping between domain models and API DTOs.
 */

// ==================== Document ====================

/** [catalog] names the document's catalog in full; null when it no longer exists. */
internal fun DocumentMetadata.toDto(catalog: CatalogName?) = DocumentDto(
    documentId = id.value,
    tenantKey = tenantId.value,
    registry = requireNotNull(registry ?: catalog?.registry) { "document $id names no registry" },
    namespace = requireNotNull(namespace ?: catalog?.namespace) { "document $id names no namespace" },
    catalogKey = catalogKey.value,
    templateKey = templateId.value,
    variantKey = variantId.value,
    version = releaseVersion,
    releaseId = catalogVersionId ?: draftId,
    releaseName = draftLabel,
    filename = filename,
    correlationId = correlationId,
    contentType = contentType,
    sizeBytes = sizeBytes,
    createdAt = createdAt,
    createdBy = createdBy?.value?.toString(),
)

// ==================== Document Generation Request ====================

internal fun DocumentGenerationRequest.toJobDto(objectMapper: ObjectMapper) = DocumentGenerationJobDto(
    requestId = id.value,
    jobType = GenerationJobType.SINGLE, // Always SINGLE in flattened structure
    status = GenerationJobStatus.valueOf(status.name),
    total = 1, // Always 1 in flattened structure
    completedCount = if (status == app.epistola.suite.documents.model.RequestStatus.COMPLETED) 1 else 0,
    failedCount = if (status == app.epistola.suite.documents.model.RequestStatus.FAILED) 1 else 0,
    errorMessage = errorMessage,
    createdAt = createdAt,
    startedAt = startedAt,
    completedAt = completedAt,
    progressPercentage = if (isTerminal) 100.0 else 0.0,
    cancelReason = cancelReason?.toDto(),
    interactive = interactive?.toDto(objectMapper),
)

internal fun DocumentGenerationRequest.toJobResponse(objectMapper: ObjectMapper) = GenerationJobResponse(
    requestId = id.value,
    status = GenerationJobStatus.valueOf(status.name),
    jobType = GenerationJobType.SINGLE, // Always SINGLE in flattened structure
    total = 1, // Always 1 in flattened structure
    createdAt = createdAt,
    cancelReason = cancelReason?.toDto(),
    interactive = interactive?.toDto(objectMapper),
)

internal fun BatchKey.toJobResponse() = GenerationJobResponse(
    requestId = value, // Use batch ID as request ID for API compatibility
    status = GenerationJobStatus.PENDING,
    jobType = GenerationJobType.BATCH,
    total = 0, // Count not available without querying - caller should use batch endpoints
    createdAt = EpistolaClock.offsetDateTime(),
)

// ==================== Document Generation Item ====================
// NOTE: In the flattened structure, each request IS an item. Mapping a request to an ItemDto for API compatibility.

internal fun DocumentGenerationRequest.toItemDto(catalog: CatalogName?) = DocumentGenerationItemDto(
    itemId = id.value,
    registry = requireNotNull(registry ?: catalog?.registry) { "generation request $id names no registry" },
    namespace = requireNotNull(namespace ?: catalog?.namespace) { "generation request $id names no namespace" },
    catalogKey = catalogKey.value,
    templateKey = templateKey.value,
    variantKey = variantKey.value,
    version = releaseVersion,
    releaseId = catalogVersionId ?: draftId,
    releaseName = draftLabel,
    environmentKey = environmentKey?.value,
    filename = filename,
    correlationId = correlationId,
    status = GenerationItemStatus.valueOf(status.name),
    errorMessage = errorMessage,
    documentId = documentKey?.value,
    createdAt = createdAt,
    startedAt = startedAt,
    completedAt = completedAt,
    cancelReason = cancelReason?.toDto(),
    // For a job with a form, readable from the moment the person submits (or at once when nothing was
    // asked); null while it waits, so a caller never stores input the person did not confirm, and on a
    // job cancelled before submission (contract ADR 0011).
    data = data.takeIf { interactive?.editedFields != null },
    editedFields = interactive?.editedFields,
    context = context,
)

// ==================== Generation Job Result ====================

// ==================== Request DTOs to Commands ====================

/**
 * A generation request names its template's catalog in full (registry, namespace, key); the suite
 * finds the catalog by that name. [catalogAt] resolves it, and 404s a name the tenant has no catalog by.
 */
internal fun GenerateDocumentRequest.toCommand(
    tenantKey: String,
    catalogAt: (registry: String?, namespace: String, catalogKey: String) -> Catalog,
): app.epistola.suite.documents.commands.GenerateDocument {
    require(variantKey == null || attributes == null) {
        "Cannot specify both variantKey and attributes"
    }
    val catalog = catalogAt(registry, namespace, catalogKey)
    return app.epistola.suite.documents.commands.GenerateDocument(
        catalog = catalog.catalogId,
        templateId = TemplateKey.of(templateKey),
        variantId = variantKey?.let { VariantKey.of(it) },
        variantSelectionCriteria = attributes?.toSelectionCriteria(catalog),
        releaseVersion = versionRange,
        environmentId = environmentKey?.let { EnvironmentKey.of(it) },
        data = data,
        filename = filename,
        correlationId = correlationId,
        routingKey = routingKey,
        interactive = interactive?.toDomain(),
        context = context,
    )
}

internal fun app.epistola.api.model.BatchGenerationItem.toBatchItem(
    catalogAt: (registry: String?, namespace: String, catalogKey: String) -> Catalog,
): app.epistola.suite.documents.commands.BatchGenerationItem {
    require(variantKey == null || attributes == null) {
        "Cannot specify both variantKey and attributes"
    }
    val catalog = catalogAt(registry, namespace, catalogKey)
    return app.epistola.suite.documents.commands.BatchGenerationItem(
        catalog = catalog.catalogId,
        templateId = TemplateKey.of(templateKey),
        variantId = variantKey?.let { VariantKey.of(it) },
        variantSelectionCriteria = attributes?.toSelectionCriteria(catalog),
        releaseVersion = versionRange,
        environmentId = environmentKey?.let { EnvironmentKey.of(it) },
        data = data,
        filename = filename,
        correlationId = correlationId,
        routingKey = routingKey,
        context = context,
    )
}

/** A text options request as the query it asks; [data] is the request's `data` as a map. */
internal fun app.epistola.api.model.TextOptionsRequest.toQuery(
    catalogAt: (registry: String?, namespace: String, catalogKey: String) -> Catalog,
    data: Map<String, Any?>?,
): app.epistola.suite.texts.queries.GetTextOptions {
    require(variantKey == null || attributes == null) {
        "Cannot specify both variantKey and attributes"
    }
    val catalog = catalogAt(registry, namespace, catalogKey)
    return app.epistola.suite.texts.queries.GetTextOptions(
        catalog = catalog.catalogId,
        templateKey = TemplateKey.of(templateKey),
        field = field,
        variantKey = variantKey?.let { VariantKey.of(it) },
        criteria = attributes?.toSelectionCriteria(catalog),
        versionRange = versionRange,
        environmentKey = environmentKey?.let { EnvironmentKey.of(it) },
        data = data,
        tags = tags.orEmpty(),
        query = query,
        limit = limit ?: app.epistola.suite.texts.queries.GetTextOptions.DEFAULT_LIMIT,
    )
}

internal fun app.epistola.suite.texts.queries.TextOptions.toDto(objectMapper: ObjectMapper) = app.epistola.api.model.TextOptionsResponse(
    variant = variantKey.value,
    language = language,
    total = total,
    texts = texts.map {
        app.epistola.api.model.TextOption(
            key = it.key,
            name = it.name,
            tags = it.tags,
            content = it.content.map { node -> objectMapper.valueToTree<tools.jackson.databind.node.ObjectNode>(node) },
            placeholders = it.placeholders.map { placeholder ->
                app.epistola.api.model.TextOptionPlaceholder(
                    id = placeholder.id,
                    label = placeholder.label,
                    status = app.epistola.api.model.TextOptionPlaceholder.Status.forValue(placeholder.status.wire),
                    value = placeholder.value,
                )
            },
            summary = app.epistola.api.model.TextOptionSummary(found = it.summary.found, missing = it.summary.missing, blanks = it.summary.blanks),
            reference = app.epistola.api.model.TextReference(text = it.key, catalog = it.catalog),
            catalog = it.catalog,
            description = it.description,
        )
    },
    release = release,
)

private fun List<VariantSelectionAttribute>.toSelectionCriteria(template: Catalog): VariantSelectionCriteria {
    val required = mutableMapOf<String, String>()
    val optional = mutableMapOf<String, String>()
    for (attr in this) {
        val storageKey = attr.toStorageKey(template)
        if (attr.required != false) {
            required[storageKey] = attr.value
        } else {
            optional[storageKey] = attr.value
        }
    }
    return VariantSelectionCriteria(
        requiredAttributes = required,
        optionalAttributes = optional,
    )
}

/**
 * The storage key of a `VariantSelectionAttribute`: `"<catalogKey>.<key>"`, as variants store their
 * attributes. `catalogKey` is the alias the rendering release's dependency declarations give the
 * attribute's catalog (contract ADR 0003, ADR 0034); this installation declares every catalog under
 * its key, so the alias is that key. Without one, or with the template's own catalog key, the
 * attribute is the template's own catalog's. An alias the release does not declare names no
 * attribute, so it selects no variant.
 */
private fun VariantSelectionAttribute.toStorageKey(template: Catalog): String = "${catalogKey ?: template.id.value}.$key"

internal fun GenerateBatchRequest.toCommand(
    tenantKey: String,
    catalogAt: (registry: String?, namespace: String, catalogKey: String) -> Catalog,
) = app.epistola.suite.documents.commands.GenerateDocumentBatch(
    tenantId = TenantKey.of(tenantKey),
    items = items.map { it.toBatchItem(catalogAt) },
    batchRoutingKey = routingKey,
)

// ==================== Preview ====================

/**
 * A preview renders the release a `versionRange` or `environmentKey` selects or, with `releaseId`, the
 * release that id names: a draft (rendered live, `next` included) or a released release.
 * [resolveRelease] finds it, and refuses one the catalog does not have.
 */
internal fun PreviewDocumentRequest.toQuery(
    tenantKey: String,
    catalogAt: (registry: String?, namespace: String, catalogKey: String) -> Catalog,
    resolveRelease: (catalog: Catalog, releaseId: String) -> ResolvedCatalogRelease,
): PreviewDocument {
    if (releaseId != null && (versionRange != null || environmentKey != null)) {
        throw ValidationException(field = "releaseId", message = "releaseId cannot be combined with versionRange or environmentKey")
    }
    val catalog = catalogAt(registry, namespace, catalogKey)
    val named = releaseId?.let { resolveRelease(catalog, it) }
    val draft = named?.takeIf { it.isDraft }?.version
    return PreviewDocument(
        catalog = catalog.catalogId,
        templateId = TemplateKey.of(templateKey),
        variantId = variantKey?.let { VariantKey.of(it) },
        variantSelectionCriteria = attributes?.toSelectionCriteria(catalog),
        data = data,
        dataHandling = PreviewDataHandling(
            markMissing = dataHandling?.missing == PreviewFaultHandling.MARK,
            markInvalid = dataHandling?.invalid == PreviewFaultHandling.MARK,
            markUsed = dataHandling?.used == PreviewUsageHandling.MARK,
        ),
        // A released release is rendered by its number, exactly.
        releaseVersion = named?.takeUnless { it.isDraft }?.version?.version ?: versionRange,
        workingCopy = draft != null,
        environmentId = environmentKey?.let { EnvironmentKey.of(it) },
        // The draft it names: the next version, or parallel work by its id.
        catalogVersion = draft?.let { CatalogReleaseRef(catalog.catalogId, requireNotNull(it.draftRef) { "Not a draft: '$releaseId'" }) },
    )
}

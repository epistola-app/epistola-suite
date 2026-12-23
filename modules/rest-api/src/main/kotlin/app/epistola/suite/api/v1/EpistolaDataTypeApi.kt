// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.api.DataTypesApi
import app.epistola.api.model.CreateDataTypeRequest
import app.epistola.api.model.DataTypeDto
import app.epistola.api.model.DataTypeExampleDto
import app.epistola.api.model.DataTypeListResponse
import app.epistola.api.model.DataTypeSummaryDto
import app.epistola.api.model.DataTypeUsageDto
import app.epistola.api.model.DataTypeUsageListResponse
import app.epistola.api.model.ResourceStatus
import app.epistola.api.model.UpdateDataTypeRequest
import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.api.v1.shared.ETags
import app.epistola.suite.api.v1.shared.Pagination
import app.epistola.suite.api.v1.shared.ResourceStatuses
import app.epistola.suite.api.v1.shared.catalogId
import app.epistola.suite.api.v1.shared.catalogVersionAt
import app.epistola.suite.api.v1.shared.created
import app.epistola.suite.api.v1.shared.draftAt
import app.epistola.suite.api.v1.shared.okWithETag
import app.epistola.suite.api.v1.shared.readRef
import app.epistola.suite.api.v1.shared.ref
import app.epistola.suite.catalog.releases.ResolvedCatalogRelease
import app.epistola.suite.common.PageRequest
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.DataType
import app.epistola.suite.datatypes.DataTypeNotFoundException
import app.epistola.suite.datatypes.DataTypeStore
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.DeleteDataType
import app.epistola.suite.datatypes.commands.MarkDataTypeReady
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.datatypes.queries.DataTypeUsage
import app.epistola.suite.datatypes.queries.GetDataType
import app.epistola.suite.datatypes.queries.GetDataTypeUsagePage
import app.epistola.suite.datatypes.queries.ListDataTypesPage
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.authorizedOperation
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * Data types of a catalog version (contract ADR 0009). A data type has one working copy, in the
 * draft; its status is against the version's base and its ready mark. A released version reads the
 * data types the release holds. Schemas and examples come back as stored, references included.
 */
@RestController
@RequestMapping("/api")
class EpistolaDataTypeApi(
    private val objectMapper: ObjectMapper,
) : DataTypesApi {

    override fun listDataTypes(
        tenantKey: String,
        registry: String,
        namespace: String,
        catalogKey: String,
        release: String,
        q: String?,
        tag: String?,
        page: Int,
        size: Int,
    ): ResponseEntity<DataTypeListResponse> {
        val at = catalogVersionAt(tenantKey, registry, namespace, catalogKey, release)
        val result = ListDataTypesPage(
            catalog = at.catalogId,
            catalogVersion = at.readRef,
            searchTerm = q,
            tag = tag,
            page = PageRequest(limit = Pagination.limitOf(size), offset = Pagination.offsetOf(page, size)),
        ).query()
        val statuses = ResourceStatuses.of(at)
        return ResponseEntity.ok(
            DataTypeListResponse(
                items = result.items.map { it.toSummaryDto(statuses.of(DATA_TYPE, it.key.value)) },
                page = Pagination.pageMeta(page, size, result.total),
            ),
        )
    }

    override fun createDataType(
        tenantKey: String,
        registry: String,
        namespace: String,
        catalogKey: String,
        release: String,
        createDataTypeRequest: CreateDataTypeRequest,
    ): ResponseEntity<DataTypeDto> {
        authorizedOperation(TenantKey.of(tenantKey), Permission.REFERENCE_EDIT) {
            val draft = draftAt(tenantKey, registry, namespace, catalogKey, release)
            val dataType = CreateDataType(
                id = draft.dataTypeId(createDataTypeRequest.key),
                name = createDataTypeRequest.name,
                description = createDataTypeRequest.description?.takeIf { it.isNotBlank() },
                tags = createDataTypeRequest.tags.orEmpty(),
                schema = schemaOf(createDataTypeRequest.schema),
                dataExamples = createDataTypeRequest.dataExamples.orEmpty().map { it.toEntry() },
                catalogVersion = draft.ref,
            ).execute()
            return dataType.toDto(ResourceStatuses.of(draft).of(DATA_TYPE, dataType.key.value)).let { created(it.key, it) }
        }
    }

    override fun getDataType(
        tenantKey: String,
        registry: String,
        namespace: String,
        catalogKey: String,
        release: String,
        dataTypeKey: String,
    ): ResponseEntity<DataTypeDto> {
        val at = catalogVersionAt(tenantKey, registry, namespace, catalogKey, release)
        val dataType = workingCopy(at, dataTypeKey)
        return okWithETag(dataType.revision, dataType.toDto(ResourceStatuses.of(at).of(DATA_TYPE, dataType.key.value)))
    }

    /**
     * Changes what the request gives and keeps the rest. A description that is null keeps the current
     * one, an empty one removes it: the generated request cannot tell an omitted member from a null.
     */
    override fun updateDataType(
        tenantKey: String,
        registry: String,
        namespace: String,
        catalogKey: String,
        release: String,
        dataTypeKey: String,
        updateDataTypeRequest: UpdateDataTypeRequest,
        ifMatch: String?,
    ): ResponseEntity<DataTypeDto> {
        authorizedOperation(TenantKey.of(tenantKey), Permission.REFERENCE_EDIT) {
            val draft = draftAt(tenantKey, registry, namespace, catalogKey, release)
            val current = workingCopy(draft, dataTypeKey)
            val dataType = UpdateDataType(
                id = current.id,
                name = updateDataTypeRequest.name ?: current.name,
                description = updateDataTypeRequest.description.let { if (it == null) current.description else it.ifBlank { null } },
                tags = updateDataTypeRequest.tags ?: current.resource.tags.orEmpty(),
                schema = updateDataTypeRequest.schema?.let(::schemaOf) ?: current.schema,
                dataExamples = updateDataTypeRequest.dataExamples?.map { it.toEntry() } ?: current.dataExamples,
                catalogVersion = draft.ref,
                expectedRevision = ETags.expected(ifMatch),
            ).execute() ?: throw DataTypeNotFoundException(current.key)
            return okWithETag(dataType.revision, dataType.toDto(ResourceStatuses.of(draft).of(DATA_TYPE, dataType.key.value)))
        }
    }

    override fun deleteDataType(
        tenantKey: String,
        registry: String,
        namespace: String,
        catalogKey: String,
        release: String,
        dataTypeKey: String,
    ): ResponseEntity<Unit> {
        authorizedOperation(TenantKey.of(tenantKey), Permission.REFERENCE_EDIT) {
            val draft = draftAt(tenantKey, registry, namespace, catalogKey, release)
            val id = draft.dataTypeId(dataTypeKey)
            if (!DeleteDataType(id = id, catalogVersion = draft.ref).execute()) throw DataTypeNotFoundException(id.key)
            return ResponseEntity.noContent().build()
        }
    }

    override fun markDataTypeReady(
        tenantKey: String,
        registry: String,
        namespace: String,
        catalogKey: String,
        release: String,
        dataTypeKey: String,
    ): ResponseEntity<DataTypeDto> {
        authorizedOperation(TenantKey.of(tenantKey), Permission.REFERENCE_EDIT) {
            val draft = draftAt(tenantKey, registry, namespace, catalogKey, release)
            MarkDataTypeReady(id = draft.dataTypeId(dataTypeKey), catalogVersion = draft.ref).execute()
            val dataType = workingCopy(draft, dataTypeKey)
            return ResponseEntity.ok(dataType.toDto(ResourceStatuses.of(draft).of(DATA_TYPE, dataType.key.value)))
        }
    }

    /** The resources of the version that include the data type, paged in SQL. */
    override fun listDataTypeUsage(
        tenantKey: String,
        registry: String,
        namespace: String,
        catalogKey: String,
        release: String,
        dataTypeKey: String,
        page: Int,
        size: Int,
    ): ResponseEntity<DataTypeUsageListResponse> {
        val at = catalogVersionAt(tenantKey, registry, namespace, catalogKey, release)
        val dataType = workingCopy(at, dataTypeKey)
        val usage = GetDataTypeUsagePage(
            id = dataType.id,
            catalogVersion = at.readRef,
            page = PageRequest(limit = Pagination.limitOf(size), offset = Pagination.offsetOf(page, size)),
        ).query()
        return ResponseEntity.ok(
            DataTypeUsageListResponse(
                items = usage.items.map { it.toDto() },
                page = Pagination.pageMeta(page, size, usage.total),
            ),
        )
    }

    private fun ResolvedCatalogRelease.dataTypeId(key: String) = DataTypeId(DataTypeKey.of(key), catalogId)

    /** The data type as the draft or release [at] holds it. */
    private fun workingCopy(at: ResolvedCatalogRelease, key: String): DataType {
        val id = at.dataTypeId(key)
        return GetDataType(id = id, catalogVersion = at.readRef).query() ?: throw DataTypeNotFoundException(id.key)
    }

    private fun schemaOf(node: ObjectNode): Map<String, Any?> = objectMapper.convertValue(node, SCHEMA_MAP)

    private fun DataTypeExampleDto.toEntry() = DataTypeExampleEntry(key = key, name = name, data = data?.let { objectMapper.convertValue(it, Any::class.java) })

    private fun DataType.toDto(status: ResourceStatus) = DataTypeDto(
        key = key.value,
        tenantKey = id.tenantKey.value,
        name = name,
        schema = objectMapper.valueToTree(schema),
        dataExamples = dataExamples.map { DataTypeExampleDto(key = it.key, name = it.name, data = it.data) },
        status = status,
        createdAt = createdAt,
        lastModified = updatedAt,
        description = description,
        tags = resource.tags.orEmpty(),
    )

    private fun DataType.toSummaryDto(status: ResourceStatus) = DataTypeSummaryDto(
        key = key.value,
        tenantKey = id.tenantKey.value,
        name = name,
        status = status,
        createdAt = createdAt,
        lastModified = updatedAt,
        description = description,
        tags = resource.tags.orEmpty(),
    )

    private fun DataTypeUsage.toDto() = DataTypeUsageDto(resourceType = resourceType, resourceKey = resourceKey, resourceName = resourceName, narrowed = narrowed)

    private companion object {
        const val DATA_TYPE = DataTypeStore.DATA_TYPE
        val SCHEMA_MAP = object : TypeReference<Map<String, Any?>>() {}
    }
}

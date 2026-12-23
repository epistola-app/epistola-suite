// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.revisions.DraftResources
import app.epistola.suite.catalog.revisions.ResourceContentStore
import app.epistola.suite.catalog.revisions.ResourceMetadata
import app.epistola.suite.catalog.revisions.StoredContent
import app.epistola.suite.common.PageRequest
import app.epistola.suite.common.Paging
import app.epistola.suite.common.ResultPage
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TenantKey
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.mapper.RowMapper
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Writes and reads the data types of a catalog version (ADR 0033): one content per data type,
 * `{ "resource": <its wire form> }`, stored by hash in `resource_contents`, and the version's row
 * naming it ([DraftResources]). Read back through `version_data_types`, the same for a draft and a
 * release.
 */
@Component
class DataTypeStore(
    private val objectMapper: ObjectMapper,
    private val contents: ResourceContentStore,
) {
    /** The content of data type [key]. */
    fun payload(key: String, fields: DataTypeFields): JsonNode = objectMapper.createObjectNode().set("resource", objectMapper.valueToTree<JsonNode>(fields.resource(key)))

    /** Stores [fields] as data type [key] of version [at] and returns its content hash. */
    fun store(handle: Handle, at: ContentVersion, key: String, fields: DataTypeFields): String = contents.store(handle, at.tenantKey, DATA_TYPE, ResourceMetadata.carried(handle, at, DATA_TYPE, key, payload(key, fields), fields.metadata, objectMapper))

    /** Adds data type [id] to draft [at]; one already there is a unique violation. */
    fun create(handle: Handle, at: ContentVersion, id: DataTypeId, fields: DataTypeFields, actor: UUID?): DataType {
        DraftResources.insert(handle, at, DATA_TYPE, id.key.value, store(handle, at, id.key.value, fields), fields.name, fields.description, actor)
        return checkNotNull(get(handle, at, id)) { "Data type ${id.key.value} was just written" }
    }

    /**
     * Saves [fields] as data type [id] of draft [at], when its revision is still [expectedRevision]
     * (null: whatever it is); null when the draft holds no such data type, or it moved on.
     */
    fun save(handle: Handle, at: ContentVersion, id: DataTypeId, fields: DataTypeFields, actor: UUID?, expectedRevision: Long? = null): DataType? {
        val hash = store(handle, at, id.key.value, fields)
        DraftResources.update(handle, at, DATA_TYPE, id.key.value, hash, fields.name, fields.description, actor, expectedRevision) ?: return null
        return get(handle, at, id)
    }

    /** Creates or replaces data type [id] in draft [at]; true when it was there already. */
    fun put(handle: Handle, at: ContentVersion, id: DataTypeId, fields: DataTypeFields, actor: UUID?): Boolean {
        val hash = store(handle, at, id.key.value, fields)
        if (DraftResources.update(handle, at, DATA_TYPE, id.key.value, hash, fields.name, fields.description, actor) != null) return true
        DraftResources.insert(handle, at, DATA_TYPE, id.key.value, hash, fields.name, fields.description, actor)
        return false
    }

    /** Removes data type [id] from draft [at]; false when it held none. */
    fun delete(handle: Handle, at: ContentVersion, id: DataTypeId): Boolean = DraftResources.delete(handle, at, DATA_TYPE, id.key.value)

    /** Data type [id] as version [at] holds it, or null. */
    fun get(handle: Handle, at: ContentVersion, id: DataTypeId): DataType? = handle
        .createQuery("SELECT $COLUMNS FROM version_data_types t WHERE t.tenant_key = :t AND t.version_id = :v AND t.id = :key")
        .bind("t", id.tenantKey)
        .bindVersion("v", at.versionId)
        .bind("key", id.key.value)
        .map { rs, _ -> row(rs, at.catalog) }
        .findOne()
        .orElse(null)

    /** Every data type version [at] holds, by name. */
    fun list(handle: Handle, at: ContentVersion): List<DataType> = handle
        .createQuery("SELECT $COLUMNS FROM version_data_types t WHERE t.tenant_key = :t AND t.version_id = :v ORDER BY t.display_name, t.id")
        .bind("t", at.tenantKey)
        .bindVersion("v", at.versionId)
        .map { rs, _ -> row(rs, at.catalog) }
        .list()

    /**
     * One [page] of the data types version [at] holds, by name, paged in SQL: those whose name or
     * description contains [searchTerm] and that carry [tag], each when given.
     */
    fun page(handle: Handle, at: ContentVersion, searchTerm: String?, tag: String?, page: PageRequest): ResultPage<DataType> = Paging.read(page, RowMapper { rs, _ -> row(rs, at.catalog) }) {
        val sql = buildString {
            append("SELECT $COLUMNS, ${Paging.TOTAL} FROM version_data_types t WHERE t.tenant_key = :t AND t.version_id = :v")
            if (!searchTerm.isNullOrBlank()) append(" AND (t.display_name ILIKE :search OR t.description ILIKE :search)")
            // Bound as a value, so a tag with a quote is a tag, not broken JSON.
            if (!tag.isNullOrBlank()) append(" AND COALESCE(t.resource -> 'tags', '[]'::jsonb) @> jsonb_build_array(CAST(:tag AS TEXT))")
            append(" ORDER BY t.display_name, t.id ${Paging.LIMIT_OFFSET}")
        }
        handle.createQuery(sql)
            .bind("t", at.tenantKey)
            .bindVersion("v", at.versionId)
            .also { q -> if (!searchTerm.isNullOrBlank()) q.bind("search", "%$searchTerm%") }
            .also { q -> if (!tag.isNullOrBlank()) q.bind("tag", tag) }
    }

    /** Every data type version [versionId] of a catalog holds, in their released form, by key. */
    fun resources(handle: Handle, tenantKey: TenantKey, versionId: UUID): Map<String, DataTypeResource> = handle
        .createQuery("SELECT t.payload::text FROM version_data_types t WHERE t.tenant_key = :t AND t.version_id = :v")
        .bind("t", tenantKey)
        .bindVersion("v", versionId)
        .mapTo(String::class.java)
        .list()
        .map(::resourceOf)
        .associateBy { it.key }

    private fun row(rs: ResultSet, catalog: CatalogId): DataType = DataType(
        id = DataTypeId(DataTypeKey.of(rs.getString("id")), catalog),
        resource = resourceOf(rs.getString("payload")),
        revision = rs.getLong("revision"),
        createdAt = rs.getObject("created_at", OffsetDateTime::class.java),
        updatedAt = rs.getObject("updated_at", OffsetDateTime::class.java),
    )

    private fun resourceOf(payload: String): DataTypeResource = objectMapper.treeToValue(StoredContent.resourceOf(objectMapper.readTree(payload)), DataTypeResource::class.java)

    companion object {
        /** The resource type, and content kind, of a data type. */
        const val DATA_TYPE = "dataType"

        private const val COLUMNS = "t.id, t.payload::text AS payload, t.revision, t.created_at, t.updated_at"
    }
}

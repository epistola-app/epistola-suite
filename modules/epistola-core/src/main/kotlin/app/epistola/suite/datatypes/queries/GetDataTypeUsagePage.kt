// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes.queries

import app.epistola.catalog.schema.SchemaReference
import app.epistola.catalog.schema.SchemaReferences
import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.inVersionOrNext
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.addressedVersion
import app.epistola.suite.common.PageRequest
import app.epistola.suite.common.Paging
import app.epistola.suite.common.ResultPage
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.mapper.RowMapper
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * One page of the resources of a catalog version that include data type [id] (contract
 * `listDataTypeUsage`): a template's contract or data examples, a stencil's parameter schema, another
 * data type. Read from the references the version records, as deleting a data type reads them, and
 * paged in SQL by type, name and key. A data type's own examples taking values from each other are
 * not a use.
 */
data class GetDataTypeUsagePage(
    val id: DataTypeId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
    val page: PageRequest,
) : ReleaseReadable,
    Query<ResultPage<DataTypeUsage>>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_VIEW
    override val tenantKey get() = id.tenantKey
}

/**
 * A resource that includes a data type. [narrowed] is true when one of its references to the data
 * type carries sibling keywords, which apply together with the data type there (contract ADR 0009
 * part 3b) and do not show where the data type is edited.
 */
data class DataTypeUsage(
    val resourceType: String,
    val resourceKey: String,
    val resourceName: String,
    val narrowed: Boolean,
)

@Component
class GetDataTypeUsagePageHandler(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
) : QueryHandler<GetDataTypeUsagePage, ResultPage<DataTypeUsage>> {
    override fun handle(query: GetDataTypeUsagePage): ResultPage<DataTypeUsage> = jdbi.withHandle<ResultPage<DataTypeUsage>, Exception> { handle ->
        val key = query.id.key.value
        val catalogKey = query.id.catalogId.key.value
        val mapper = RowMapper { rs, _ ->
            DataTypeUsage(
                resourceType = rs.getString("resource_type"),
                resourceKey = rs.getString("resource_key"),
                resourceName = rs.getString("name"),
                narrowed = narrowed(rs.getString("schema"), key, catalogKey),
            )
        }
        Paging.read(query.page, mapper) {
            handle.createQuery(
                """
                SELECT x.resource_type, x.resource_key, CAST(r.name AS TEXT) AS name,
                       (SELECT CASE x.resource_type
                                 WHEN 'template' THEN c.payload -> 'resource' -> 'dataModel'
                                 WHEN 'stencil' THEN c.payload -> 'resource' -> 'parameterSchema'
                                 WHEN 'dataType' THEN c.payload -> 'resource' -> 'schema'
                               END::text
                        FROM resource_contents c WHERE c.tenant_key = r.tenant_key AND c.content_hash = r.content_hash) AS schema,
                       ${Paging.TOTAL}
                FROM (
                    SELECT DISTINCT x.tenant_key, x.version_id, x.resource_id, x.resource_type, x.resource_key
                    FROM version_references x
                    WHERE x.tenant_key = :t AND x.ref_type = 'dataType' AND ${inVersionOrNext("x", "version")}
                      AND x.ref_catalog_id = ${catalogAt("t", "c")} AND x.ref_key = CAST(:key AS TEXT)
                      AND NOT (x.resource_type = 'dataType' AND x.resource_key = CAST(:key AS TEXT) AND x.catalog_id = x.ref_catalog_id)
                ) x
                JOIN release_wire_resources r ON r.tenant_key = x.tenant_key AND r.version_id = x.version_id AND r.resource_id = x.resource_id
                ORDER BY x.resource_type, r.name, x.resource_key
                ${Paging.LIMIT_OFFSET}
                """,
            )
                .bind("t", query.id.tenantKey)
                .bindCatalog("c", query.id.catalogId)
                .bind("key", key)
                .bindVersion("version", handle.addressedVersion(query))
        }
    }

    /**
     * Whether a reference in [schemaJson] to data type [key] of its own catalog carries a sibling
     * keyword. A use only through data examples has no schema, and narrows nothing.
     */
    private fun narrowed(schemaJson: String?, key: String, catalogKey: String): Boolean {
        if (schemaJson == null) return false
        @Suppress("UNCHECKED_CAST")
        val schema = objectMapper.readValue(schemaJson, Map::class.java) as? Map<String, Any?> ?: return false
        return SchemaReferences.find(schema).any { located ->
            val reference = located.reference
            reference is SchemaReference.DataType && reference.key == key && (reference.alias == null || reference.alias == catalogKey) &&
                (at(schema, located.pointer.substringBeforeLast('/')) as? Map<*, *>)?.keys?.any { it != "\$ref" } == true
        }
    }

    /** The value at JSON Pointer [pointer] in [root], or null. */
    private fun at(root: Any?, pointer: String): Any? = pointer.split('/').drop(1).fold(root) { node, raw ->
        val token = raw.replace("~1", "/").replace("~0", "~")
        when (node) {
            is Map<*, *> -> node[token]
            is List<*> -> token.toIntOrNull()?.let(node::getOrNull)
            else -> null
        }
    }
}

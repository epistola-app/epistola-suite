// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.catalog.schema.DataTypeCatalog
import app.epistola.catalog.schema.DataTypeLookup
import app.epistola.catalog.schema.DataTypeScope
import app.epistola.catalog.schema.ScopedDataType
import app.epistola.suite.catalog.dependencies.VisibleVersions
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.ContentVersions
import app.epistola.suite.common.ids.CatalogId
import org.jdbi.v3.core.Handle
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Where the data type references of a document resolve (contract ADR 0009 part 4, suite ADR 0061
 * section 2): the catalog version that holds it, a draft or a release. A reference without an alias
 * names a data type of that version; one with an alias, a data type of the version its declaration
 * names ([VisibleVersions], the rule every picker reads by), where that data type's own references
 * resolve in turn.
 */
@Component
class DataTypeScopes(private val store: DataTypeStore) {
    /**
     * The scope of version [at], reading [replacing] in place of the data types of the same key it
     * holds (the one being saved, as it will be). Read lazily on [handle], so use it while the handle
     * is open.
     */
    fun of(handle: Handle, at: ContentVersion, replacing: Collection<DataTypeResource> = emptyList()): DataTypeScope {
        val versionId = at.versionId ?: ContentVersions.next(handle, at.catalog) ?: error("Catalog ${at.catalog.key.value} has no version")
        return VersionScope(handle, at.catalog, versionId, replacing.associateBy { it.key }, mutableMapOf())
    }

    /**
     * Every catalog version [at] reaches through its declarations, transitively, each with its data
     * types and where its aliases lead: what the browser resolves in with the contract module's
     * TypeScript resolver (ADR 0061 section 5), as [of] resolves on the server.
     */
    fun reachable(handle: Handle, at: ContentVersion): ReachableDataTypes {
        val rootId = at.versionId ?: ContentVersions.next(handle, at.catalog) ?: error("Catalog ${at.catalog.key.value} has no version")
        val reached = linkedMapOf<UUID, ReachableCatalog>()
        val queue = ArrayDeque(listOf(at.catalog to rootId))
        while (queue.isNotEmpty()) {
            val (catalog, versionId) = queue.removeFirst()
            if (versionId in reached) continue
            val declared = VisibleVersions.declaredBy(handle, ContentVersion(catalog, versionId)).associateBy { it.alias }
            reached[versionId] = ReachableCatalog(
                catalogId = catalog,
                identity = identity(handle, catalog, versionId),
                dataTypes = store.resources(handle, catalog.tenantKey, versionId).values.sortedBy { it.name.lowercase() },
                dependencies = declaredAliases(handle, catalog, versionId).associateWith { declared[it]?.versionId?.toString() },
            )
            declared.values.forEach { queue += it.catalog to it.versionId }
        }
        return ReachableDataTypes(rootId.toString(), reached.mapKeys { it.key.toString() })
    }

    /** Every alias version [versionId] declares, including those naming a catalog or release the tenant lacks. */
    private fun declaredAliases(handle: Handle, catalogId: CatalogId, versionId: UUID): Set<String> = handle
        .createQuery("SELECT d.alias FROM catalog_version_dependencies d WHERE d.tenant_key = :t AND d.version_id = :v")
        .bind("t", catalogId.tenantKey)
        .bind("v", versionId)
        .mapTo(String::class.java)
        .set()

    private fun identity(handle: Handle, catalogId: CatalogId, versionId: UUID): DataTypeCatalog = handle.createQuery(
        """
        SELECT c.registry, c.namespace, c.catalog_key, CASE WHEN v.state = 'released' THEN v.version END AS version
        FROM catalog_versions v JOIN catalogs c ON c.tenant_key = v.tenant_key AND c.catalog_id = v.catalog_id
        WHERE v.tenant_key = :t AND v.version_id = :v
        """,
    )
        .bind("t", catalogId.tenantKey)
        .bind("v", versionId)
        .map { rs, _ -> DataTypeCatalog(rs.getString("registry"), rs.getString("namespace"), rs.getString("catalog_key"), rs.getString("version")) }
        .one()

    private inner class VersionScope(
        private val handle: Handle,
        private val catalogId: CatalogId,
        private val versionId: UUID,
        private val replacing: Map<String, DataTypeResource>,
        /** The scopes of the versions reached so far, so each is read once. */
        private val reached: MutableMap<UUID, VersionScope>,
    ) : DataTypeScope {
        init {
            reached.putIfAbsent(versionId, this)
        }

        override val catalog: DataTypeCatalog by lazy { identity(handle, catalogId, versionId) }

        private val dataTypes: Map<String, DataTypeResource> by lazy { store.resources(handle, catalogId.tenantKey, versionId) + replacing }

        private val declared by lazy { VisibleVersions.declaredBy(handle, ContentVersion(catalogId, versionId)).associateBy { it.alias } }

        /** Every alias the version declares, including those naming a catalog or release the tenant lacks. */
        private val aliases: Set<String> by lazy { declaredAliases(handle, catalogId, versionId) }

        override fun find(alias: String?, key: String): DataTypeLookup {
            if (alias == null) return dataTypes[key]?.let { DataTypeLookup.Found(ScopedDataType(it, this)) } ?: DataTypeLookup.Missing
            val target = declared[alias] ?: return if (alias in aliases) DataTypeLookup.Unavailable else DataTypeLookup.UndeclaredAlias
            val scope = reached[target.versionId] ?: VersionScope(handle, target.catalog, target.versionId, emptyMap(), reached)
            return scope.find(null, key)
        }
    }
}

/** What a catalog version reaches ([DataTypeScopes.reachable]): [catalogs] by version id, [root] the version asked for. */
data class ReachableDataTypes(val root: String, val catalogs: Map<String, ReachableCatalog>)

/** One reached catalog version: its data types, and the version each of its aliases names (null where the tenant lacks it). */
data class ReachableCatalog(
    val catalogId: CatalogId,
    val identity: DataTypeCatalog,
    val dataTypes: List<DataTypeResource>,
    val dependencies: Map<String, String?>,
)

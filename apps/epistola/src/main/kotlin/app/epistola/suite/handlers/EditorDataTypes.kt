// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.queries.GetReachableDataTypes
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.SecurityContext

/**
 * The data types the schema editor resolves references in (ADR 0061 section 5), as a page hands
 * them over: each catalog version reached, by id, with its data types, each linking to its page, and
 * where its aliases lead. The editor builds the contract module's scope from it.
 */
data class EditorDataTypes(val root: String, val catalogs: Map<String, EditorDataTypeCatalog>) {
    companion object {
        /**
         * What version [version] of [catalog] reaches; [segment] is how its pages address it (a draft's
         * `letters@<draft>`). Null when the principal may not read data types: the editor then follows
         * no reference, as before.
         */
        fun of(tenantKey: TenantKey, catalog: CatalogId, version: CatalogReleaseRef?, segment: String): EditorDataTypes? {
            if (!AuthContext.from(SecurityContext.current(), tenantKey).has(Permission.REFERENCE_VIEW)) return null
            val reach = GetReachableDataTypes(catalog, version).query()
            val names by lazy { ListCatalogs(tenantKey).query().associate { it.catalogId to it.name } }
            return EditorDataTypes(
                root = reach.root,
                catalogs = reach.catalogs.mapValues { (id, reached) ->
                    // The version asked for is linked as the page is; another catalog's data types on their own catalog's page.
                    val address = if (id == reach.root) segment else reached.catalogId.address
                    EditorDataTypeCatalog(
                        catalog = mapOf(
                            "registry" to reached.identity.registry,
                            "namespace" to reached.identity.namespace,
                            "key" to reached.identity.key,
                            "version" to reached.identity.version,
                        ),
                        name = names[reached.catalogId] ?: reached.catalogId.key.value,
                        dataTypes = reached.dataTypes.map {
                            EditorDataType(it.key, it.name, it.schema, it.dataExamples.orEmpty(), "/tenants/${tenantKey.value}/catalogs/$address/data-types/${it.key}")
                        },
                        dependencies = reached.dependencies,
                    )
                },
            )
        }
    }
}

data class EditorDataTypeCatalog(
    /** The contract module's `DataTypeCatalog`: registry, namespace, key and version. */
    val catalog: Map<String, String?>,
    val name: String,
    val dataTypes: List<EditorDataType>,
    /** The catalog version each alias names, by id; null where the tenant lacks it. */
    val dependencies: Map<String, String?>,
)

data class EditorDataType(
    val key: String,
    val name: String,
    val schema: Map<String, Any?>,
    val dataExamples: List<DataTypeExampleEntry>,
    val href: String,
)

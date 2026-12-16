// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts.queries

import app.epistola.catalog.protocol.TextFields
import app.epistola.catalog.schema.DataContracts
import app.epistola.catalog.schema.SchemaReferences
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.datatypes.DataTypeScopes
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * The data types a text of one version of [catalog] may be written against (ADR 0059): its own, and
 * those of the catalogs it declares, as the contract editor offers them; each with the fields a
 * placeholder may name, the simple fields outside any list.
 */
data class ListTextDataTypes(
    val catalog: CatalogId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<List<TextDataType>>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_VIEW
    override val tenantKey get() = catalog.tenantKey
}

/**
 * A data type a text may name: its [reference] (`epistola:dataType/[alias/]key`), its [name], the
 * [alias] of the catalog it is in (null for the text's own), and its [placeholders].
 */
data class TextDataType(
    val reference: String,
    val name: String,
    val alias: String?,
    val placeholders: List<TextPlaceholderField>,
)

/** A field a placeholder may name: its [path] in the data type, and what a person sees, its [label]. */
data class TextPlaceholderField(val path: String, val label: String, val type: String? = null, val format: String? = null, val required: Boolean = false)

@Component
class ListTextDataTypesHandler(
    private val jdbi: Jdbi,
    private val scopes: DataTypeScopes,
) : QueryHandler<ListTextDataTypes, List<TextDataType>> {
    override fun handle(query: ListTextDataTypes): List<TextDataType> = jdbi.withHandle<List<TextDataType>, Exception> { handle ->
        val at = handle.versionOf(query.catalog, query)
        val reach = scopes.reachable(handle, at)
        val scope = scopes.of(handle, at)
        val root = reach.catalogs[reach.root] ?: return@withHandle emptyList()
        val declared = root.dependencies.entries.sortedBy { it.key }.mapNotNull { (alias, id) -> id?.let { reach.catalogs[it] }?.let { alias to it } }
        (listOf(null to root) + declared).flatMap { (alias, reached) ->
            reached.dataTypes.sortedBy { it.name.lowercase() }.map { dataType ->
                val reference = SchemaReferences.DATA_TYPE_PREFIX + listOfNotNull(alias, dataType.key).joinToString("/")
                val view = DataContracts.fieldView(mapOf("\$ref" to reference), scope)
                TextDataType(reference, dataType.name, alias, TextFields.simpleFields(view, throughLists = false).map { TextPlaceholderField(it.path, it.label, it.type, it.format, it.required) })
            }
        }
    }
}

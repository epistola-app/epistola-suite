// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.datatypes.DataType
import app.epistola.suite.datatypes.DataTypeStore
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/** The data types of one catalog version, by name. */
data class ListDataTypes(
    val catalog: CatalogId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<List<DataType>>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_VIEW
    override val tenantKey get() = catalog.tenantKey
}

@Component
class ListDataTypesHandler(
    private val jdbi: Jdbi,
    private val dataTypes: DataTypeStore,
) : QueryHandler<ListDataTypes, List<DataType>> {
    override fun handle(query: ListDataTypes): List<DataType> = jdbi.withHandle<List<DataType>, Exception> { dataTypes.list(it, it.versionOf(query.catalog, query)) }
}

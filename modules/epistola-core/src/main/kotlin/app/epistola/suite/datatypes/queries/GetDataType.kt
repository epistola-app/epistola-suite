// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.datatypes.DataType
import app.epistola.suite.datatypes.DataTypeStore
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/** A data type as a catalog version holds it, references as written; null when it holds none. */
data class GetDataType(
    val id: DataTypeId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<DataType?>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_VIEW
    override val tenantKey get() = id.tenantKey
}

@Component
class GetDataTypeHandler(
    private val jdbi: Jdbi,
    private val dataTypes: DataTypeStore,
) : QueryHandler<GetDataType, DataType?> {
    // A draft or a release, read the same way (ADR 0033).
    override fun handle(query: GetDataType): DataType? = jdbi.withHandle<DataType?, Exception> { dataTypes.get(it, it.versionOf(query.id.catalogId, query), query.id) }
}

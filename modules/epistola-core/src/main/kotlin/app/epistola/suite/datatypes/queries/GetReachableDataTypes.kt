// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.datatypes.DataTypeScopes
import app.epistola.suite.datatypes.ReachableDataTypes
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * The data types one version of [catalog] can reach (ADR 0061 section 5): its own, and those of the
 * releases its declarations pin, transitively, with where each alias leads. What the schema editor
 * resolves a contract's or a data type's references in; its own and its declared catalogs' are the
 * ones it can name.
 */
data class GetReachableDataTypes(
    val catalog: CatalogId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<ReachableDataTypes>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_VIEW
    override val tenantKey get() = catalog.tenantKey
}

@Component
class GetReachableDataTypesHandler(
    private val jdbi: Jdbi,
    private val scopes: DataTypeScopes,
) : QueryHandler<GetReachableDataTypes, ReachableDataTypes> {
    override fun handle(query: GetReachableDataTypes): ReachableDataTypes = jdbi.withHandle<ReachableDataTypes, Exception> { scopes.reachable(it, it.versionOf(query.catalog, query)) }
}

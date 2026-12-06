// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.stencils.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.DataContractResolver
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.stencils.StencilStore
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode

/**
 * A stencil's parameters (ADR 0062 section 2): the field view of its parameter schema in the version
 * that holds it, a flat object schema without data type references, which an instance of it binds.
 * Null when the stencil is not there.
 */
data class GetStencilParameters(
    val id: StencilId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<StencilParameters?>,
    RequiresPermission {
    override val permission = Permission.STENCIL_VIEW
    override val tenantKey: TenantKey get() = id.tenantKey
}

/**
 * @property stored the parameter schema as it is stored and edited; null when it takes none.
 * @property parameters [stored] resolved: what an instance binds; [stored] itself when it includes
 *   no data type.
 */
data class StencilParameters(val stored: JsonNode?, val parameters: JsonNode?)

@Component
class GetStencilParametersHandler(
    private val jdbi: Jdbi,
    private val stencils: StencilStore,
    private val contracts: DataContractResolver,
) : QueryHandler<GetStencilParameters, StencilParameters?> {
    override fun handle(query: GetStencilParameters): StencilParameters? = jdbi.withHandle<StencilParameters?, Exception> { handle ->
        val at = handle.versionOf(query.id.catalogId, query)
        val stored = (stencils.get(handle, at, query.id) ?: return@withHandle null).parameterSchema
        StencilParameters(stored, (stored as? ObjectNode)?.let { contracts.fields(handle, at, it).node } ?: stored)
    }
}

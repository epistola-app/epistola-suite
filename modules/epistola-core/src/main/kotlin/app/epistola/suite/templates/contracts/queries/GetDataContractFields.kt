// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.DataContractResolver
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.templates.validation.FieldView
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * The fields of the template's data contract, the data types it includes followed (contract ADR 0009
 * part 3b): what a page listing the contract's fields shows. Never refused for a reference that
 * does not resolve, which shows as no field. Null when there is no such template.
 */
data class GetDataContractFields(
    val templateId: TemplateId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<DataContractFields?>,
    RequiresPermission {
    override val permission = Permission.TEMPLATE_VIEW
    override val tenantKey: TenantKey get() = templateId.tenantKey
}

/** @property fields the contract's fields, or null when the template has no contract */
data class DataContractFields(val fields: FieldView?)

@Component
class GetDataContractFieldsHandler(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
    private val resolver: DataContractResolver,
) : QueryHandler<GetDataContractFields, DataContractFields?> {
    override fun handle(query: GetDataContractFields): DataContractFields? = jdbi.withHandle<DataContractFields?, Exception> { handle ->
        val at = handle.versionOf(query.templateId.catalogId, query)
        val stored = readDataContract(handle, objectMapper, at, query.templateId) ?: return@withHandle null
        DataContractFields(stored.dataModel?.let { resolver.fields(handle, at, it) })
    }
}

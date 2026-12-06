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
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.validation.ResolvedContract
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * The template's data contract resolved for use (ADR 0061 section 2): what validating, filling
 * defaults and analysing data take, where [GetDataContract] gives the stored contract to edit. Null
 * when there is no such template.
 *
 * @throws app.epistola.suite.validation.ValidationException when the contract names a data type that
 *   cannot be resolved
 */
data class ResolveDataContract(
    val templateId: TemplateId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<ResolvedDataContract?>,
    RequiresPermission {
    override val permission = Permission.TEMPLATE_VIEW
    override val tenantKey: TenantKey get() = templateId.tenantKey
}

/**
 * @property contract the resolved contract, or null when the template has none
 * @property dataExamples the template's data examples, each example reference replaced by the data
 *   it names (as far as it resolves)
 */
data class ResolvedDataContract(
    val contract: ResolvedContract?,
    val dataExamples: List<DataExample>,
)

@Component
class ResolveDataContractHandler(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
    private val resolver: DataContractResolver,
) : QueryHandler<ResolveDataContract, ResolvedDataContract?> {
    override fun handle(query: ResolveDataContract): ResolvedDataContract? = jdbi.withHandle<ResolvedDataContract?, Exception> { handle ->
        val at = handle.versionOf(query.templateId.catalogId, query)
        val stored = readDataContract(handle, objectMapper, at, query.templateId) ?: return@withHandle null
        ResolvedDataContract(
            contract = stored.dataModel?.let { resolver.resolve(handle, at, it, stored.checkFormats).orThrow() },
            dataExamples = resolver.resolveExamples(handle, at, stored.dataExamples).examples,
        )
    }
}

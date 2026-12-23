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
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * A template's data examples as an application would send them (contract ADR 0009 part 1a): each
 * reference to a data type's example replaced by the data it names, as far as it resolves. Unlike
 * [ResolveDataContract] it needs no contract that resolves, so what offers an example to start from
 * (the Generate dialog, a load test, the application request) can always fill one in.
 */
data class ResolveDataExamples(
    val templateId: TemplateId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<ResolvedDataExamples?>,
    RequiresPermission {
    override val permission = Permission.TEMPLATE_VIEW
    override val tenantKey: TenantKey get() = templateId.tenantKey
}

/** @property examples the template's data examples, in order, their references resolved as far as they resolve */
data class ResolvedDataExamples(val examples: List<DataExample>)

@Component
class ResolveDataExamplesHandler(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
    private val resolver: DataContractResolver,
) : QueryHandler<ResolveDataExamples, ResolvedDataExamples?> {
    override fun handle(query: ResolveDataExamples): ResolvedDataExamples? = jdbi.withHandle<ResolvedDataExamples?, Exception> { handle ->
        val at = handle.versionOf(query.templateId.catalogId, query)
        val stored = readDataContract(handle, objectMapper, at, query.templateId) ?: return@withHandle null
        ResolvedDataExamples(resolver.resolveExamples(handle, at, stored.dataExamples).examples)
    }
}

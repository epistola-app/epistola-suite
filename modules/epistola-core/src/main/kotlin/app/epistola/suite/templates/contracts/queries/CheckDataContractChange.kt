// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker
import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker.BreakingChange
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * What saving [dataModel] as the template's data contract would break: the contract as it is stored
 * now compared with [dataModel] by [SchemaCompatibilityChecker], the rule a release's number follows
 * as well, so the editor's warning and the release agree. A template that has no schema yet has
 * nothing to break. Null when there is no such template.
 */
data class CheckDataContractChange(
    val templateId: TemplateId,
    /** The schema about to be saved; null to save none. */
    val dataModel: ObjectNode?,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<DataContractChangeCheck?>,
    RequiresPermission {
    override val permission = Permission.TEMPLATE_VIEW
    override val tenantKey: TenantKey get() = templateId.tenantKey
}

/** @property breakingChanges what data callers send now would no longer satisfy; empty when nothing breaks. */
data class DataContractChangeCheck(
    val breakingChanges: List<BreakingChange>,
)

@Component
class CheckDataContractChangeHandler(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
) : QueryHandler<CheckDataContractChange, DataContractChangeCheck?> {
    private val checker = SchemaCompatibilityChecker()

    override fun handle(query: CheckDataContractChange): DataContractChangeCheck? {
        val stored = jdbi.withHandle<_, Exception> { handle ->
            readDataContract(handle, objectMapper, handle.versionOf(query.templateId.catalogId, query), query.templateId)
        } ?: return null
        val old = stored.dataModel ?: return DataContractChangeCheck(emptyList())
        return DataContractChangeCheck(checker.checkCompatibility(old, query.dataModel).breakingChanges)
    }
}

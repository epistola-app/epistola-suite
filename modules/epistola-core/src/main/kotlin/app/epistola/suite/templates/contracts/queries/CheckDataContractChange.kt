// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts.queries

import app.epistola.suite.catalog.releases.CatalogDraft
import app.epistola.suite.catalog.releases.CatalogDrafts
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.templates.contracts.SchemaChangeCheck
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.node.ObjectNode

/**
 * What saving [dataModel] as the template's data contract would break for callers: measured against
 * the contract in the draft's base release, the one its release number is measured against
 * ([SchemaChangeCheck]). The contract editor's warning, so the editor and the release agree.
 *
 * Nothing breaks when the draft has no base release, or the template is not in it. A base that has
 * the template without a contract counts adding one as breaking, as the release does.
 */
data class CheckDataContractChange(
    val templateId: TemplateId,
    /** The schema about to be saved; null to save none. */
    val dataModel: ObjectNode?,
    /** Whether its formats would be checked (contract ADR 0009 part 2); null keeps the template's setting. */
    val checkFormats: Boolean? = null,
    /** The draft being edited; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef? = null,
) : Query<SchemaChangeCheck>,
    CatalogReleaseScoped,
    RequiresPermission {
    // It compares a schema of the caller's own, which only an editor of the template has.
    override val permission = Permission.TEMPLATE_EDIT
    override val tenantKey: TenantKey get() = templateId.tenantKey
}

@Component
class CheckDataContractChangeHandler(
    private val jdbi: Jdbi,
    private val drafts: CatalogDrafts,
) : QueryHandler<CheckDataContractChange, SchemaChangeCheck> {

    override fun handle(query: CheckDataContractChange): SchemaChangeCheck {
        val catalog = query.templateId.catalogId
        val draft = jdbi.withHandle<CatalogDraft?, Exception> { drafts.find(it, catalog, query.catalogVersion?.draft ?: DraftRef.Next) }
        val base = draft?.base ?: return SchemaChangeCheck.unmeasured(null)
        val released = GetDataContract(query.templateId, CatalogReleaseRef(catalog, DraftRef.Released(base))).query()
            ?: return SchemaChangeCheck.unmeasured(base)
        val stored = GetDataContract(query.templateId, query.catalogVersion).query()
        return SchemaChangeCheck.measure(
            base,
            released.dataModel,
            stored?.dataModel,
            query.dataModel,
            releasedChecks = released.checkFormats,
            storedChecks = stored?.checkFormats,
            nextChecks = query.checkFormats ?: stored?.checkFormats,
        )
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts.queries

import app.epistola.suite.catalog.releases.CatalogDraft
import app.epistola.suite.catalog.releases.CatalogDrafts
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.DataContractResolver
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.templates.contracts.FormatCheckChange
import app.epistola.suite.templates.contracts.SchemaChangeCheck
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * What saving [dataModel] as the template's data contract would break for callers: measured against
 * the contract in the draft's base release, the one its release number is measured against
 * ([SchemaChangeCheck]), each with the data types it includes resolved in its own version, as the
 * release does. The contract editor's warning, so the editor and the release agree.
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
    private val contracts: DataContractResolver,
    private val objectMapper: ObjectMapper,
) : QueryHandler<CheckDataContractChange, SchemaChangeCheck> {

    override fun handle(query: CheckDataContractChange): SchemaChangeCheck {
        val catalog = query.templateId.catalogId
        val draft = jdbi.withHandle<CatalogDraft?, Exception> { drafts.find(it, catalog, query.catalogVersion?.draft ?: DraftRef.Next) }
        val base = draft?.base ?: return SchemaChangeCheck.unmeasured(null)
        val inBase = GetDataContract(query.templateId, CatalogReleaseRef(catalog, DraftRef.Released(base)))
        val inDraft = GetDataContract(query.templateId, query.catalogVersion)
        val released = inBase.query() ?: return SchemaChangeCheck.unmeasured(base)
        val stored = inDraft.query()
        return jdbi.withHandle<SchemaChangeCheck, Exception> { handle ->
            val baseVersion = handle.versionOf(catalog, inBase)
            val draftVersion = handle.versionOf(catalog, inDraft)
            SchemaChangeCheck.measure(
                base,
                released.dataModel?.let { judged(handle, baseVersion, it, released.checkFormats) },
                stored?.dataModel?.let { judged(handle, draftVersion, it, stored.checkFormats) },
                query.dataModel?.let { judged(handle, draftVersion, it, query.checkFormats ?: stored?.checkFormats) },
            )
        }
    }

    /** [schema] as version [at] resolves it, which is what a release judges (`TemplateResourceType.changes`). */
    private fun judged(handle: Handle, at: ContentVersion, schema: ObjectNode, checkFormats: Boolean?): SchemaChangeCheck.JudgedSchema {
        @Suppress("UNCHECKED_CAST")
        val stored = objectMapper.convertValue(schema, Map::class.java) as Map<String, Any?>
        val fields = contracts.fieldsOf(handle, at, stored) ?: stored
        return SchemaChangeCheck.JudgedSchema(FormatCheckChange.Contract(stored, fields, checkFormats), objectMapper.valueToTree(fields))
    }
}

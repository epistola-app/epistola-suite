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
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.templates.validation.SchemaCompatibilityResult
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.node.ObjectNode

/**
 * How [examples] fare against [schema], a contract being edited for [templateId] and not saved, with
 * migration suggestions where a value can be converted. The schema resolves in the version
 * addressed, as saving it would (ADR 0061 section 2).
 *
 * TEMPLATE_EDIT, not view: it is part of editing a contract, and it evaluates author-supplied regular
 * expressions.
 *
 * @throws app.epistola.suite.validation.ValidationException when the schema names a data type that
 *   cannot be resolved
 */
data class AnalyzeSchemaCompatibility(
    val templateId: TemplateId,
    val schema: ObjectNode,
    val examples: List<DataExample>,
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<SchemaCompatibilityResult>,
    RequiresPermission {
    override val permission = Permission.TEMPLATE_EDIT
    override val tenantKey: TenantKey get() = templateId.tenantKey
}

@Component
class AnalyzeSchemaCompatibilityHandler(
    private val jdbi: Jdbi,
    private val resolver: DataContractResolver,
    private val validator: JsonSchemaValidator,
) : QueryHandler<AnalyzeSchemaCompatibility, SchemaCompatibilityResult> {
    override fun handle(query: AnalyzeSchemaCompatibility): SchemaCompatibilityResult {
        val contract = jdbi.withHandle<app.epistola.suite.templates.validation.ResolvedContract, Exception> { handle ->
            resolver.resolve(handle, handle.versionOf(query.templateId.catalogId, query), query.schema).orThrow()
        }
        return validator.analyzeCompatibility(contract, query.examples)
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.ContractResolution
import app.epistola.suite.datatypes.DataContractResolver
import app.epistola.suite.datatypes.ResolvedExamples
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.templates.validation.SchemaCompatibilityResult
import app.epistola.suite.templates.validation.ValidationError
import app.epistola.suite.validation.ValidationException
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
 * A schema naming a data type that cannot be resolved is not compatible, the reason its error.
 */
data class AnalyzeSchemaCompatibility(
    val templateId: TemplateId,
    val schema: ObjectNode,
    val examples: List<DataExample>,
    override val catalogVersion: CatalogReleaseRef?,
    /** Whether [schema]'s formats are checked, as it would be saved (contract ADR 0009 part 2); null leaves it to its dialect. */
    val checkFormats: Boolean? = null,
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
        val (resolution, examples) = jdbi.withHandle<Pair<ContractResolution, ResolvedExamples>, Exception> { handle ->
            val at = handle.versionOf(query.templateId.catalogId, query)
            resolver.resolve(handle, at, query.schema, query.checkFormats) to resolver.resolveExamples(handle, at, query.examples)
        }
        // A schema naming what cannot be resolved is reported, not thrown: the editor shows why.
        val contract = try {
            resolution.orThrow()
        } catch (e: ValidationException) {
            return SchemaCompatibilityResult(compatible = false, errors = listOf(ValidationError(e.message, e.field)), migrations = emptyList())
        }
        val result = validator.analyzeCompatibility(contract, examples.examples.filter { it.key !in examples.errors })
        if (examples.errors.isEmpty()) return result
        // An example whose reference does not resolve is not compatible, whatever its data.
        return result.copy(compatible = false, errors = examples.errors.values.flatten() + result.errors)
    }
}

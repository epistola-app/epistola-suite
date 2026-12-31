// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.migration.CatalogWireSchema
import app.epistola.catalog.protocol.CatalogResource
import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.catalog.protocol.ResourceDetail
import app.epistola.catalog.protocol.StencilResource
import app.epistola.catalog.protocol.TemplateResource
import app.epistola.catalog.schema.DataContracts
import app.epistola.catalog.schema.DataTypeScope
import app.epistola.catalog.schema.ExampleReferences
import app.epistola.catalog.validation.CatalogValidationFinding
import app.epistola.catalog.validation.ResourceResolution
import app.epistola.catalog.validation.ResourceValidationContext
import app.epistola.catalog.validation.ResourceValidator
import app.epistola.catalog.validation.ValidationSeverity
import app.epistola.suite.catalog.CatalogContent
import app.epistola.suite.catalog.ResourceExpansion
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.ReleaseCheck
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * The release check for data types (ADR 0061 section 7): every contract, parameter schema and data
 * type of the content being released, with its examples, is valid with the data types it includes as
 * this release resolves them. Publishing judges the content on its own, without another catalog's
 * data types, so what a newer release of one broke, an example taken away or a field made required,
 * is found only here.
 */
@Component
class ReleaseDataTypeCheck(
    private val jdbi: Jdbi,
    private val scopes: DataTypeScopes,
) : ReleaseCheck {
    /** @throws ValidationException naming every resource that no longer fits its data types, when one does not. */
    override fun requireSatisfied(at: ContentVersion, content: CatalogContent) {
        val resources = content.resourceDetails.mapValues { it.value.resource }
        val using = resources.values.filter(::usesDataTypes)
        if (using.isEmpty()) return
        val problems = jdbi.withHandle<List<Pair<CatalogResource, CatalogValidationFinding>>, Exception> { handle ->
            val scope = scopes.of(handle, at)
            using.flatMap { resource -> problems(at, resource, resources, scope).map { resource to it } }
        }
        val first = problems.firstOrNull() ?: return
        throw ValidationException(
            field = "resources",
            message = "Cannot release ${at.catalog.key.value}: " + problems.joinToString("; ") { (resource, finding) -> "${labelOf(resource)} ${finding.path.removePrefix(RESOURCE)}: ${finding.message}" },
            code = ValidationCode.entries.firstOrNull { it.wire == first.second.code } ?: ValidationCode.GENERIC,
        )
    }

    private fun problems(at: ContentVersion, resource: CatalogResource, resources: Map<String, CatalogResource>, scope: DataTypeScope): List<CatalogValidationFinding> {
        // Before the validator, which follows references without a limit.
        ResourceExpansion.findings(resource, scope, "$PATH.resource").takeIf { it.isNotEmpty() }?.let { return it }
        val context = ResourceValidationContext(
            catalogKey = at.catalog.key.value,
            resources = resources,
            paths = emptySet(),
            // Presence across catalogs is the reference guard's to judge, as when it is saved.
            dependencyResolver = { ResourceResolution.PRESENT },
            dataTypeScope = scope,
        )
        // Without a contract to judge its examples by, the validator does not look at what they take.
        val untyped = (resource as? TemplateResource)?.takeIf { it.dataModel == null }?.let { untypedExamples(it, scope) }.orEmpty()
        // Only what data types decide: publishing judged the rest, with the binaries and declarations at hand.
        return ResourceValidator.validate(ResourceDetail(CatalogWireSchema.CURRENT_VERSION, resource), context, PATH).findings
            .filter { finding -> finding.severity == ValidationSeverity.ERROR && FIELDS.any { finding.path.startsWith(RESOURCE + it) } } + untyped
    }

    /** The values the examples of [template] take that are not there. */
    private fun untypedExamples(template: TemplateResource, scope: DataTypeScope): List<CatalogValidationFinding> = template.dataExamples.orEmpty().flatMapIndexed { index, example ->
        DataContracts.resolveExample(example.data, scope).findings.map { CatalogValidationFinding(it.code, ValidationSeverity.ERROR, "${RESOURCE}dataExamples[$index].data#${it.pointer}", it.message) }
    }

    private fun usesDataTypes(resource: CatalogResource): Boolean = when (resource) {
        is TemplateResource -> includes(resource.dataModel) || resource.dataExamples.orEmpty().any { takes(it.data) }
        is StencilResource -> includes(resource.parameterSchema)
        is DataTypeResource -> includes(resource.schema) || resource.dataExamples.orEmpty().any { takes(it.data) }
        else -> false
    }

    private fun includes(schema: Map<String, Any?>?) = schema != null && DataContracts.includesDataType(schema)

    private fun takes(data: Any?) = ExampleReferences.find(data).isNotEmpty()

    private fun labelOf(resource: CatalogResource) = when (resource) {
        is DataTypeResource -> "data type '${resource.key}'"
        else -> "${resource.type} '${resource.key}'"
    }

    private companion object {
        const val PATH = "content"
        const val RESOURCE = "$PATH.resource."

        /** The members of a resource data types decide about. */
        val FIELDS = listOf("dataModel", "dataExamples", "parameterSchema", "schema")
    }
}

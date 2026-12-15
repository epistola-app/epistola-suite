// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.migration.CatalogWireSchema
import app.epistola.catalog.protocol.ResourceDetail
import app.epistola.catalog.protocol.TextFields
import app.epistola.catalog.protocol.TextResource
import app.epistola.catalog.validation.CatalogValidationCodes
import app.epistola.catalog.validation.CatalogValidationFinding
import app.epistola.catalog.validation.ResourceResolution
import app.epistola.catalog.validation.ResourceValidationContext
import app.epistola.catalog.validation.ResourceValidator
import app.epistola.catalog.validation.ValidationSeverity
import app.epistola.generation.StandardTextFilling
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.datatypes.DataTypeScopes
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Handle
import org.springframework.stereotype.Component

/**
 * What saving and releasing a text check (ADR 0059, "What is checked"), by the catalog validator's own
 * rules, in the scope of the version it is in ([DataTypeScopes]): each alternative's content a
 * `text-content-v1` document and its language a BCP 47 tag no other alternative has, every value's
 * path a simple field of the text's data type outside any list, with a format that fits it, and
 * every expression one that can be read.
 *
 * A data type that is not there, and one through an alias the version does not declare, are left to
 * [app.epistola.suite.catalog.revisions.DraftReferenceGuard], as for every other reference: the text
 * names its data type in the reference index ([TextResourceType.references]).
 */
@Component
class TextChecks(private val scopes: DataTypeScopes) {
    /** Refuses [text] as text [key] of version [at], with the first problem by place. */
    fun requireValid(handle: Handle, at: ContentVersion, key: String, text: TextContent) = requireValid(handle, at, text.resource(key))

    /** Refuses [resource], a text of version [at], with the first problem by place. */
    fun requireValid(handle: Handle, at: ContentVersion, resource: TextResource) {
        val finding = problems(handle, at, resource).firstOrNull() ?: return
        throw ValidationException(
            field = finding.path.removePrefix("$PATH.resource."),
            message = "Text '${resource.key}': ${finding.message}",
            code = codeOf(finding),
        )
    }

    /** Everything that keeps [resource], a text of version [at], from being saved or released, by place. */
    fun problems(handle: Handle, at: ContentVersion, resource: TextResource): List<CatalogValidationFinding> {
        val context = ResourceValidationContext(
            catalogKey = at.catalog.key.value,
            resources = mapOf("${TextStore.TEXT}/${resource.key}" to resource),
            paths = emptySet(),
            // Presence across catalogs is the reference guard's to judge, here as for every reference.
            dependencyResolver = { ResourceResolution.PRESENT },
            dataTypeScope = scopes.of(handle, at),
        )
        val catalog = ResourceValidator.validate(ResourceDetail(CatalogWireSchema.CURRENT_VERSION, resource), context, PATH).findings
            .filter { it.severity == ValidationSeverity.ERROR && it.code !in LEFT_TO_THE_GUARD }
        return (catalog + expressionProblems(resource)).sortedBy { it.path }
    }

    /**
     * An expression that cannot be read: what the catalog's rules leave to whoever evaluates it, here
     * the suite's JSONata ([StandardTextFilling.expressionProblem]).
     */
    private fun expressionProblems(resource: TextResource): List<CatalogValidationFinding> = resource.alternatives.flatMapIndexed { index, alternative ->
        TextFields.placeholdersIn(alternative.content).mapNotNull { placeholder ->
            val expression = placeholder.expression ?: return@mapNotNull null
            val problem = StandardTextFilling.expressionProblem(expression) ?: return@mapNotNull null
            CatalogValidationFinding(
                code = CatalogValidationCodes.TEXT_PLACEHOLDER_INVALID,
                severity = ValidationSeverity.ERROR,
                path = "$PATH.resource.alternatives[$index].content",
                message = "placeholder '${placeholder.id}' has an expression that cannot be read: $problem",
            )
        }
    }

    /** The code a refusal for [finding] carries. */
    fun codeOf(finding: CatalogValidationFinding): ValidationCode = ValidationCode.entries.firstOrNull { it.wire == finding.code } ?: ValidationCode.GENERIC

    private companion object {
        const val PATH = "text"

        val LEFT_TO_THE_GUARD = setOf(
            CatalogValidationCodes.DATA_TYPE_MISSING,
            CatalogValidationCodes.RESOURCE_REFERENCE_MISSING,
            CatalogValidationCodes.DEPENDENCY_CATALOG_UNDECLARED,
        )
    }
}

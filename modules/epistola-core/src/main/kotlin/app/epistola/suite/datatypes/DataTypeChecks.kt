// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.migration.CatalogWireSchema
import app.epistola.catalog.protocol.ResourceDetail
import app.epistola.catalog.validation.CatalogValidationCodes
import app.epistola.catalog.validation.CatalogValidationFinding
import app.epistola.catalog.validation.ResourceResolution
import app.epistola.catalog.validation.ResourceValidationContext
import app.epistola.catalog.validation.ResourceValidator
import app.epistola.catalog.validation.ValidationSeverity
import app.epistola.suite.catalog.ResourceExpansion
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Handle
import org.springframework.stereotype.Component

/**
 * What saving a data type checks (ADR 0061 section 4), by the catalog validator's own rules, in the
 * scope of the draft it is saved in ([DataTypeScopes]): a schema that is valid, references that are
 * not refused (an external URL, a fragment, a cycle, an `$id`, the example keyword in a schema), and
 * examples with valid unique keys and names whose resolved data the resolved data type accepts. One
 * that becomes too large when its references are followed is refused before that ([ResourceExpansion]).
 *
 * A reference to a data type that is not there, and one through an alias the draft does not declare,
 * are left to [app.epistola.suite.catalog.revisions.DraftReferenceGuard], which refuses one when it
 * is new and keeps one that already dangled, as for every other reference.
 */
@Component
class DataTypeChecks(private val scopes: DataTypeScopes) {
    /** Refuses [fields] as data type [key] of draft [at], with the first problem by place. */
    fun requireValid(handle: Handle, at: ContentVersion, key: String, fields: DataTypeFields) {
        val resource = fields.resource(key).copy(metadata = fields.metadata?.takeIf { it.isNotEmpty() })
        val scope = scopes.of(handle, at, listOf(resource))
        // Before the validator, which follows references without a limit.
        ResourceExpansion.findings(resource, scope, "$PATH.resource").firstOrNull()?.let { throw refusal(it) }
        val context = ResourceValidationContext(
            catalogKey = at.catalog.key.value,
            resources = mapOf("${DataTypeStore.DATA_TYPE}/$key" to resource),
            paths = emptySet(),
            // Presence across catalogs is the reference guard's to judge, here as for every reference.
            dependencyResolver = { ResourceResolution.PRESENT },
            dataTypeScope = scope,
        )
        val finding = ResourceValidator.validate(ResourceDetail(CatalogWireSchema.CURRENT_VERSION, resource), context, PATH).findings
            .filter { it.severity == ValidationSeverity.ERROR && it.code !in LEFT_TO_THE_GUARD }
            .minByOrNull { it.path }
            ?: return
        throw refusal(finding)
    }

    private fun refusal(finding: CatalogValidationFinding) = ValidationException(
        field = finding.path.removePrefix("$PATH.resource."),
        message = finding.message,
        code = ValidationCode.entries.firstOrNull { it.wire == finding.code } ?: ValidationCode.GENERIC,
    )

    private companion object {
        const val PATH = "dataType"

        val LEFT_TO_THE_GUARD = setOf(
            CatalogValidationCodes.DATA_TYPE_MISSING,
            CatalogValidationCodes.RESOURCE_REFERENCE_MISSING,
            CatalogValidationCodes.DEPENDENCY_CATALOG_UNDECLARED,
        )
    }
}

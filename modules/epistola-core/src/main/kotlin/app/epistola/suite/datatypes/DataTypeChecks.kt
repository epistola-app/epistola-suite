// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.migration.CatalogWireSchema
import app.epistola.catalog.protocol.ResourceDetail
import app.epistola.catalog.schema.DataTypeLookup
import app.epistola.catalog.schema.DataTypeScope
import app.epistola.catalog.schema.ExampleReferences
import app.epistola.catalog.schema.LocatedExampleReference
import app.epistola.catalog.schema.SchemaReference
import app.epistola.catalog.schema.SchemaReferences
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
 * is new and keeps one that already dangled, as for every other reference. A reference through the
 * catalog's own key is refused here, as in a contract.
 */
@Component
class DataTypeChecks(private val scopes: DataTypeScopes, private val exampleUse: DataTypeExampleUse) {
    /** Refuses [fields] as data type [key] of draft [at], with the first problem by place. */
    fun requireValid(handle: Handle, at: ContentVersion, key: String, fields: DataTypeFields) {
        val resource = fields.resource(key).copy(metadata = fields.metadata?.takeIf { it.isNotEmpty() })
        exampleUse.holdTaken(handle, at, fields.dataExamples.map { it.data })
        val scope = scopes.of(handle, at, listOf(resource))
        ownKeyReference(at.catalog.key.value, fields, scope)?.let { throw it }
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

    /**
     * The refusal of a reference through the catalog's own key [own]: content names its own catalog
     * without an alias (contract ADR 0003), and neither the validator, judging a resource on its own,
     * nor the reference guard, which reads the own key as the catalog itself, says so. Null when
     * there is none, or when the catalog declares another one under that alias.
     */
    private fun ownKeyReference(own: String, fields: DataTypeFields, scope: DataTypeScope): ValidationException? {
        val inSchema = SchemaReferences.find(fields.schema).mapNotNull { located -> (located.reference as? SchemaReference.DataType)?.let { Triple("schema#${located.pointer}", it.alias, it.key) } }
        val inExamples = fields.dataExamples.flatMapIndexed { index, example ->
            ExampleReferences.find(example.data).mapNotNull { located -> (located as? LocatedExampleReference.Valid)?.let { Triple("dataExamples[$index].data#${it.pointer}", it.reference.alias, it.reference.key) } }
        }
        val (field, _, key) = (inSchema + inExamples).firstOrNull { (_, alias, key) -> alias == own && scope.find(alias, key) == DataTypeLookup.UndeclaredAlias } ?: return null
        return ValidationException(field, "'$own' is this catalog itself: name its data type '$key' without a catalog", ValidationCode.DEPENDENCY_CATALOG_UNDECLARED)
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

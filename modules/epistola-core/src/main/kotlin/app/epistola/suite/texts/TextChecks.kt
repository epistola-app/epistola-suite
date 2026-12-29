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
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.datatypes.DataTypeScopes
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Handle
import org.springframework.stereotype.Component

/**
 * What saving and releasing a text check (ADR 0059, "What is checked"), by the catalog validator's own
 * rules, in the scope of the version it is in ([DataTypeScopes]): each alternative's content a
 * `text-content-v1` document and its language a BCP 47 tag no other alternative has, every
 * placeholder's id used once, and every expression one that can be read, in a text with a data
 * type. Whether an expression reads fields its data type has is not checked, as for a template's
 * expressions.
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
        return mostTellingSchemaFindings(catalog).sortedBy { it.path }
    }

    /**
     * [findings] with each alternative's content schema refusal cut to the one message that says what
     * is wrong. The content schema chooses a node's kind by `oneOf`, so one wrong placeholder brings a
     * message from every kind it was tried as, about the words beside it too ("does not have a value
     * in the enumeration list_item"). The telling one is the deepest, and at one depth not the node's
     * `type`, which only says which kind was tried.
     */
    private fun mostTellingSchemaFindings(findings: List<CatalogValidationFinding>): List<CatalogValidationFinding> {
        val (schema, others) = findings.partition { it.code == CatalogValidationCodes.TEXT_CONTENT_INVALID }
        val telling = schema.groupBy { it.path }.values.map { atOnePlace ->
            atOnePlace.maxWith(compareBy<CatalogValidationFinding> { depthOf(it) }.thenBy { !pointerOf(it).endsWith("/type") })
        }
        return others + telling
    }

    private fun pointerOf(finding: CatalogValidationFinding): String = POINTER.find(finding.message)?.groupValues?.get(1).orEmpty()

    private fun depthOf(finding: CatalogValidationFinding): Int = pointerOf(finding).count { it == '/' }

    /** The code a refusal for [finding] carries. */
    fun codeOf(finding: CatalogValidationFinding): ValidationCode = ValidationCode.entries.firstOrNull { it.wire == finding.code } ?: ValidationCode.GENERIC

    private companion object {
        const val PATH = "text"

        /** The JSON pointer a schema message starts with: `/content/0/content/1/attrs: …`. */
        val POINTER = Regex("^(/[^:]*):")

        val LEFT_TO_THE_GUARD = setOf(
            CatalogValidationCodes.DATA_TYPE_MISSING,
            CatalogValidationCodes.RESOURCE_REFERENCE_MISSING,
            CatalogValidationCodes.DEPENDENCY_CATALOG_UNDECLARED,
        )
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog

import app.epistola.catalog.archive.CatalogArchive
import app.epistola.catalog.protocol.CatalogResource
import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.catalog.protocol.StencilResource
import app.epistola.catalog.protocol.TemplateResource
import app.epistola.catalog.schema.DataTypeCatalog
import app.epistola.catalog.schema.DataTypeScope
import app.epistola.catalog.validation.CatalogValidationCodes
import app.epistola.catalog.validation.CatalogValidationFinding
import app.epistola.catalog.validation.ValidationSeverity
import app.epistola.suite.validation.SchemaExpansion

/**
 * Finds the schemas and examples of catalog resources that become too large when their references
 * are followed ([SchemaExpansion]). Asked before the contract library's validator, which follows them
 * without a limit (#1645); its findings are in the validator's form, codes and paths.
 */
internal object ResourceExpansion {
    /** What of [archive], and of the releases it carries, is too large, by the scope the validator reads an archive in. */
    fun findings(archive: CatalogArchive): List<CatalogValidationFinding> {
        val resources = archive.resourceDetails.mapValues { it.value.resource }
        val scope = scopeOf(archive.manifest.catalog.key, resources)
        return resources.toSortedMap().flatMap { (key, resource) -> findings(resource, scope, "resources/$key.json.resource") } +
            archive.dependencies.flatMap { release -> findings(release.archive).map { it.copy(path = "${release.path}!/${it.path}") } }
    }

    /** Catalog [catalogKey] on its own: its data types, and another catalog's not at hand. */
    fun scopeOf(catalogKey: String, resources: Map<String, CatalogResource>): DataTypeScope = DataTypeScope.of(
        DataTypeCatalog(registry = null, namespace = null, key = catalogKey),
        resources.values.filterIsInstance<DataTypeResource>().associateBy { it.key },
    )

    /** What of [resource], at [path], is too large, its references resolved in [scope]. */
    fun findings(resource: CatalogResource, scope: DataTypeScope, path: String): List<CatalogValidationFinding> {
        fun schema(schema: Map<String, Any?>?, field: String, code: String) = if (schema == null || SchemaExpansion.fits(schema, scope)) null else error(code, "$path.$field", SchemaExpansion.SCHEMA_REFUSAL)
        fun examples(data: List<Any?>, code: String) = if (SchemaExpansion.examplesFit(data, scope)) null else error(code, "$path.dataExamples", SchemaExpansion.EXAMPLE_REFUSAL)
        return when (resource) {
            is TemplateResource -> listOfNotNull(
                schema(resource.dataModel, "dataModel", CatalogValidationCodes.TEMPLATE_DATA_SCHEMA_INVALID),
                examples(resource.dataExamples.orEmpty().map { it.data }, CatalogValidationCodes.TEMPLATE_DATA_EXAMPLE_INVALID),
            )

            is StencilResource -> listOfNotNull(schema(resource.parameterSchema, "parameterSchema", CatalogValidationCodes.STENCIL_PARAMETER_SCHEMA_INVALID))

            is DataTypeResource -> listOfNotNull(
                schema(resource.schema, "schema", CatalogValidationCodes.DATA_TYPE_SCHEMA_INVALID),
                examples(resource.dataExamples.orEmpty().map { it.data }, CatalogValidationCodes.DATA_TYPE_EXAMPLE_INVALID),
            )

            else -> emptyList()
        }
    }

    private fun error(code: String, path: String, message: String) = CatalogValidationFinding(code, ValidationSeverity.ERROR, path, message)
}

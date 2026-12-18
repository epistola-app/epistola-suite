// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.api.error.KnownValidationCodes
import app.epistola.api.model.MissingResource
import app.epistola.api.model.ValidationError
import app.epistola.suite.api.v1.shared.PreviewOverBudgetException
import app.epistola.suite.api.v1.shared.UnsupportedSortDirectionException
import app.epistola.suite.api.v1.shared.UnsupportedSortException
import app.epistola.suite.assets.AssetInUseException
import app.epistola.suite.assets.AssetNotFoundException
import app.epistola.suite.assets.AssetTooLargeException
import app.epistola.suite.assets.UnsupportedAssetTypeException
import app.epistola.suite.attributes.AttributeNotFoundException
import app.epistola.suite.attributes.codelists.CodeListNotFoundException
import app.epistola.suite.attributes.codelists.commands.CodeListInUseException
import app.epistola.suite.attributes.codelists.commands.CodeListNotRefreshableException
import app.epistola.suite.attributes.commands.AllowedValuesInUseException
import app.epistola.suite.attributes.commands.AttributeInUseException
import app.epistola.suite.catalog.CatalogNotFoundException
import app.epistola.suite.catalog.CatalogNotUpgradeableException
import app.epistola.suite.catalog.CatalogReadOnlyException
import app.epistola.suite.catalog.commands.CatalogBundleException
import app.epistola.suite.catalog.commands.CatalogImportConflictException
import app.epistola.suite.catalog.commands.CatalogImportDependenciesMissingException
import app.epistola.suite.catalog.commands.CatalogNameMismatchException
import app.epistola.suite.catalog.commands.CatalogNameRequiredException
import app.epistola.suite.catalog.commands.CatalogReleaseTakenException
import app.epistola.suite.catalog.commands.CatalogReleaseVersionException
import app.epistola.suite.catalog.commands.CatalogUpgradeConflictException
import app.epistola.suite.catalog.merge.MergeBaseMissingException
import app.epistola.suite.catalog.merge.MergeConflictsUnresolvedException
import app.epistola.suite.catalog.merge.MergeEntryNotFoundException
import app.epistola.suite.catalog.merge.MergeNotApplicableException
import app.epistola.suite.catalog.merge.MergePreviewOutdatedException
import app.epistola.suite.catalog.merge.MergeRefusedException
import app.epistola.suite.catalog.migrations.CatalogSchemaTooNewException
import app.epistola.suite.catalog.migrations.CatalogSchemaTooOldException
import app.epistola.suite.catalog.migrations.CatalogSchemaUnknownException
import app.epistola.suite.catalog.registry.NamespaceNotGrantedException
import app.epistola.suite.catalog.registry.RegistryArchiveRejectedException
import app.epistola.suite.catalog.registry.RegistryReleaseNotFoundException
import app.epistola.suite.catalog.registry.ReleaseNumberTakenException
import app.epistola.suite.catalog.registry.ReleaseRegistryConflictException
import app.epistola.suite.catalog.registry.ReleaseRegistryNotFoundException
import app.epistola.suite.catalog.releases.CatalogDependenciesUnreleasedException
import app.epistola.suite.catalog.releases.CatalogDraftInUseException
import app.epistola.suite.catalog.releases.CatalogDraftIsNextException
import app.epistola.suite.catalog.releases.CatalogDraftNameInUseException
import app.epistola.suite.catalog.releases.CatalogDraftReference
import app.epistola.suite.catalog.releases.CatalogReleaseBehindException
import app.epistola.suite.catalog.releases.CatalogReleaseHeldException
import app.epistola.suite.catalog.releases.CatalogReleaseIsReleasedException
import app.epistola.suite.catalog.releases.CatalogReleaseNotFoundException
import app.epistola.suite.catalog.revisions.ReleaseInUseException
import app.epistola.suite.catalog.sources.CatalogHasNoSourceException
import app.epistola.suite.common.ResourceModifiedException
import app.epistola.suite.datatypes.DataTypeInUseException
import app.epistola.suite.datatypes.DataTypeNotFoundException
import app.epistola.suite.documents.CatalogNotReleasedException
import app.epistola.suite.documents.DefaultVariantNotFoundException
import app.epistola.suite.documents.DocumentNotFoundException
import app.epistola.suite.documents.EnvironmentNotFoundException
import app.epistola.suite.documents.GenerationJobNotCancellableException
import app.epistola.suite.documents.GenerationJobNotFoundException
import app.epistola.suite.documents.NoPublishedVersionException
import app.epistola.suite.documents.NoReleaseDeployedException
import app.epistola.suite.documents.ReleaseNotFoundException
import app.epistola.suite.documents.TemplateNotInReleaseException
import app.epistola.suite.documents.TemplateVariantNotFoundException
import app.epistola.suite.documents.VersionNotFoundException
import app.epistola.suite.environments.EnvironmentDeploymentRefusedException
import app.epistola.suite.environments.EnvironmentInUseException
import app.epistola.suite.environments.ReleaseDependenciesMissingException
import app.epistola.suite.environments.ReleaseNotDeployableException
import app.epistola.suite.fonts.FontNotFoundException
import app.epistola.suite.stencils.StencilInUseException
import app.epistola.suite.stencils.StencilNotFoundException
import app.epistola.suite.stencils.StencilVersionNotFoundException
import app.epistola.suite.templates.TemplateNotFoundException
import app.epistola.suite.templates.commands.variants.DefaultVariantDeletionException
import app.epistola.suite.templates.contracts.DataContractUnresolvedException
import app.epistola.suite.templates.services.AmbiguousVariantResolutionException
import app.epistola.suite.templates.services.NoMatchingVariantException
import app.epistola.suite.tenants.TenantNotFoundException
import app.epistola.suite.themes.ThemeInUseException
import app.epistola.suite.themes.ThemeNotFoundException
import app.epistola.suite.validation.DuplicateIdException

/**
 * Immutable mapping data for a single exception type.
 *
 * @property problemType The RFC 9457 problem type (code, title, status, …).
 * @property detail      Produces the human-readable detail string from the exception.
 * @property extensions Produces the extension map rendered as top-level JSON fields.
 * @property logMessage  Produces the `logger.warn` payload for the exception.
 */
data class ApiExceptionMapping(
    val problemType: ApiProblemType,
    val detail: (Throwable) -> String,
    val extensions: (Throwable) -> Map<String, Any?>,
    val logMessage: (Throwable) -> String,
)

/**
 * Central registry that maps concrete exception classes to their problem-detail
 * metadata. Used by [ApiExceptionHandler.handleMappedApiException] so that
 * simple domain exceptions do not need a dedicated `@ExceptionHandler` method.
 */
object ApiExceptionMappings {
    private val registry: Map<Class<out Throwable>, ApiExceptionMapping>

    init {
        val builder = ApiExceptionMappingBuilder()

        // A parameter value the endpoint does not take: a validation problem naming the parameter,
        // with the values it does take.
        builder.register<UnsupportedSortException>(
            problemType = ApiProblemTypes.VALIDATION_ERROR,
            defaultDetail = "The requested sort key is not supported by this endpoint",
            extensions = { parameterRejected("sort", it.value, it.supportedValues) },
            logMessage = { "Unsupported sort '${it.value}'; supported: ${it.supportedValues.joinToString(", ")}" },
        )

        builder.register<UnsupportedSortDirectionException>(
            problemType = ApiProblemTypes.VALIDATION_ERROR,
            defaultDetail = "The requested sort direction is not supported",
            extensions = { parameterRejected("direction", it.value, it.supportedValues) },
            logMessage = { "Unsupported sort direction '${it.value}'; supported: ${it.supportedValues.joinToString(", ")}" },
        )

        // A preview over its render budget: the caller asked for more than a render may do, said with
        // the reason (which limit, what to make smaller) rather than as a 500.
        builder.register<PreviewOverBudgetException>(
            problemType = ApiProblemTypes.BAD_REQUEST,
            defaultDetail = "The document is too large to render",
            logMessage = { "Preview over its render budget: ${it.message}" },
        )

        builder.register<ThemeNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Theme not found",
            extensions = { mapOf("themeKey" to it.themeId.value) },
            logMessage = { "Theme not found: ${it.themeId}" },
        )

        builder.register<TenantNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Tenant not found",
            extensions = { mapOf("tenantKey" to it.tenantId.value, missing(MissingResource.Kind.TENANT)) },
            logMessage = { "Tenant not found: ${it.tenantId}" },
        )

        builder.register<AttributeNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Attribute not found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "catalogKey" to it.catalogId.value,
                    "attributeKey" to it.attributeId.value,
                )
            },
            logMessage = { "Attribute not found: tenant=${it.tenantId} catalog=${it.catalogId} attribute=${it.attributeId}" },
        )

        builder.register<CodeListNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Code list not found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "catalogKey" to it.catalogId.value,
                    "codeListKey" to it.codeListId.value,
                )
            },
            logMessage = { "Code list not found: tenant=${it.tenantId} catalog=${it.catalogId} codeList=${it.codeListId}" },
        )

        builder.register<TemplateNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Template not found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "templateKey" to it.templateId.value,
                    missing(MissingResource.Kind.TEMPLATE, template = it.templateId.value),
                )
            },
            logMessage = { "Template not found: tenant=${it.tenantId} template=${it.templateId}" },
        )

        builder.register<StencilNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Stencil not found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "stencilKey" to it.stencilId.value,
                )
            },
            logMessage = { "Stencil not found: tenant=${it.tenantId} stencil=${it.stencilId}" },
        )

        builder.register<DataTypeNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Data type not found",
            extensions = { mapOf("dataTypeKey" to it.dataTypeId.value) },
            logMessage = { "Data type not found: ${it.dataTypeId}" },
        )

        builder.register<StencilVersionNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Stencil version not found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "catalogKey" to it.catalogId.value,
                    "stencilKey" to it.stencilId.value,
                    "versionId" to it.versionId.value,
                )
            },
            logMessage = { "Stencil version not found: tenant=${it.tenantId} catalog=${it.catalogId} stencil=${it.stencilId} version=${it.versionId}" },
        )

        builder.register<FontNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Font not found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "catalogKey" to it.catalogId.value,
                    "fontKey" to it.fontId.value,
                )
            },
            logMessage = { "Font not found: tenant=${it.tenantId} catalog=${it.catalogId} font=${it.fontId}" },
        )

        builder.register<GenerationJobNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Generation job not found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "requestId" to it.requestId.value.toString(),
                )
            },
            logMessage = { "Generation job not found: tenant=${it.tenantId} requestId=${it.requestId}" },
        )

        builder.register<GenerationJobNotCancellableException>(
            problemType = ApiProblemTypes.GENERATION_JOB_NOT_CANCELLABLE,
            defaultDetail = "Generation job cannot be cancelled",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "requestId" to it.requestId.value.toString(),
                )
            },
            logMessage = { "Generation job not cancellable: tenant=${it.tenantId} requestId=${it.requestId} reason=${it.reason}" },
        )

        builder.register<DocumentNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Document not found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "documentId" to it.documentId.value.toString(),
                )
            },
            logMessage = { "Document not found: tenant=${it.tenantId} documentId=${it.documentId}" },
        )

        builder.register<ThemeInUseException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "Theme is in use and cannot be deleted",
            extensions = { mapOf("themeKey" to it.themeId.value) },
            logMessage = { "Theme in use, cannot delete: ${it.themeId}" },
        )

        builder.register<DefaultVariantDeletionException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "Cannot delete the default variant",
            extensions = { mapOf("variantKey" to it.variantId.value) },
            logMessage = { "Cannot delete default variant: ${it.variantId}" },
        )

        builder.register<NoMatchingVariantException>(
            problemType = ApiProblemTypes.NO_MATCHING_VARIANT,
            defaultDetail = "No matching variant found",
            extensions = {
                mapOf(
                    "templateKey" to it.templateId.value,
                    "requiredAttributes" to it.criteria.requiredAttributes,
                )
            },
            logMessage = { "No matching variant for template ${it.templateId}: ${it.criteria}" },
        )

        builder.register<AmbiguousVariantResolutionException>(
            problemType = ApiProblemTypes.AMBIGUOUS_VARIANT,
            defaultDetail = "Ambiguous variant resolution",
            extensions = {
                mapOf(
                    "templateKey" to it.templateId.value,
                    "tiedVariants" to it.tiedVariantIds.map { id -> id.value },
                )
            },
            logMessage = { "Ambiguous variant resolution for template ${it.templateId}: ${it.tiedVariantIds}" },
        )

        builder.register<AttributeInUseException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "Attribute is in use and cannot be deleted",
            extensions = {
                mapOf(
                    "attributeKey" to it.attributeId.key,
                    "variantCount" to it.variantCount,
                )
            },
            logMessage = { "Cannot delete attribute ${it.attributeId}: still in use by ${it.variantCount} variant(s)" },
        )

        builder.register<AllowedValuesInUseException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "Cannot remove allowed values that are in use by existing variants",
            extensions = {
                mapOf(
                    "attributeKey" to it.attributeId.key,
                    "valuesInUse" to it.removedValues,
                )
            },
            logMessage = { "Cannot narrow allowed values for attribute ${it.attributeId}: values ${it.removedValues} are in use" },
        )

        builder.register<TemplateVariantNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Template variant not found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "templateKey" to it.templateId.value,
                    "variantKey" to it.variantId.value,
                    missing(MissingResource.Kind.VARIANT, template = it.templateId.value, variant = it.variantId.value),
                )
            },
            logMessage = { "Template variant not found: ${it.message}" },
        )

        builder.register<VersionNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Version not found",
            extensions = {
                mapOf(
                    "templateKey" to it.templateId.value,
                    "variantKey" to it.variantId.value,
                    "versionId" to it.versionId.value,
                )
            },
            logMessage = { "Version not found: ${it.message}" },
        )

        builder.register<EnvironmentNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Environment not found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "environmentKey" to it.environmentId.value,
                    missing(MissingResource.Kind.ENVIRONMENT, environment = it.environmentId.value),
                )
            },
            logMessage = { "Environment not found: ${it.message}" },
        )

        builder.register<CatalogNotReleasedException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "The catalog has no release to generate from",
            extensions = {
                mapOf("tenantKey" to it.tenantKey.value, "catalogKey" to it.catalogKey.value, missing(MissingResource.Kind.RELEASE))
            },
            logMessage = { "Catalog not released: ${it.message}" },
        )

        builder.register<TemplateNotInReleaseException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "The release does not contain the requested template or variant",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantKey.value,
                    "catalogKey" to it.catalogKey.value,
                    "releaseVersion" to it.releaseVersion,
                    "templateKey" to it.templateId.value,
                    "variantKey" to it.variantId?.value,
                    missing(
                        if (it.variantId == null) MissingResource.Kind.TEMPLATE else MissingResource.Kind.VARIANT,
                        // A draft has no version, and the exception names it by label, not release id.
                        release = if (it.draftLabel == null) it.releaseVersion else null,
                        template = it.templateId.value,
                        variant = it.variantId?.value,
                    ),
                )
            },
            logMessage = { "Template not in release: ${it.message}" },
        )

        builder.register<NoPublishedVersionException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "No published version found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "templateKey" to it.templateId.value,
                    "variantKey" to it.variantId.value,
                )
            },
            logMessage = { "No published version: ${it.message}" },
        )

        builder.register<DefaultVariantNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "No default variant found",
            extensions = {
                mapOf(
                    "tenantKey" to it.tenantId.value,
                    "templateKey" to it.templateId.value,
                )
            },
            logMessage = { "Default variant not found: ${it.message}" },
        )

        builder.register<AssetNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Asset not found",
            extensions = { emptyMap() },
            logMessage = { "Asset not found: ${it.message}" },
        )

        builder.register<AssetTooLargeException>(
            problemType = ApiProblemTypes.CONTENT_TOO_LARGE,
            defaultDetail = "Asset exceeds maximum size",
            extensions = { emptyMap() },
            logMessage = { "Asset too large: ${it.message}" },
        )

        // The content's format is refused: 415, the generic type the contract registers for it.
        builder.register<UnsupportedAssetTypeException>(
            problemType = ApiProblemTypes.UNSUPPORTED_MEDIA_TYPE,
            defaultDetail = "Unsupported asset media type",
            extensions = { emptyMap() },
            logMessage = { "Unsupported asset type: ${it.message}" },
        )

        builder.register<AssetInUseException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "Asset is in use and cannot be deleted",
            extensions = {
                mapOf(
                    "assetKey" to it.assetId.value,
                    "usages" to it.usages.map { usage ->
                        mapOf(
                            "templateName" to usage.templateName,
                            "variantTitle" to usage.variantTitle,
                        )
                    },
                )
            },
            logMessage = { "Cannot delete asset ${it.assetId}: in use by ${it.usages.size} template(s)" },
        )

        builder.register<EnvironmentInUseException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "Environment is in use and cannot be deleted",
            extensions = {
                mapOf(
                    "environmentKey" to it.environmentId.value,
                    "deploymentCount" to it.deploymentCount,
                )
            },
            logMessage = { "Cannot delete environment ${it.environmentId}: it serves ${it.deploymentCount} release(s)" },
        )

        builder.register<NoReleaseDeployedException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "No release of the catalog is deployed to the environment",
            extensions = {
                mapOf(
                    "environmentKey" to it.environmentKey.value,
                    "catalogKey" to it.catalogKey.value,
                    missing(MissingResource.Kind.RELEASE, environment = it.environmentKey.value, versionRange = it.versionSelector),
                )
            },
            logMessage = { "No release deployed: ${it.message}" },
        )

        builder.register<ReleaseNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "The catalog has no such release that can be rendered",
            extensions = {
                mapOf(
                    "catalogKey" to it.catalogKey.value,
                    "releaseVersion" to it.releaseVersion,
                    missing(MissingResource.Kind.RELEASE, versionRange = it.releaseVersion),
                )
            },
            logMessage = { "Release not found: ${it.message}" },
        )

        builder.register<ReleaseNotDeployableException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "The release cannot be deployed",
            extensions = { mapOf("catalogKey" to it.catalogKey.value, "releaseVersion" to it.version) },
            logMessage = { "Release not deployable: ${it.message}" },
        )

        builder.register<ReleaseDependenciesMissingException>(
            problemType = ApiProblemTypes.RELEASE_DEPENDENCIES_MISSING,
            defaultDetail = "The release renders with releases the environment does not serve",
            extensions = {
                mapOf(
                    "missingDependencies" to it.missing.map { dependency ->
                        mapOf(
                            "registry" to dependency.registry,
                            "namespace" to dependency.namespace,
                            "catalogKey" to dependency.catalogKey,
                            "releaseVersion" to dependency.releaseVersion,
                            // Contract 2.0 knows one reason: the release cannot be had.
                            "reason" to "UNAVAILABLE",
                        )
                    },
                )
            },
            logMessage = { "Release dependencies missing: ${it.message}" },
        )

        builder.register<CatalogImportDependenciesMissingException>(
            problemType = ApiProblemTypes.RELEASE_DEPENDENCIES_MISSING,
            defaultDetail = "The release pins releases that cannot be had",
            extensions = {
                mapOf(
                    "missingDependencies" to it.missing.map { dependency ->
                        mapOf(
                            "registry" to dependency.registry,
                            "namespace" to dependency.namespace,
                            "catalogKey" to dependency.catalogKey,
                            "releaseVersion" to dependency.releaseVersion,
                            "reason" to "UNAVAILABLE",
                        )
                    },
                )
            },
            logMessage = { "Import refused, dependency releases missing: ${it.message}" },
        )

        builder.register<CatalogImportConflictException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "The import conflicts with what the tenant has",
            logMessage = { "Import refused: ${it.message}" },
        )

        builder.register<CatalogReleaseTakenException>(
            problemType = ApiProblemTypes.RELEASE_NUMBER_TAKEN,
            defaultDetail = "The tenant has this release as another: its number with other content, or its id",
            logMessage = { "Import refused, release taken: ${it.message}" },
        )

        builder.register<CatalogNameRequiredException>(
            problemType = ApiProblemTypes.BAD_REQUEST,
            defaultDetail = "The archive is from before catalogs named their registry and namespace; name both",
            logMessage = { "Import refused, catalog unnamed: ${it.message}" },
        )

        builder.register<CatalogNameMismatchException>(
            problemType = ApiProblemTypes.BAD_REQUEST,
            defaultDetail = "The archive names another registry or namespace; an import never renames a catalog",
            logMessage = { "Import refused, another name: ${it.message}" },
        )

        builder.register<app.epistola.suite.catalog.releases.CatalogDraftUnchangedException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "The draft has nothing to release: nothing changed against its base",
            extensions = { mapOf("base" to it.base) },
            logMessage = { "Release refused: ${it.message}" },
        )

        // The contract's generic type: a stencil in use is not a problem a caller acts on differently.
        builder.register<StencilInUseException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "The stencil is in use and cannot be deleted",
            logMessage = { "Deleting a stencil refused: ${it.message}" },
        )

        // The contract's generic type, as for a stencil in use; the detail names what uses it.
        builder.register<DataTypeInUseException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "The data type is in use and cannot be deleted",
            extensions = { mapOf("dataTypeKey" to it.dataTypeId.value) },
            logMessage = { "Deleting a data type refused: ${it.message}" },
        )

        // Only a draft can name a data type it cannot resolve: releasing refuses it.
        builder.register<DataContractUnresolvedException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "The data contract names a data type this release cannot resolve",
            extensions = { mapOf("templateKey" to it.templateKey) },
            logMessage = { "Bundling a data contract refused: ${it.message}" },
        )

        // Both discard refusals are `catalog-draft-in-use`, each naming everything that relies on the draft.
        builder.register<CatalogDraftInUseException>(
            problemType = ApiProblemTypes.CATALOG_DRAFT_IN_USE,
            defaultDetail = "Drafts of other catalogs build on this draft",
            extensions = { draftInUseMembers(it.dependents, emptyList()) },
            logMessage = { "Discarding a draft refused: ${it.message}" },
        )

        builder.register<CatalogDependenciesUnreleasedException>(
            problemType = ApiProblemTypes.RELEASE_DEPENDENCIES_UNRELEASED,
            defaultDetail = "The draft uses drafts of other catalogs",
            extensions = {
                mapOf(
                    "unreleasedDependencies" to it.unreleased.map { dependency ->
                        mapOf(
                            "registry" to dependency.registry,
                            "namespace" to dependency.namespace,
                            "catalogKey" to dependency.catalogKey,
                            "versionId" to dependency.versionId,
                            "draftName" to dependency.draftName,
                        )
                    },
                )
            },
            logMessage = { "Release refused, dependency drafts not released along: ${it.message}" },
        )

        builder.register<ReleaseInUseException>(
            problemType = ApiProblemTypes.RELEASE_IN_USE,
            defaultDetail = "The release is in use",
            extensions = {
                mapOf(
                    "catalogKey" to it.catalogKey.value,
                    "releaseVersion" to it.version,
                    "environments" to it.environments,
                    "pinnedBy" to it.pinnedBy,
                )
            },
            logMessage = { "Release in use: ${it.message}" },
        )

        builder.register<CatalogReadOnlyException>(
            problemType = ApiProblemTypes.CATALOG_READ_ONLY,
            defaultDetail = "The catalog cannot be changed in this installation",
            extensions = { listOfNotNull("catalogKey" to it.catalogKey.value, it.reason?.let { reason -> "readOnlyReason" to reason.wire }).toMap() },
            logMessage = { "Write to read-only catalog rejected: ${it.message}" },
        )

        builder.register<MergeConflictsUnresolvedException>(
            problemType = ApiProblemTypes.MERGE_CONFLICTS_UNRESOLVED,
            defaultDetail = "Every resource changed on both sides needs a resolution",
            extensions = { mapOf("unresolvedConflicts" to it.conflicts) },
            logMessage = { "Merge refused, conflicts without a resolution: ${it.message}" },
        )

        builder.register<MergeRefusedException>(
            problemType = ApiProblemTypes.MERGE_REFUSED,
            defaultDetail = "The merge's result would leave a reference that does not resolve; keep the draft's side, or take the release's side of what it needs too",
            extensions = { emptyMap() },
            logMessage = { "Merge refused: ${it.message}" },
        )

        builder.register<MergeEntryNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "The merge does not list that entry",
            logMessage = { "Merge entry not found: ${it.message}" },
        )

        builder.register<MergeNotApplicableException>(
            problemType = ApiProblemTypes.MERGE_NOT_APPLICABLE,
            defaultDetail = "The merge does not apply",
            extensions = { emptyMap() },
            logMessage = { "Merge not applicable: ${it.message}" },
        )

        // Merging, and reading the sides of an entry of a merge, without the merge base (contract ADR 0005).
        builder.register<MergeBaseMissingException>(
            problemType = ApiProblemTypes.MERGE_BASE_MISSING,
            defaultDetail = "This installation does not have the release both the draft and the release come from; get it first",
            extensions = { mapOf("version" to it.version, "fingerprint" to it.fingerprint) },
            logMessage = { "Merge refused, merge base missing: ${it.message}" },
        )

        builder.register<MergePreviewOutdatedException>(
            problemType = ApiProblemTypes.MERGE_PREVIEW_OUTDATED,
            defaultDetail = "The draft or the release changed since the preview; preview again",
            extensions = { emptyMap() },
            logMessage = { "Merge refused, preview outdated: ${it.message}" },
        )

        builder.register<CatalogNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Catalog not found",
            extensions = { mapOf("catalogKey" to it.catalogKey.value, missing(MissingResource.Kind.CATALOG)) },
            logMessage = { "Catalog not found: ${it.catalogKey}" },
        )

        builder.register<CatalogNotUpgradeableException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "Catalog cannot be upgraded",
            extensions = { mapOf("catalogKey" to it.catalogKey.value) },
            logMessage = { "Catalog not upgradeable: ${it.message}" },
        )

        builder.register<CatalogReleaseVersionException>(
            problemType = ApiProblemTypes.BAD_REQUEST,
            defaultDetail = "Catalog release version is invalid",
            extensions = { emptyMap() },
            logMessage = { "Catalog release version rejected: ${it.message}" },
        )

        builder.register<CatalogUpgradeConflictException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "Catalog upgrade is blocked by resources that are still in use",
            extensions = { mapOf("conflicts" to it.conflicts) },
            logMessage = { "Catalog upgrade blocked by ${it.conflicts.size} conflict(s)" },
        )

        builder.register<CatalogSchemaTooNewException>(
            problemType = ApiProblemTypes.CATALOG_SCHEMA_TOO_NEW,
            defaultDetail = "Catalog wire schema version is newer than this instance supports",
            extensions = { mapOf("version" to it.version, "supportedVersion" to it.current) },
            logMessage = { "Catalog import rejected — wire schema too new: ${it.message}" },
        )

        builder.register<CatalogSchemaTooOldException>(
            problemType = ApiProblemTypes.CATALOG_SCHEMA_TOO_OLD,
            defaultDetail = "Catalog wire schema version predates the oldest supported version",
            extensions = { mapOf("version" to it.version, "baselineVersion" to it.baseline) },
            logMessage = { "Catalog import rejected — wire schema too old: ${it.message}" },
        )

        builder.register<CatalogSchemaUnknownException>(
            problemType = ApiProblemTypes.CATALOG_SCHEMA_UNKNOWN,
            defaultDetail = "Unrecognised catalog wire payload",
            logMessage = { "Catalog import rejected — unrecognised wire payload: ${it.message}" },
        )

        builder.register<CodeListInUseException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "Code list is in use and cannot be deleted",
            extensions = { emptyMap() },
            logMessage = { "Cannot delete code list: still bound by an attribute. ${it.message}" },
        )

        builder.register<CodeListNotRefreshableException>(
            problemType = ApiProblemTypes.BAD_REQUEST,
            defaultDetail = "Code list is not URL-sourced and cannot be refreshed",
            extensions = { emptyMap() },
            logMessage = { "Code list refresh rejected: ${it.message}" },
        )

        builder.register<ApiOperationNotImplementedException>(
            problemType = ApiProblemTypes.OPERATION_NOT_IMPLEMENTED,
            defaultDetail = "API operation is not implemented",
            extensions = { mapOf("operation" to it.operation) },
            logMessage = { "API operation not implemented: ${it.operation}" },
        )

        builder.register<CatalogReleaseNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "Catalog version not found",
            extensions = { mapOf("catalogKey" to it.catalogKey.value, "version" to it.version) },
            logMessage = { "Catalog version not found: catalog=${it.catalogKey} version=${it.version}" },
        )

        builder.register<CatalogReleaseIsReleasedException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "The catalog version is released and cannot change",
            extensions = { mapOf("catalogKey" to it.catalogKey.value, "version" to it.version) },
            logMessage = { "Write to a released catalog version refused: catalog=${it.catalogKey} version=${it.version}" },
        )

        builder.register<CatalogBundleException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "The catalog bundle cannot be imported here as it is",
            extensions = { emptyMap() },
            logMessage = { "Catalog bundle refused: ${it.message}" },
        )

        builder.register<CatalogDraftNameInUseException>(
            problemType = ApiProblemTypes.CATALOG_DRAFT_NAME_IN_USE,
            defaultDetail = "Another draft of the catalog has this name",
            extensions = { mapOf("catalogKey" to it.catalogKey.value, "name" to it.name) },
            logMessage = { "Draft name in use: catalog=${it.catalogKey} name=${it.name}" },
        )

        builder.register<CatalogDraftIsNextException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "The next release has no name of its own",
            extensions = { mapOf("catalogKey" to it.catalogKey.value) },
            logMessage = { "Draft operation refused for its kind: ${it.message}" },
        )

        builder.register<ResourceModifiedException>(
            problemType = ApiProblemTypes.RESOURCE_MODIFIED,
            defaultDetail = "The resource changed since it was read",
            extensions = { mapOf("expectedRevision" to it.expected, "currentRevision" to it.current) },
            logMessage = { "Stale write refused: ${it.message}" },
        )

        builder.register<EnvironmentDeploymentRefusedException>(
            problemType = ApiProblemTypes.ENVIRONMENT_DEPLOYMENT_REFUSED,
            defaultDetail = "The environment cannot serve that version",
            logMessage = { "Environment deployment refused: ${it.message}" },
        )

        builder.register<ReleaseRegistryNotFoundException>(
            problemType = ApiProblemTypes.RELEASE_REGISTRY_NOT_FOUND,
            defaultDetail = "This installation has no release registry of that name",
            logMessage = { "Release registry not found: ${it.name}" },
        )

        builder.register<ReleaseNumberTakenException>(
            problemType = ApiProblemTypes.RELEASE_NUMBER_TAKEN,
            defaultDetail = "The release registry holds this version with other content",
            logMessage = { "Release number taken: ${it.message}" },
        )

        builder.register<NamespaceNotGrantedException>(
            problemType = ApiProblemTypes.NAMESPACE_NOT_GRANTED,
            defaultDetail = "The release registry does not grant this installation the catalog's namespace",
            logMessage = { "Namespace not granted: ${it.message}" },
        )

        builder.register<RegistryReleaseNotFoundException>(
            problemType = ApiProblemTypes.NOT_FOUND,
            defaultDetail = "The release registry does not hold that release",
            logMessage = { "Registry release not found: ${it.message}" },
        )

        builder.register<RegistryArchiveRejectedException>(
            problemType = ApiProblemTypes.BAD_REQUEST,
            defaultDetail = "The release registry served something that is not the catalog release asked for",
            logMessage = { "Registry archive rejected: ${it.message}" },
        )

        builder.register<ReleaseRegistryConflictException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "The request conflicts with what the tenant has",
            logMessage = { "Release registry refused: ${it.message}" },
        )

        builder.register<CatalogHasNoSourceException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "The catalog has no source",
            logMessage = { "No catalog source: ${it.message}" },
        )

        builder.register<CatalogReleaseBehindException>(
            problemType = ApiProblemTypes.CATALOG_VERSION_BEHIND,
            defaultDetail = "The draft is behind releases it does not contain",
            extensions = { mapOf("catalogKey" to it.catalogKey.value, "version" to it.version, "behind" to it.behind) },
            logMessage = { "Release refused, behind not acknowledged: ${it.message}" },
        )

        builder.register<CatalogReleaseHeldException>(
            problemType = ApiProblemTypes.CATALOG_DRAFT_IN_USE,
            defaultDetail = "The draft alone holds resources something outside it still uses",
            extensions = { draftInUseMembers(it.dependents, it.heldResources) },
            logMessage = { "Discarding a draft refused: ${it.message}" },
        )

        // Creating a resource under a key that is taken (contract: 409 on every create).
        builder.register<DuplicateIdException>(
            problemType = ApiProblemTypes.CONFLICT,
            defaultDetail = "A resource with this key already exists",
            logMessage = { "Create refused, key taken: ${it.message}" },
        )

        registry = builder.build()
    }

    /**
     * Looks up the mapping for a concrete exception class.
     * Returns `null` when the exception has not been registered (callers should
     * fall back to their own specialised handling).
     */
    fun forException(ex: Throwable): ApiExceptionMapping? = registry[ex.javaClass]

    /**
     * Returns every exception class that has been registered in this registry.
     * Used by consistency tests to verify parity with the
     * [ApiExceptionHandler.handleMappedApiException] annotation.
     */
    fun registeredClasses(): Set<Class<out Throwable>> = registry.keys.toSet()

    /** Every problem type a registered exception answers with; `ProblemTypeRegistryTest` holds them to the contract. */
    fun registeredProblemTypes(): Set<ApiProblemType> = registry.values.mapTo(mutableSetOf()) { it.problemType }

    /** The members of `catalog-draft-in-use`: the drafts naming the draft, in full, and the resources only it holds as `resourceType/resourceKey`. */
    private fun draftInUseMembers(dependents: List<CatalogDraftReference>, heldResources: List<String>): Map<String, Any?> = mapOf(
        "dependents" to dependents.map {
            mapOf("registry" to it.registry, "namespace" to it.namespace, "catalogKey" to it.catalogKey, "releaseId" to it.releaseId, "releaseName" to it.releaseName)
        },
        "heldResources" to heldResources,
    )

    /** A query parameter's [value] the endpoint does not take: `errors[]` names [parameter], and the members list what it takes. */
    private fun parameterRejected(parameter: String, value: String, supportedValues: List<String>): Map<String, Any?> = mapOf(
        "errors" to listOf(ValidationError(field = parameter, message = "must be one of ${supportedValues.joinToString(", ")}", rejectedValue = value, code = KnownValidationCodes.ENUM)),
        "value" to value,
        "supportedValues" to supportedValues,
    )
}

private class ApiExceptionMappingBuilder {
    private val map = mutableMapOf<Class<out Throwable>, ApiExceptionMapping>()

    inline fun <reified T : Throwable> register(
        problemType: ApiProblemType,
        defaultDetail: String,
        crossinline extensions: (T) -> Map<String, Any?> = { emptyMap() },
        crossinline logMessage: (T) -> String = { "" },
    ) {
        map[T::class.java] = ApiExceptionMapping(
            problemType = problemType,
            detail = { ex -> (ex as T).message ?: defaultDetail },
            extensions = { ex -> extensions(ex as T) },
            logMessage = { ex -> logMessage(ex as T) },
        )
    }

    fun build(): Map<Class<out Throwable>, ApiExceptionMapping> = map.toMap()
}

/**
 * The `missing` member of a `not-found` problem (contract 2.0.0-rc.2, `NotFoundProblemDetail`): what
 * did not exist, and the context the request named, so a client tells "no release in production
 * satisfies ^2.0.0" from "release 1.4.0 lacks template besluit" without parsing `detail` (RFC 9457
 * §3.1.4). The catalog is left out: the exceptions carry its key alone, the contract's reference
 * needs its registry and namespace too, and the client already knows which catalog it asked for.
 */
private fun missing(
    kind: MissingResource.Kind,
    environment: String? = null,
    versionRange: String? = null,
    release: String? = null,
    template: String? = null,
    variant: String? = null,
): Pair<String, Map<String, String>> = app.epistola.api.error.ProblemDetails.MISSING_PROPERTY to listOf(
    // As a map with only what is known: a property the contract makes optional is absent, not null.
    "kind" to kind.value,
    "environment" to environment,
    "versionRange" to versionRange,
    "release" to release,
    "template" to template,
    "variant" to variant,
).mapNotNull { (name, value) -> value?.let { name to it } }.toMap()

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.queries

import app.epistola.generation.pdf.PdfMetadata
import app.epistola.generation.pdf.RenderLimitExceededException
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.documents.DefaultVariantNotFoundException
import app.epistola.suite.documents.preview.ReleasePreviewResolver
import app.epistola.suite.generation.DocumentPreviewRenderer
import app.epistola.suite.generation.GenerationService
import app.epistola.suite.generation.previewContext
import app.epistola.suite.generation.release.CatalogSelection
import app.epistola.suite.generation.release.ReleaseTargetResolver
import app.epistola.suite.i18n.TenantLocaleResolver
import app.epistola.suite.mediator.Mediator
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.templates.TemplateNotFoundException
import app.epistola.suite.templates.analysis.TemplatePathExtractor
import app.epistola.suite.templates.queries.GetDocumentTemplate
import app.epistola.suite.templates.queries.variants.GetVariantSummaries
import app.epistola.suite.templates.services.VariantResolver
import app.epistola.suite.templates.services.VariantSelectionCriteria
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.templates.validation.TemplateDataAnalyzer
import app.epistola.suite.templates.validation.TemplateDataInvalidException
import app.epistola.suite.tenants.TenantNotFoundException
import app.epistola.suite.tenants.queries.GetTenant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayOutputStream

/** What a preview came to. */
sealed interface PreviewOutcome {
    /** The PDF, with the preview watermark. */
    class Rendered(val pdf: ByteArray) : PreviewOutcome

    /**
     * The render went over its budget (too many elements, or too slow) and was stopped. The reason
     * says which limit and what to make smaller. Nothing was rendered.
     */
    data class OverBudget(val reason: String) : PreviewOutcome
}

/**
 * Preview a published version via the REST API.
 *
 * Data that breaks the contract fails with [TemplateDataInvalidException], which carries the
 * [AnalyzeTemplateData] result so the caller learns which fields to supply or correct.
 *
 * @property tenantId Tenant that owns the template
 * @property templateId Template to preview
 * @property data JSON data to populate the template
 * @property variantId Explicit variant (mutually exclusive with variantSelectionCriteria)
 * @property variantSelectionCriteria Attribute criteria for auto-selecting a variant
 * @property releaseVersion A version selector (npm range grammar, an exact version included): the
 *   highest candidate release satisfying it is rendered. Despite the name it need not be a release.
 * @property environmentId Environment whose releases are the candidates; without it, every release
 *   of the catalog that kept its content is. With neither, the highest candidate is rendered.
 */
data class PreviewDocument(
    val catalog: CatalogId,
    val templateId: TemplateKey,
    val data: ObjectNode,
    val variantId: VariantKey? = null,
    val variantSelectionCriteria: VariantSelectionCriteria? = null,
    val releaseVersion: String? = null,
    val environmentId: EnvironmentKey? = null,
    /**
     * Render the working copy (each variant's draft, live theme and resources) instead of a release.
     * Generation never does this; a preview may, so an author can see unreleased work.
     */
    val workingCopy: Boolean = false,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : CatalogReleaseScoped,
    Query<PreviewOutcome>,
    RequiresPermission {
    val tenantId: TenantKey get() = catalog.tenantKey
    val catalogKey: CatalogKey get() = catalog.key
    override val permission get() = Permission.DOCUMENT_GENERATE
    override val tenantKey get() = tenantId

    init {
        require(variantId == null || variantSelectionCriteria == null) {
            "Cannot specify both variantId and variantSelectionCriteria"
        }
        require(!workingCopy || (releaseVersion == null && environmentId == null)) {
            "The working copy is not a release: it cannot be combined with releaseVersion or environmentId"
        }
    }
}

@Component
class PreviewDocumentHandler(
    private val mediator: Mediator,
    private val releasePreview: ReleasePreviewResolver,
    private val analyzer: TemplateDataAnalyzer,
    private val pathExtractor: TemplatePathExtractor,
    private val localeResolver: TenantLocaleResolver,
    private val generationService: GenerationService,
    private val variantResolver: VariantResolver,
    private val objectMapper: ObjectMapper,
    private val targetResolver: ReleaseTargetResolver,
) : QueryHandler<PreviewDocument, PreviewOutcome> {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun handle(query: PreviewDocument): PreviewOutcome = try {
        PreviewOutcome.Rendered(render(query))
    } catch (e: RenderLimitExceededException) {
        log.info("Preview stopped by its render budget template={} reason=\"{}\"", query.templateId, e.message)
        PreviewOutcome.OverBudget(e.message.orEmpty())
    }

    private fun render(query: PreviewDocument): ByteArray {
        if (query.workingCopy) return previewWorkingCopy(query)
        // Through an environment that follows a draft, the preview is that draft, as generation renders it.
        val selection = query.environmentId?.let { targetResolver.select(query.catalog, it, query.releaseVersion) }
        if (selection is CatalogSelection.Draft) return previewDraft(query, selection)
        return previewRelease(query)
    }

    private fun previewDraft(query: PreviewDocument, selection: CatalogSelection.Draft): ByteArray {
        val target = targetResolver.resolveIn(query.catalog, selection, query.templateId, query.variantId, query.variantSelectionCriteria)
        return mediator.query(
            PreviewVariant(
                catalog = query.catalog,
                templateId = query.templateId,
                variantId = target.variantKey,
                data = query.data,
                catalogVersion = CatalogReleaseRef(query.catalog, DraftRef.Id(selection.source.draftId)),
                partOfPreviewDocument = true,
            ),
        )
    }

    /**
     * The release the environment serves, or the catalog's latest without one, exactly as generation
     * would render it, with the preview watermark.
     */
    private fun previewRelease(query: PreviewDocument): ByteArray {
        val preview = releasePreview.resolve(
            query.catalog,
            query.templateId,
            query.data,
            query.variantId,
            query.variantSelectionCriteria,
            query.environmentId,
            query.releaseVersion,
        )
        val inputs = preview.inputs
        inputs.dataModel?.let {
            val analysis = analyzer.analyze(it, preview.data, pathExtractor.extractReferencedPaths(inputs.templateModel))
            if (!analysis.valid) throw TemplateDataInvalidException(analysis, preview.data)
        }

        @Suppress("UNCHECKED_CAST")
        val dataMap = objectMapper.convertValue(preview.data, Map::class.java) as Map<String, Any?>
        val out = ByteArrayOutputStream()
        generationService.renderPdfFromRelease(
            inputs = inputs,
            data = dataMap,
            outputStream = out,
            metadata = PdfMetadata(
                title = inputs.templateName,
                author = preview.tenant.name,
                generationContext = inputs.previewContext(query.templateId.value, preview.variantKey, query.environmentId),
            ),
            culture = localeResolver.resolveCulture(preview.tenant, inputs.variantAttributes),
            watermarkText = DocumentPreviewRenderer.PREVIEW_WATERMARK,
            purpose = app.epistola.suite.generation.RenderPurpose.PREVIEW,
        )
        return out.toByteArray()
    }

    /** Each variant's draft with live resources: the editor's view, reachable from the API. */
    private fun previewWorkingCopy(query: PreviewDocument): ByteArray {
        val templateId = TemplateId(query.templateId, query.catalog)
        val variant = query.variantId
            ?: query.variantSelectionCriteria?.let { variantResolver.resolve(templateId, it, query.catalogVersion) }
            ?: mediator.query(GetVariantSummaries(templateId, catalogVersion = query.catalogVersion)).firstOrNull { it.isDefault }?.id
            ?: throw DefaultVariantNotFoundException(query.tenantId, query.templateId)
        return mediator.query(
            PreviewVariant(
                catalog = query.catalog,
                templateId = query.templateId,
                variantId = variant,
                data = query.data,
                catalogVersion = query.catalogVersion,
                partOfPreviewDocument = true,
            ),
        )
    }
}

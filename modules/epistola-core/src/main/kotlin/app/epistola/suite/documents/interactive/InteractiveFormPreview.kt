// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.interactive

import app.epistola.generation.pdf.PdfMetadata
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.preview.PreviewDataHandling
import app.epistola.suite.documents.preview.PreviewDataMarker
import app.epistola.suite.generation.DocumentPreviewRenderer
import app.epistola.suite.generation.DraftDocumentRenderer
import app.epistola.suite.generation.GenerationService
import app.epistola.suite.generation.RenderPurpose
import app.epistola.suite.generation.generationContext
import app.epistola.suite.generation.release.ReleaseRef
import app.epistola.suite.generation.release.ReleaseRenderSource
import app.epistola.suite.i18n.TenantLocaleResolver
import app.epistola.suite.mediator.Mediator
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.SystemUser
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.tenants.TenantNotFoundException
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.texts.StandardTexts
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayOutputStream

/**
 * Renders the preview on a form (contract ADR 0011: "the renderer, so the form can preview"): the
 * request's own target, its bound release or the draft its environment follows, its variant, with
 * the data on the form and the preview watermark, exactly as a worker would render it after
 * submission. While data is missing it renders with each gap marked (contract ADR 0013); it is then a
 * preview only, since that data cannot be submitted. Nothing in the call chooses a template, release or
 * variant.
 *
 * It is the renderer on a page reachable without signing in, so it is limited per node by
 * [PreviewLimits]: each form one preview at a time and [PREVIEWS_PER_MINUTE] a minute, all forms
 * together `epistola.generation.interactive.preview-concurrency` at once. Previews refused for a wrong
 * value never render and do not count as such; they count against [CHECKS_PER_MINUTE], as every one does.
 */
@Component
class InteractiveFormPreview(
    private val releaseRenderSource: ReleaseRenderSource,
    private val generationService: GenerationService,
    private val draftRenderer: DraftDocumentRenderer,
    private val schemaValidator: JsonSchemaValidator,
    private val localeResolver: TenantLocaleResolver,
    private val objectMapper: ObjectMapper,
    private val mediator: Mediator,
    private val standardTexts: StandardTexts,
    private val dataMarker: PreviewDataMarker,
    properties: InteractiveGenerationProperties,
) {
    private val limits = PreviewLimits(PREVIEWS_PER_MINUTE, CHECKS_PER_MINUTE, properties.previewConcurrency)

    /** What [check] finds in the data on the form, or null when this form is over what it may have checked. */
    fun <T : Any> checking(request: DocumentGenerationRequest, check: () -> T): T? = limits.withinCheckLimits(request.id, check)

    /**
     * The PDF, or null when this form, or the node, is over its preview limits. [dataHandling] is null for
     * data that satisfies the contract, which renders as the document will.
     */
    fun render(request: DocumentGenerationRequest, data: ObjectNode, dataHandling: PreviewDataHandling?): ByteArray? = limits.withinLimits(request.id) {
        SecurityContext.runWithPrincipal(SystemUser.principalForTenant(request.tenantKey)) { renderNow(request, data, dataHandling) }
    }

    private fun renderNow(request: DocumentGenerationRequest, given: ObjectNode, dataHandling: PreviewDataHandling?): ByteArray {
        // Each standard text filled in as submitting would, with what is missing shown as its label (ADR 0059).
        val data = standardTexts.fill(TemplateId(request.templateKey, request.catalogId), request.variantKey, StandardTexts.at(request), given).data
        val draftId = request.draftId
        if (draftId != null) {
            return draftRenderer.render(request.catalogId, request.templateKey, request.variantKey, data, draftId, request.generationContext(), dataHandling).pdf
        }
        val version = requireNotNull(request.releaseVersion) { "A request bound to neither a release nor a draft predates 2.0 and has no form" }
        val tenant = mediator.query(GetTenant(id = request.tenantKey)) ?: throw TenantNotFoundException(request.tenantKey)
        val inputs = releaseRenderSource.resolve(tenant, ReleaseRef(request.catalogId, version), request.templateKey.value, request.variantKey.value, request.environmentKey)
        val effective = inputs.dataModel?.let { schemaValidator.applyDefaults(it.fields, data) } ?: data
        val marking = dataHandling?.let { dataMarker.marking(inputs.dataModel, effective, inputs.templateModel, it) }

        @Suppress("UNCHECKED_CAST")
        val dataMap = objectMapper.convertValue(effective, Map::class.java) as Map<String, Any?>
        val out = ByteArrayOutputStream()
        generationService.renderPdfFromRelease(
            inputs = inputs,
            data = dataMap,
            outputStream = out,
            metadata = PdfMetadata(title = inputs.templateName, author = tenant.name),
            culture = localeResolver.resolveCulture(tenant, inputs.variantAttributes),
            watermarkText = DocumentPreviewRenderer.PREVIEW_WATERMARK,
            purpose = RenderPurpose.FORM_PREVIEW,
            dataMarking = marking,
        )
        return out.toByteArray()
    }

    companion object {
        const val PREVIEWS_PER_MINUTE = 20

        /** Above what the page asks for by itself: it waits 1.5 seconds after the last change, so 40 a minute. */
        const val CHECKS_PER_MINUTE = 60
    }
}

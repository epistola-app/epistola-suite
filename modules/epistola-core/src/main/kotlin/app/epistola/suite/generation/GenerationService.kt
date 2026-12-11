// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation

import app.epistola.generation.MissingValues
import app.epistola.generation.RenderCulture
import app.epistola.generation.pdf.AssetResolver
import app.epistola.generation.pdf.DirectPdfRenderer
import app.epistola.generation.pdf.FontFamilyResolver
import app.epistola.generation.pdf.PdfMetadata
import app.epistola.generation.pdf.RenderMode
import app.epistola.generation.pdf.RenderingDefaults
import app.epistola.generation.pdf.ResolvedTheme
import app.epistola.suite.catalog.dependencies.DraftDependencyView
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.generation.release.ReleaseRenderInputs
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.templates.validation.ResolvedContract
import app.epistola.suite.templates.validation.TemplateDocumentValidator
import app.epistola.suite.templates.validation.ValidationError
import app.epistola.suite.themes.ResolvedThemeSnapshot
import app.epistola.suite.themes.ThemeStyleResolver
import app.epistola.suite.time.EpistolaClock
import app.epistola.template.model.TemplateDocument
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.io.OutputStream

/**
 * Result of preview data validation.
 */
data class PreviewValidationResult(
    val valid: Boolean,
    val errors: List<ValidationError> = emptyList(),
)

/**
 * Service for document generation operations.
 * Wraps the generation module's DirectPdfRenderer and provides template lookup.
 */
@Service
class GenerationService(
    private val objectMapper: ObjectMapper,
    private val schemaValidator: JsonSchemaValidator,
    private val themeStyleResolver: ThemeStyleResolver,
    private val pdfRenderer: DirectPdfRenderer,
    private val templateDocumentValidator: TemplateDocumentValidator,
    private val renderLimits: RenderLimitsProperties,
) {
    /**
     * Renders a PDF from a template document and data context.
     *
     * Theme resolution cascade:
     * 1. Variant-level theme (TemplateDocument.themeRef override) - highest priority
     * 2. Template-level default theme (templateDefaultThemeId parameter) - fallback
     * 3. Tenant default theme (catalogDefaultThemeId parameter) - ultimate fallback
     *
     * When a theme is resolved, theme styles are merged:
     * - Theme document styles serve as defaults, template document styles override
     * - Theme block style presets are made available for blocks with stylePreset
     *
     * @param tenantId The tenant ID (required for theme lookup)
     * @param templateModel The template document (either from live editor or pre-fetched draft)
     * @param data The data context for expression evaluation
     * @param outputStream The output stream to write the PDF to
     * @param templateDefaultThemeId Optional default theme from DocumentTemplate (variant can override)
     * @param catalogDefaultThemeId Optional default theme from Tenant (ultimate fallback)
     * @param contract The template's data contract, by whose simple fields the placeholders of
     *   supplied rich text are written (ADR 0059)
     * @param missingValues What a blank, or a placeholder without the value its field requires, becomes:
     *   a marker in a preview, a refusal in a document
     */
    fun renderPdf(
        templateModel: TemplateDocument,
        data: Map<String, Any?>,
        outputStream: OutputStream,
        resolvedTheme: ResolvedTheme,
        metadata: PdfMetadata = PdfMetadata(),
        pdfaCompliant: Boolean = false,
        assetResolver: AssetResolver? = null,
        fontFamilyResolver: FontFamilyResolver? = null,
        renderingDefaults: RenderingDefaults = RenderingDefaults.CURRENT,
        culture: RenderCulture = RenderCulture.DEFAULT,
        watermarkText: String? = null,
        purpose: RenderPurpose = RenderPurpose.GENERATION,
        contract: ResolvedContract? = null,
        missingValues: MissingValues = MissingValues.REFUSE,
    ) {
        templateDocumentValidator.validateTemplateGraphForRendering(templateModel)

        pdfRenderer.render(
            document = templateModel,
            data = data,
            outputStream = outputStream,
            resolvedTheme = resolvedTheme,
            metadata = metadata,
            pdfaCompliant = pdfaCompliant,
            assetResolver = assetResolver,
            fontFamilyResolver = fontFamilyResolver,
            renderingDefaults = renderingDefaults,
            renderMode = RenderMode.PREVIEW,
            culture = culture,
            clock = EpistolaClock.current(),
            watermarkText = watermarkText,
            limits = renderLimits.forPurpose(purpose),
            placeholders = PlaceholderFieldsOf.of(contract),
            missingValues = missingValues,
        )
    }

    /**
     * The theme cascade [renderPdf] applies when it is given none: the template model's own theme,
     * then the template's, then the tenant's default. Reads the themes as version [template] of the
     * template's catalog uses them, so a caller can resolve it in a short read and render later.
     */
    fun resolveTheme(
        template: ContentVersion,
        templateModel: TemplateDocument,
        templateDefaultThemeId: ThemeKey?,
        catalogDefaultThemeId: ThemeKey?,
        templateThemeCatalog: CatalogId?,
        catalogDefaultThemeCatalog: CatalogId?,
        dependencies: DraftDependencyView? = null,
    ): ResolvedTheme = themeStyleResolver.resolveStyles(
        template,
        templateDefaultThemeId,
        catalogDefaultThemeId,
        templateModel,
        templateThemeCatalog = templateThemeCatalog,
        catalogDefaultThemeCatalog = catalogDefaultThemeCatalog,
        dependencies = dependencies,
    ).let { resolvedStyles ->
        ResolvedTheme(
            documentStyles = resolvedStyles.documentStyles,
            pageSettings = resolvedStyles.pageSettings,
            blockStylePresets = resolvedStyles.blockStylePresets.mapValues { (_, preset) -> preset.styles },
            spacingUnit = resolvedStyles.spacingUnit,
            defaultBlockStyles = resolvedStyles.defaultBlockStyles,
        )
    }

    /**
     * Renders a PDF using a pre-resolved theme snapshot (for published versions).
     * Bypasses live theme resolution entirely for deterministic output.
     *
     * @param templateModel The template document
     * @param data The data context for expression evaluation
     * @param outputStream The output stream to write the PDF to
     * @param themeSnapshot The frozen theme snapshot from publish time
     * @param renderingDefaults The versioned rendering defaults from publish time
     */
    fun renderPdfWithSnapshot(
        templateModel: TemplateDocument,
        data: Map<String, Any?>,
        outputStream: OutputStream,
        themeSnapshot: ResolvedThemeSnapshot,
        renderingDefaults: RenderingDefaults,
        metadata: PdfMetadata = PdfMetadata(),
        pdfaCompliant: Boolean = false,
        assetResolver: AssetResolver? = null,
        fontFamilyResolver: FontFamilyResolver? = null,
        culture: RenderCulture = RenderCulture.DEFAULT,
        watermarkText: String? = null,
        purpose: RenderPurpose = RenderPurpose.GENERATION,
    ) {
        templateDocumentValidator.validateTemplateGraphForRendering(templateModel)

        pdfRenderer.render(
            document = templateModel,
            data = data,
            outputStream = outputStream,
            resolvedTheme = ResolvedTheme(
                documentStyles = themeSnapshot.documentStyles,
                pageSettings = themeSnapshot.pageSettings,
                blockStylePresets = themeSnapshot.blockStylePresets,
                spacingUnit = themeSnapshot.spacingUnit,
                defaultBlockStyles = themeSnapshot.defaultBlockStyles,
            ),
            metadata = metadata,
            pdfaCompliant = pdfaCompliant,
            assetResolver = assetResolver,
            fontFamilyResolver = fontFamilyResolver,
            renderingDefaults = renderingDefaults,
            culture = culture,
            clock = EpistolaClock.current(),
            watermarkText = watermarkText,
            limits = renderLimits.forPurpose(purpose),
        )
    }

    /**
     * Renders a PDF from a catalog release's inputs ([ReleaseRenderInputs]).
     *
     * Everything that varies between renders of the same release is in the inputs, read from the
     * release and the releases it pinned: the model, the resolved theme, the rendering defaults the
     * release was cut against, PDF/A, and the font and image resolvers bound to that release. Only
     * [data], [culture] and the PDF metadata come from the request. [missingValues]: a marker for a
     * preview, a refusal for a document (ADR 0059).
     */
    fun renderPdfFromRelease(
        inputs: ReleaseRenderInputs,
        data: Map<String, Any?>,
        outputStream: OutputStream,
        metadata: PdfMetadata,
        culture: RenderCulture,
        watermarkText: String? = null,
        purpose: RenderPurpose = RenderPurpose.GENERATION,
        missingValues: MissingValues = MissingValues.REFUSE,
    ) {
        templateDocumentValidator.validateTemplateGraphForRendering(inputs.templateModel)

        pdfRenderer.render(
            document = inputs.templateModel,
            data = data,
            outputStream = outputStream,
            resolvedTheme = inputs.resolvedTheme,
            metadata = metadata.copy(engineVersion = inputs.renderingDefaults.engineVersionString()),
            pdfaCompliant = inputs.pdfaEnabled,
            assetResolver = inputs.assetResolver,
            fontFamilyResolver = inputs.fontFamilyResolver,
            renderingDefaults = inputs.renderingDefaults,
            culture = culture,
            clock = EpistolaClock.current(),
            watermarkText = watermarkText,
            limits = renderLimits.forPurpose(purpose),
            placeholders = PlaceholderFieldsOf.of(inputs.dataModel),
            missingValues = missingValues,
        )
    }

    /**
     * Renders a PDF without theme resolution.
     * Use this for previews where theme lookup is not needed or tenant context is unavailable.
     *
     * @param templateModel The template document
     * @param data The data context for expression evaluation
     * @param outputStream The output stream to write the PDF to
     */
    fun renderPdfWithoutTheme(
        templateModel: TemplateDocument,
        data: Map<String, Any?>,
        outputStream: OutputStream,
        metadata: PdfMetadata = PdfMetadata(),
    ) {
        templateDocumentValidator.validateTemplateGraphForRendering(templateModel)
        pdfRenderer.render(document = templateModel, data = data, outputStream = outputStream, metadata = metadata, clock = EpistolaClock.current(), limits = renderLimits.forPurpose(RenderPurpose.GENERATION))
    }

    /**
     * Converts a Map representation of a template document to a TemplateDocument instance.
     * Use this when receiving template document from the editor as JSON.
     *
     * @param templateModelMap The template document as a Map
     * @return The converted TemplateDocument
     */
    fun convertTemplateModel(templateModelMap: Map<String, Any?>): TemplateDocument = objectMapper.convertValue(templateModelMap, TemplateDocument::class.java)

    /**
     * Validates data against the template's schema without generating a PDF.
     * Use this before streaming to catch validation errors early.
     *
     * @param tenantId The tenant ID
     * @param templateId The template ID
     * @param data The data context to validate
     * @return Validation result with any errors found
     */
    fun validatePreviewData(
        catalog: CatalogId,
        templateId: TemplateKey,
        data: Map<String, Any?>,
    ): PreviewValidationResult {
        // The template's data contract in its catalog's next version: preview renders the working copy.
        val contract = app.epistola.suite.templates.contracts.queries.ResolveDataContract(
            templateId = app.epistola.suite.common.ids.TemplateId(
                templateId,
                catalog,
            ),
            catalogVersion = null,
        ).query()?.contract

        if (contract == null) {
            return PreviewValidationResult(valid = true) // No schema means no validation
        }

        val dataNode = objectMapper.valueToTree<ObjectNode>(data)
        val errors = schemaValidator.validate(contract.schema, dataNode)

        return PreviewValidationResult(
            valid = errors.isEmpty(),
            errors = errors,
        )
    }
}

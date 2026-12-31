// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.documents.preview.PreviewDataHandling
import app.epistola.suite.documents.preview.PreviewDataMarker
import app.epistola.suite.generation.DocumentPreviewRenderer
import app.epistola.suite.i18n.TenantLocaleResolver
import app.epistola.suite.mediator.Mediator
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.contracts.queries.ResolveDataContract
import app.epistola.suite.templates.queries.GetDocumentTemplate
import app.epistola.suite.templates.queries.variants.GetVariant
import app.epistola.suite.templates.queries.variants.GetVariantContent
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.templates.validation.TemplateDocumentValidator
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.texts.StandardTexts
import app.epistola.template.model.TemplateDocument
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.node.ObjectNode

/**
 * Preview a variant's working model, or a live model from the editor instead.
 *
 * @property tenantId Tenant that owns the template
 * @property templateId Template to preview
 * @property variantId Variant to preview
 * @property data JSON data to populate the template
 * @property templateModel Optional live template model override; null renders the variant's working model
 */
data class PreviewVariant(
    val catalog: CatalogId,
    val templateId: TemplateKey,
    val variantId: VariantKey,
    val data: ObjectNode,
    val templateModel: TemplateDocument? = null,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
    /** Rendered for a [PreviewDocument], which is the preview itself: counted once, as that (generation statistics). */
    val partOfPreviewDocument: Boolean = false,
    /** What to do with missing, invalid and used data; by default refuse faults and mark nothing. */
    val dataHandling: PreviewDataHandling = PreviewDataHandling(),
) : CatalogReleaseScoped,
    Query<ByteArray>,
    RequiresPermission {
    val tenantId: TenantKey get() = catalog.tenantKey
    val catalogKey: CatalogKey get() = catalog.key

    // Previewing content is reviewing it: the caller brings the data and nothing is stored, so whoever
    // may view the template may preview it. Generating documents is a separate duty. A live model is
    // the caller's own content, expressions and all, run inside the suite: that is editing the
    // template, so it needs permission to edit it.
    override val permission get() = if (templateModel != null) Permission.TEMPLATE_EDIT else Permission.TEMPLATE_VIEW
    override val tenantKey get() = tenantId
}

@Component
class PreviewVariantHandler(
    private val jdbi: Jdbi,
    private val mediator: Mediator,
    private val schemaValidator: JsonSchemaValidator,
    private val renderer: DocumentPreviewRenderer,
    private val localeResolver: TenantLocaleResolver,
    private val templateDocumentValidator: TemplateDocumentValidator,
    private val standardTexts: StandardTexts,
    private val dataMarker: PreviewDataMarker,
) : QueryHandler<PreviewVariant, ByteArray> {

    override fun handle(query: PreviewVariant): ByteArray {
        val catalogId = query.catalog
        val templateId = TemplateId(query.templateId, catalogId)
        val variantId = app.epistola.suite.common.ids.VariantId(query.variantId, templateId)
        val at = jdbi.withHandle<ContentVersion, Exception> { it.versionOf(catalogId, query) }

        // 1. The live model from the editor, else the variant's working model
        val templateModel = query.templateModel
            ?: mediator.query(GetVariantContent(variantId, catalogVersion = query.catalogVersion))
            ?: throw IllegalStateException("Variant ${query.variantId} not found")
        if (query.templateModel != null) {
            templateDocumentValidator.validateTemplate(templateModel)
        }

        // 2. Fetch template and tenant for theme resolution
        val template = mediator.query(GetDocumentTemplate(templateId, catalogVersion = query.catalogVersion))
            ?: throw IllegalStateException("Template ${query.templateId} not found")
        val tenant = mediator.query(GetTenant(id = query.tenantId))
            ?: throw IllegalStateException("Tenant ${query.tenantId} not found")

        // 3. Validate data against the template's data contract as it is now
        val contract = mediator.query(ResolveDataContract(templateId, catalogVersion = query.catalogVersion))?.contract
        // A field the caller omitted falls back to its schema `default`, applied
        // before validation and rendering so a preview matches actual generation.
        val effectiveData = if (contract != null) schemaValidator.applyDefaults(contract.fields, query.data) else query.data
        val marking = query.dataHandling.takeUnless { it.marksNothing }?.let { dataMarker.marking(contract, effectiveData, templateModel, it) }
        if (contract != null && marking == null) {
            val errors = schemaValidator.validate(contract.schema, effectiveData)
            if (errors.isNotEmpty()) {
                val errorMessages = errors.joinToString("; ") { "${it.path}: ${it.message}" }
                throw IllegalArgumentException("Data validation failed: $errorMessages")
            }
        }

        // 4. Resolve the effective formatting culture via variant attribute → tenant default → app default
        val attributes = mediator.query(GetVariant(variantId, catalogVersion = query.catalogVersion))?.attributes ?: emptyMap()
        val culture = localeResolver.resolveCulture(tenant, attributes)

        // 5. Each standard text filled in, with what is missing shown as its label (ADR 0059)
        val version = query.catalogVersion ?: CatalogReleaseRef(catalogId, DraftRef.Next)
        val filled = standardTexts.fill(templateId, query.variantId, version, effectiveData).data

        // 6. Render — always live theme cascade for drafts (no snapshot)
        return renderer.render(
            at = at,
            templateModel = templateModel,
            template = template,
            tenant = tenant,
            data = filled,
            culture = culture,
            dataMarking = marking,
        )
    }
}

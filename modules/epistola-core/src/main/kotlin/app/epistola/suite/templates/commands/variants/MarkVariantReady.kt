// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.commands.variants

import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.ready.ReadyMarks
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.catalog.requireCatalogEditable
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.documents.TemplateVariantNotFoundException
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.stencils.StencilFitCheck
import app.epistola.suite.templates.TemplateModels
import app.epistola.suite.templates.TemplateStore
import app.epistola.suite.templates.model.TemplateDocument
import app.epistola.suite.templates.templateIn
import app.epistola.suite.templates.validation.TemplateDocumentValidator
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * Records that the variant's current content, with the template's shared fields and data contract,
 * is reviewed and may be released (contract `markVariantReady`). Refused when the model could not
 * be released: when it is not publishable, or a stencil instance in it does not fit its stencil.
 * Marking content that is already ready changes nothing; the next edit makes the mark stale.
 */
data class MarkVariantReady(
    val variantId: VariantId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : CatalogReleaseScoped,
    Command<Unit>,
    RequiresPermission {
    override val permission = Permission.TEMPLATE_EDIT
    override val tenantKey: TenantKey get() = variantId.tenantKey
}

@Component
class MarkVariantReadyHandler(
    private val jdbi: Jdbi,
    private val readyMarks: ReadyMarks,
    private val validator: TemplateDocumentValidator,
    private val stencilFit: StencilFitCheck,
    private val contracts: app.epistola.suite.datatypes.DataContractResolver,
    private val objectMapper: ObjectMapper,
) : CommandHandler<MarkVariantReady, Unit> {
    override fun handle(command: MarkVariantReady) {
        val variant = command.variantId
        requireCatalogEditable(variant.catalogId)
        jdbi.useTransaction<Exception> { handle ->
            val at = handle.versionOf(variant.catalogId, command)
            // Locked, so what is marked is what was checked.
            app.epistola.suite.catalog.revisions.DraftResources.lockRevision(handle, at, TemplateStore.TEMPLATE, variant.templateKey.value)
                ?: throw TemplateVariantNotFoundException(variant.tenantKey, variant.templateKey, variant.key)
            val row = handle.createQuery(
                """
                SELECT tv.template_resource_id, tv.template_model::text AS template_model, dt.data_model::text AS data_model
                FROM version_template_variants tv
                JOIN version_templates dt ON dt.tenant_key = tv.tenant_key AND dt.version_id = tv.version_id AND dt.resource_id = tv.template_resource_id
                WHERE tv.tenant_key = :t AND tv.id = :v AND tv.version_id = :version AND tv.template_resource_id = ${templateIn("t", "c", "k", "version")}
                """,
            )
                .bind("t", variant.tenantKey)
                .bindCatalog("c", variant.catalogId)
                .bindVersion("version", at.versionId)
                .bind("k", variant.templateKey)
                .bind("v", variant.key)
                .map { rs, _ -> Triple(rs.getObject("template_resource_id", UUID::class.java), rs.getString("template_model"), rs.getString("data_model")) }
                .findOne()
                .orElseThrow { TemplateVariantNotFoundException(variant.tenantKey, variant.templateKey, variant.key) }
            val model = TemplateModels.read(row.second, variant.catalogKey.value, objectMapper)
            validator.validateTemplatePublishable(model)
            val fields = row.third?.let { contracts.fields(handle, at, objectMapper.readValue(it, tools.jackson.databind.node.ObjectNode::class.java)) }
            stencilFit.requireInstancesFit(at, model, "Cannot mark variant '${variant.key.value}' ready", fields)
            readyMarks.mark(handle, at, row.first, variant.key.value)
        }
    }
}

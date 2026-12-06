// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp.tools

import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.queries.GetCatalogResourceChanges
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.datatypes.commands.MarkDataTypeReady
import app.epistola.suite.mcp.dto.CatalogChangesInfo
import app.epistola.suite.mcp.support.CATALOG_VERSION_DESCRIPTION
import app.epistola.suite.mcp.support.McpPermission
import app.epistola.suite.mcp.support.catalogVersionRef
import app.epistola.suite.mcp.support.mcpCatalog
import app.epistola.suite.mcp.support.mcpOperation
import app.epistola.suite.mcp.support.mcpTenantId
import app.epistola.suite.mcp.support.mcpTenantKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.stencils.commands.MarkStencilReady
import app.epistola.suite.templates.commands.MarkTemplateReady
import app.epistola.suite.templates.commands.variants.MarkVariantReady
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.stereotype.Component

/**
 * Ready marks (contract ADR 0002): a catalog release contains only content someone marked ready, and
 * an edit makes a mark stale. Releasing is `release_next_version` (CatalogReleaseMcpTools). Each tool dispatches the command
 * the UI and REST API use, so the same checks apply, including that every stencil instance fits.
 */
@Component
class ReadyMcpTools {

    @McpTool(
        name = "get_catalog_changes",
        description = "List what the next release of a catalog that can be changed here would contain that its last one did not: " +
            "every resource with its state (`NEW`, `MODIFIED`, `RELEASED`, `REMOVED`) and whether it " +
            "is marked ready; `mergedForReview` marks merged content a merge wrote that nobody has marked ready since, " +
            "to review with the user. `settings` lists what changed beside the resources, which is content of the release too: " +
            "a dependency added, removed or locked to another release (`catalogDependency/<alias>`), the default theme, " +
            "the presets, the license (`catalog/<key>`); these need no ready mark. " +
            "`releasable` is false while a changed resource is not ready.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true),
    )
    @McpPermission(Permission.CATALOG_VIEW)
    fun getCatalogChanges(
        @McpToolParam(description = "Catalog key of a catalog that can be changed here (`editable` in `list_catalogs`).")
        catalogId: String,
        @McpToolParam(description = CATALOG_VERSION_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): CatalogChangesInfo = mcpOperation(this::getCatalogChanges) {
        changes(catalogId, catalogVersion)
    }

    /**
     * What is not released yet in the catalog's draft. The mark-ready tools answer with it, as part of
     * their own operation: calling the `get_catalog_changes` tool would ask its permission of them.
     */
    private fun changes(catalogId: String, catalogVersion: String?): CatalogChangesInfo = CatalogChangesInfo.from(GetCatalogResourceChanges(mcpCatalog(catalogId), catalogVersion = catalogVersionRef(catalogId, catalogVersion)).query())

    @McpTool(
        name = "mark_variant_ready",
        description = "Record that a template variant's current content, with its template's data contract, is " +
            "reviewed and may be released. Refused while the model cannot be released, for instance while a " +
            "stencil instance does not fit its stencil (`list_stencil_usages` shows which). " +
            "Requires the TEMPLATE_EDIT permission.",
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true),
    )
    @McpPermission(Permission.TEMPLATE_EDIT)
    fun markVariantReady(
        @McpToolParam(description = "Catalog key.")
        catalogId: String,
        @McpToolParam(description = "Template key.")
        templateId: String,
        @McpToolParam(description = "Variant key.")
        variantId: String,
        @McpToolParam(description = CATALOG_VERSION_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): CatalogChangesInfo {
        mcpOperation(this::markVariantReady) {
            MarkVariantReady(VariantId(VariantKey.of(variantId), templateId(catalogId, templateId)), catalogVersion = catalogVersionRef(catalogId, catalogVersion)).execute()
            return changes(catalogId, catalogVersion)
        }
    }

    @McpTool(
        name = "mark_template_ready",
        description = "Mark every variant of a template ready, with its data contract, in one action. " +
            "Requires the TEMPLATE_EDIT permission.",
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true),
    )
    @McpPermission(Permission.TEMPLATE_EDIT)
    fun markTemplateReady(
        @McpToolParam(description = "Catalog key.")
        catalogId: String,
        @McpToolParam(description = "Template key.")
        templateId: String,
        @McpToolParam(description = CATALOG_VERSION_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): CatalogChangesInfo {
        mcpOperation(this::markTemplateReady) {
            MarkTemplateReady(templateId(catalogId, templateId), catalogVersion = catalogVersionRef(catalogId, catalogVersion)).execute()
            return changes(catalogId, catalogVersion)
        }
    }

    @McpTool(
        name = "mark_stencil_ready",
        description = "Record that a stencil's current content is reviewed and may be released. Templates use " +
            "stencils by reference, so they see the stencil as it is; releasing checks that every instance fits. " +
            "Requires the STENCIL_EDIT permission.",
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true),
    )
    @McpPermission(Permission.STENCIL_EDIT)
    fun markStencilReady(
        @McpToolParam(description = "Catalog key.")
        catalogId: String,
        @McpToolParam(description = "Stencil key.")
        stencilId: String,
        @McpToolParam(description = CATALOG_VERSION_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): CatalogChangesInfo {
        mcpOperation(this::markStencilReady) {
            MarkStencilReady(StencilId(StencilKey.of(stencilId), mcpCatalog(catalogId)), catalogVersion = catalogVersionRef(catalogId, catalogVersion)).execute()
            return changes(catalogId, catalogVersion)
        }
    }

    @McpTool(
        name = "mark_data_type_ready",
        description = "Record that a data type's current content is reviewed and may be released. What includes " +
            "it uses it by reference, so it sees the data type as it is. Requires the REFERENCE_EDIT permission.",
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true),
    )
    @McpPermission(Permission.REFERENCE_EDIT)
    fun markDataTypeReady(
        @McpToolParam(description = "Catalog key.")
        catalogId: String,
        @McpToolParam(description = "Data type key.")
        dataTypeId: String,
        @McpToolParam(description = CATALOG_VERSION_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): CatalogChangesInfo {
        mcpOperation(this::markDataTypeReady) {
            MarkDataTypeReady(DataTypeId(DataTypeKey.of(dataTypeId), mcpCatalog(catalogId)), catalogVersion = catalogVersionRef(catalogId, catalogVersion)).execute()
            return changes(catalogId, catalogVersion)
        }
    }

    @McpTool(
        name = "mark_catalog_ready",
        description = "Mark every new or modified resource of a catalog that can be changed here ready in one action, and return " +
            "the changes that remain. Stops at the first resource that cannot be marked. " +
            "Requires the TEMPLATE_EDIT permission.",
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true),
    )
    @McpPermission(Permission.TEMPLATE_EDIT)
    fun markCatalogReady(
        @McpToolParam(description = "Catalog key of a catalog that can be changed here (`editable` in `list_catalogs`).")
        catalogId: String,
        @McpToolParam(description = CATALOG_VERSION_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): CatalogChangesInfo = mcpOperation(this::markCatalogReady) {
        CatalogChangesInfo.from(MarkCatalogReady(mcpCatalog(catalogId), catalogVersion = catalogVersionRef(catalogId, catalogVersion)).execute())
    }

    private fun templateId(catalogId: String, templateId: String) = TemplateId(TemplateKey.of(templateId), mcpCatalog(catalogId))
}

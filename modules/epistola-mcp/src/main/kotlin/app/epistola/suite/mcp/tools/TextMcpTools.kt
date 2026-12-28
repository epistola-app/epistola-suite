// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp.tools

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.suite.common.PageRequest
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.queries.ResolveFeatureToggles
import app.epistola.suite.mcp.dto.TextInfo
import app.epistola.suite.mcp.support.CATALOG_VERSION_DESCRIPTION
import app.epistola.suite.mcp.support.CATALOG_VERSION_READ_DESCRIPTION
import app.epistola.suite.mcp.support.EXPECTED_REVISION_DESCRIPTION
import app.epistola.suite.mcp.support.McpPermission
import app.epistola.suite.mcp.support.catalogVersionReadRef
import app.epistola.suite.mcp.support.catalogVersionRef
import app.epistola.suite.mcp.support.mcpCatalog
import app.epistola.suite.mcp.support.mcpOperation
import app.epistola.suite.mcp.support.mcpTenantKey
import app.epistola.suite.mcp.support.notFound
import app.epistola.suite.mcp.support.parseArgument
import app.epistola.suite.mcp.support.parseOptionalArgument
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.texts.commands.CreateText
import app.epistola.suite.texts.commands.UpdateText
import app.epistola.suite.texts.queries.GetText
import app.epistola.suite.texts.queries.ListTextsPage
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.stereotype.Component
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ArrayNode

/**
 * Standard texts over MCP (ADR 0059, docs/standard-texts.md, alpha, behind the standard-texts
 * feature): rich text with placeholders, written against a data type with wording per language, that
 * a template's richtext-block-v2 field offers from the sources of its `x-epistola-texts`, by key or
 * tag. The data contract tools write that keyword; these write the texts.
 */
@Component
class TextMcpTools(
    private val objectMapper: ObjectMapper,
) {

    @McpTool(
        name = "list_texts",
        description = "List the standard texts of a catalog (alpha): rich text with placeholders, written " +
            "against a data type with wording per language, that a template's rich-text field offers. 100 per page.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true),
    )
    @McpPermission(Permission.REFERENCE_VIEW)
    fun listTexts(
        @McpToolParam(description = "Catalog key.")
        catalogId: String,
        @McpToolParam(description = "Substring match against name or description.", required = false)
        search: String?,
        @McpToolParam(description = "Filter to texts tagged with the given tag.", required = false)
        tag: String?,
        @McpToolParam(description = "1-based page; defaults to 1.", required = false)
        page: Int?,
        @McpToolParam(description = CATALOG_VERSION_READ_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): List<TextInfo> = mcpOperation(this::listTexts) {
        requireStandardTexts()
        ListTextsPage(
            catalog = mcpCatalog(catalogId),
            catalogVersion = catalogVersionReadRef(catalogId, catalogVersion),
            searchTerm = search,
            tag = tag,
            page = PageRequest(limit = PAGE_SIZE, offset = ((page ?: 1).coerceAtLeast(1) - 1) * PAGE_SIZE),
        ).query().items.map(TextInfo::from)
    }

    @McpTool(
        name = "get_text",
        description = "Fetch a standard text (alpha) with its data type and its wording per language, each a " +
            "text-content-v1 document.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true),
    )
    @McpPermission(Permission.REFERENCE_VIEW)
    fun getText(
        @McpToolParam(description = "Catalog key the text belongs to.")
        catalogId: String,
        @McpToolParam(description = "Text key.")
        textId: String,
        @McpToolParam(description = CATALOG_VERSION_READ_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): TextInfo? = mcpOperation(this::getText) {
        requireStandardTexts()
        GetText(textId(catalogId, textId), catalogVersion = catalogVersionReadRef(catalogId, catalogVersion)).query()?.let(TextInfo::from)
    }

    @McpTool(
        name = "create_text",
        description = "Create a standard text (alpha) in a catalog that can be changed here, written against a " +
            "data type, with its wording per language. Each expression is JSONata over one object of the data type " +
            "and must parse. A template offers it from a rich-text field whose `x-epistola-texts` has a source for its " +
            "catalog that lists its key, names one of its tags, or names neither, when the template's contract has a " +
            "field of the same data type. " +
            "Requires the REFERENCE_EDIT permission.",
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = false),
    )
    @McpPermission(Permission.REFERENCE_EDIT)
    fun createText(
        @McpToolParam(description = "Catalog key to create the text in. Must be a catalog that can be changed here (`editable` in `list_catalogs`).")
        catalogId: String,
        @McpToolParam(description = "Key for the new text: lowercase letters, digits and hyphens, e.g. `objection-granted`.")
        textId: String,
        @McpToolParam(description = "Display name.")
        name: String,
        @McpToolParam(description = ALTERNATIVES_DESCRIPTION)
        alternatives: String,
        @McpToolParam(description = DATA_TYPE_DESCRIPTION, required = false)
        dataType: String?,
        @McpToolParam(description = "Optional description.", required = false)
        description: String?,
        @McpToolParam(description = "Tags a source of a template's field may offer it by.", required = false)
        tags: List<String>?,
        @McpToolParam(description = CATALOG_VERSION_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): TextInfo = mcpOperation(this::createText) {
        requireStandardTexts()
        TextInfo.from(
            CreateText(
                id = textId(catalogId, textId),
                name = name,
                description = description?.takeIf { it.isNotBlank() },
                tags = tags.orEmpty(),
                dataType = dataType?.takeIf { it.isNotBlank() },
                alternatives = alternativesOf(objectMapper.parseArgument("alternatives", alternatives, ArrayNode::class.java)),
                catalogVersion = catalogVersionRef(catalogId, catalogVersion),
            ).execute(),
        )
    }

    @McpTool(
        name = "update_text",
        description = "Update a standard text (alpha). Omitted arguments are left unchanged; given `tags` or " +
            "`alternatives` replace all of them. Requires the REFERENCE_EDIT permission.",
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true),
    )
    @McpPermission(Permission.REFERENCE_EDIT)
    fun updateText(
        @McpToolParam(description = "Catalog key the text belongs to.")
        catalogId: String,
        @McpToolParam(description = "Text key.")
        textId: String,
        @McpToolParam(description = "New display name.", required = false)
        name: String?,
        @McpToolParam(description = "New description; an empty string removes it.", required = false)
        description: String?,
        @McpToolParam(description = "Tags; replaces all current tags.", required = false)
        tags: List<String>?,
        @McpToolParam(description = DATA_TYPE_DESCRIPTION + " An empty string removes it.", required = false)
        dataType: String?,
        @McpToolParam(description = ALTERNATIVES_DESCRIPTION + " Replaces all current alternatives.", required = false)
        alternatives: String?,
        @McpToolParam(description = CATALOG_VERSION_DESCRIPTION, required = false)
        catalogVersion: String? = null,
        @McpToolParam(description = EXPECTED_REVISION_DESCRIPTION, required = false)
        expectedRevision: Long? = null,
    ): TextInfo = mcpOperation(this::updateText) {
        requireStandardTexts()
        val id = textId(catalogId, textId)
        val version = catalogVersionRef(catalogId, catalogVersion)
        val current = GetText(id, catalogVersion = version).query() ?: throw notFound("Text", catalogId, textId)
        UpdateText(
            id = id,
            name = name?.takeIf { it.isNotBlank() } ?: current.name,
            description = if (description == null) current.description else description.ifBlank { null },
            tags = tags ?: current.resource.tags,
            dataType = if (dataType == null) current.dataType else dataType.ifBlank { null },
            alternatives = objectMapper.parseOptionalArgument("alternatives", alternatives, ArrayNode::class.java)?.let(::alternativesOf) ?: current.alternatives,
            catalogVersion = version,
            expectedRevision = expectedRevision,
        ).execute()?.let(TextInfo::from) ?: throw notFound("Text", catalogId, textId)
    }

    /** Standard texts are alpha: their tools work only while the feature is on for the tenant. */
    private fun requireStandardTexts() {
        if (ResolveFeatureToggles(mcpTenantKey()).query()[KnownFeatures.STANDARD_TEXTS] != true) {
            throw ValidationException("feature", "Standard texts are off for this tenant", ValidationCode.STANDARD_TEXTS_UNAVAILABLE)
        }
    }

    private fun textId(catalogId: String, textId: String) = TextId(TextKey.of(textId), mcpCatalog(catalogId))

    private fun alternativesOf(node: ArrayNode): List<TextAlternative> = objectMapper.convertValue(node, ALTERNATIVES)

    private companion object {
        const val PAGE_SIZE = 100
        const val DATA_TYPE_DESCRIPTION = "The data type its values and expressions are read from, as a reference: " +
            "`epistola:dataType/case`, or `epistola:dataType/{alias}/case` for one of a declared catalog. " +
            "Without one a text has only blanks."
        const val ALTERNATIVES_DESCRIPTION = "Its wording per language, a JSON array string of " +
            "`{\"language\": \"nl\", \"content\": {...}}`, one per BCP 47 language (offered in letters whose " +
            "language is that or starts with it, `nl` fits `nl-NL`). Each content is a text-content-v1 document: " +
            "`{\"type\": \"doc\", \"content\": [{\"type\": \"paragraph\", \"content\": [{\"type\": \"text\", \"text\": \"Dear \"}, " +
            "{\"type\": \"field\", \"attrs\": {\"id\": \"name\", \"expression\": \"applicant.name\", \"label\": \"Applicant\"}}]}]}`. " +
            "Each placeholder is a `field` node with an `id` unique in its content and a `label`: computed, with an " +
            "`expression` in JSONata over the data type (a field's name is the simplest), optional `format` " +
            "(`{\"type\": \"date\", \"pattern\": \"d MMMM yyyy\"}`; types date, date-time, number, boolean, " +
            "uppercase, lowercase, capitalized; a pattern for dates and numbers) and `optional: true` when it may give " +
            "nothing; or a blank (`label` only), which the person replaces with words."
        val ALTERNATIVES = object : TypeReference<List<TextAlternative>>() {}
    }
}

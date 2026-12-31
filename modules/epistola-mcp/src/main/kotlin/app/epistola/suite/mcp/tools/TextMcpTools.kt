// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp.tools

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextPlaceholder
import app.epistola.catalog.protocol.TextRole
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
import tools.jackson.databind.node.ObjectNode

/**
 * Standard texts over MCP (ADR 0059, docs/standard-texts.md, alpha, behind the standard-texts
 * feature): rich text with placeholders, whose values are read from the objects its roles name, with
 * wording per language and attributes, that a template's richtext-block-v2 field offers from the
 * sources of its `x-epistola-texts`, by key or tag, binding each role to its own data. The data
 * contract tools write that keyword; these write the texts.
 */
@Component
class TextMcpTools(
    private val objectMapper: ObjectMapper,
) {

    @McpTool(
        name = "list_texts",
        description = "List the standard texts of a catalog (alpha): rich text with placeholders, read from " +
            "the objects its roles name, with wording per language, that a template's rich-text field offers. 100 per page.",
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
        description = "Fetch a standard text (alpha) with its roles, its placeholders and its wording per " +
            "language and attributes, each a text-content-v1 document.",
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
        description = "Create a standard text (alpha) in a catalog that can be changed here, with its roles, " +
            "its placeholders and its wording per language. Each placeholder's expression is JSONata over the data " +
            "type of its role and must parse. A template offers it from a rich-text field whose `x-epistola-texts` has " +
            "a source for its catalog that lists its key, names one of its tags, or names neither; that field's " +
            "`roles` bind each role to an expression over the template's data. A role the field does not bind leaves " +
            "its placeholders as blanks. Requires the REFERENCE_EDIT permission.",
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
        @McpToolParam(description = ROLES_DESCRIPTION, required = false)
        roles: String?,
        @McpToolParam(description = PLACEHOLDERS_DESCRIPTION, required = false)
        placeholders: String?,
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
                roles = objectMapper.parseOptionalArgument("roles", roles, ObjectNode::class.java)?.let(::rolesOf).orEmpty(),
                placeholders = objectMapper.parseOptionalArgument("placeholders", placeholders, ArrayNode::class.java)?.let(::placeholdersOf).orEmpty(),
                alternatives = alternativesOf(objectMapper.parseArgument("alternatives", alternatives, ArrayNode::class.java)),
                catalogVersion = catalogVersionRef(catalogId, catalogVersion),
            ).execute(),
        )
    }

    @McpTool(
        name = "update_text",
        description = "Update a standard text (alpha). Omitted arguments are left unchanged; given `tags`, " +
            "`roles`, `placeholders` or `alternatives` replace all of them. Requires the REFERENCE_EDIT permission.",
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
        @McpToolParam(description = ROLES_DESCRIPTION + " Replaces all current roles.", required = false)
        roles: String?,
        @McpToolParam(description = PLACEHOLDERS_DESCRIPTION + " Replaces all current placeholders.", required = false)
        placeholders: String?,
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
            roles = objectMapper.parseOptionalArgument("roles", roles, ObjectNode::class.java)?.let(::rolesOf) ?: current.roles,
            placeholders = objectMapper.parseOptionalArgument("placeholders", placeholders, ArrayNode::class.java)?.let(::placeholdersOf) ?: current.placeholders,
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

    private fun rolesOf(node: ObjectNode): Map<String, TextRole> = objectMapper.convertValue(node, ROLES)

    private fun placeholdersOf(node: ArrayNode): List<TextPlaceholder> = objectMapper.convertValue(node, PLACEHOLDERS)

    private companion object {
        const val PAGE_SIZE = 100
        const val ROLES_DESCRIPTION = "The objects its values are read from, a JSON object string by role name " +
            "(lowercase letters, digits and hyphens): `{\"case\": {\"label\": \"The case\", \"type\": " +
            "{\"\$ref\": \"epistola:dataType/objection-case\"}}}`; `epistola:dataType/{alias}/case` names one of a " +
            "declared catalog. At most 20. Without roles a text has only blanks."
        const val PLACEHOLDERS_DESCRIPTION = "Its placeholders, a JSON array string. A value names its `role` and " +
            "an `expression` in JSONata over that role's data type (a field's name is the simplest): " +
            "`{\"id\": \"name\", \"label\": \"Applicant\", \"role\": \"case\", \"expression\": \"applicant.name\"}`, " +
            "with optional `format` (`{\"type\": \"date\", \"pattern\": \"d MMMM yyyy\"}`; types date, date-time, " +
            "number, boolean, uppercase, lowercase, capitalized; a pattern for dates and numbers) and `optional: true` " +
            "when it may give nothing. A blank has `id` and `label` only, and the person replaces it with words."
        const val ALTERNATIVES_DESCRIPTION = "Its wording, a JSON array string of `{\"attributes\": " +
            "{\"system.locale\": \"nl\"}, \"content\": {...}}`. `system.locale` is a BCP 47 language and required " +
            "(offered in letters whose language is that or starts with it, `nl` fits `nl-NL`); other attributes narrow " +
            "it to variants that have them, the alternative with the most matching attributes winning. Each content is a " +
            "text-content-v1 document: `{\"type\": \"doc\", \"content\": [{\"type\": \"paragraph\", \"content\": " +
            "[{\"type\": \"text\", \"text\": \"Dear \"}, {\"type\": \"field\", \"attrs\": {\"id\": \"name\"}}]}]}`, " +
            "each `field` node naming one of its placeholders by `id`."
        val ALTERNATIVES = object : TypeReference<List<TextAlternative>>() {}
        val ROLES = object : TypeReference<Map<String, TextRole>>() {}
        val PLACEHOLDERS = object : TypeReference<List<TextPlaceholder>>() {}
    }
}

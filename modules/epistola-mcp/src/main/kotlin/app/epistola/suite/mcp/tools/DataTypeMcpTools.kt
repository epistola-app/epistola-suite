// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp.tools

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.common.PageRequest
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.datatypes.queries.GetDataType
import app.epistola.suite.datatypes.queries.GetDataTypeUsagePage
import app.epistola.suite.datatypes.queries.ListDataTypesPage
import app.epistola.suite.mcp.dto.DataTypeInfo
import app.epistola.suite.mcp.dto.DataTypeUsageInfo
import app.epistola.suite.mcp.support.CATALOG_VERSION_DESCRIPTION
import app.epistola.suite.mcp.support.CATALOG_VERSION_READ_DESCRIPTION
import app.epistola.suite.mcp.support.EXPECTED_REVISION_DESCRIPTION
import app.epistola.suite.mcp.support.McpPermission
import app.epistola.suite.mcp.support.catalogVersionReadRef
import app.epistola.suite.mcp.support.catalogVersionRef
import app.epistola.suite.mcp.support.mcpCatalog
import app.epistola.suite.mcp.support.mcpOperation
import app.epistola.suite.mcp.support.notFound
import app.epistola.suite.mcp.support.parseArgument
import app.epistola.suite.mcp.support.parseOptionalArgument
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.validation.ValidationException
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.stereotype.Component
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode

/**
 * Data types over MCP (contract ADR 0009): reusable JSON Schemas, such as an address, that a
 * template's data contract, a stencil's parameter schema or another data type includes by reference,
 * `{"$ref": "epistola:dataType/address"}`. A change to one reaches everything that includes it,
 * which `list_data_type_usages` shows.
 */
@Component
class DataTypeMcpTools(
    private val objectMapper: ObjectMapper,
) {

    @McpTool(
        name = "list_data_types",
        description = "List the data types of a catalog, by name, with their schemas: reusable JSON Schemas " +
            "(an address, an amount of money) a data contract includes with `{\"\$ref\": \"epistola:dataType/<key>\"}` " +
            "instead of repeating them. Look here before writing a contract. 100 per page.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true),
    )
    @McpPermission(Permission.REFERENCE_VIEW)
    fun listDataTypes(
        @McpToolParam(description = "Catalog key.")
        catalogId: String,
        @McpToolParam(description = "Substring match against name or description.", required = false)
        search: String?,
        @McpToolParam(description = "Filter to data types tagged with the given tag.", required = false)
        tag: String?,
        @McpToolParam(description = "1-based page; defaults to 1.", required = false)
        page: Int?,
        @McpToolParam(description = CATALOG_VERSION_READ_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): List<DataTypeInfo> = mcpOperation(this::listDataTypes) {
        ListDataTypesPage(
            catalog = mcpCatalog(catalogId),
            catalogVersion = catalogVersionReadRef(catalogId, catalogVersion),
            searchTerm = search,
            tag = tag,
            page = PageRequest(limit = PAGE_SIZE, offset = ((page ?: 1).coerceAtLeast(1) - 1) * PAGE_SIZE),
        ).query().items.map(DataTypeInfo::from)
    }

    @McpTool(
        name = "get_data_type",
        description = "Fetch a data type with its JSON Schema and examples, as stored: references to other " +
            "data types are kept.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true),
    )
    @McpPermission(Permission.REFERENCE_VIEW)
    fun getDataType(
        @McpToolParam(description = "Catalog key the data type belongs to.")
        catalogId: String,
        @McpToolParam(description = "Data type key.")
        dataTypeId: String,
        @McpToolParam(description = CATALOG_VERSION_READ_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): DataTypeInfo? = mcpOperation(this::getDataType) {
        GetDataType(dataTypeId(catalogId, dataTypeId), catalogVersion = catalogVersionReadRef(catalogId, catalogVersion)).query()?.let(DataTypeInfo::from)
    }

    @McpTool(
        name = "list_data_type_usages",
        description = "List what includes a data type: templates (their data contract or examples), stencils " +
            "(their parameter schema) and other data types. `narrowed` marks a use whose reference carries " +
            "keywords beside it, such as a `required` list: a change to the data type must still meet them. " +
            "Run it before changing a data type. 100 per page.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true),
    )
    @McpPermission(Permission.REFERENCE_VIEW)
    fun listDataTypeUsages(
        @McpToolParam(description = "Catalog key the data type belongs to.")
        catalogId: String,
        @McpToolParam(description = "Data type key.")
        dataTypeId: String,
        @McpToolParam(description = "1-based page; defaults to 1.", required = false)
        page: Int?,
        @McpToolParam(description = CATALOG_VERSION_READ_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): List<DataTypeUsageInfo> {
        mcpOperation(this::listDataTypeUsages) {
            val id = dataTypeId(catalogId, dataTypeId)
            val version = catalogVersionReadRef(catalogId, catalogVersion)
            if (GetDataType(id, catalogVersion = version).query() == null) throw notFound("Data type", catalogId, dataTypeId)
            return GetDataTypeUsagePage(id, catalogVersion = version, page = PageRequest(limit = PAGE_SIZE, offset = ((page ?: 1).coerceAtLeast(1) - 1) * PAGE_SIZE))
                .query().items.map(DataTypeUsageInfo::from)
        }
    }

    @McpTool(
        name = "create_data_type",
        description = "Create a data type in a catalog that can be changed here: a JSON Schema 2020-12, without " +
            "`\$id`, that may include other data types (`epistola:dataType/<key>`) but no schema on the web, with " +
            "examples it must accept. Its formats are always checked. Requires the REFERENCE_EDIT permission.",
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = false),
    )
    @McpPermission(Permission.REFERENCE_EDIT)
    fun createDataType(
        @McpToolParam(description = "Catalog key to create the data type in. Must be a catalog that can be changed here (`editable` in `list_catalogs`).")
        catalogId: String,
        @McpToolParam(description = "Key for the new data type: lowercase letters, digits and hyphens, e.g. `address`.")
        dataTypeId: String,
        @McpToolParam(description = "Display name.")
        name: String,
        @McpToolParam(description = "The JSON Schema, as a JSON object string. Its root may be any type.")
        schema: String,
        @McpToolParam(description = "Optional description.", required = false)
        description: String?,
        @McpToolParam(description = "Tags to find the data type by.", required = false)
        tags: List<String>?,
        @McpToolParam(description = DATA_EXAMPLES_DESCRIPTION, required = false)
        dataExamples: String?,
        @McpToolParam(description = CATALOG_VERSION_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): DataTypeInfo = mcpOperation(this::createDataType) {
        DataTypeInfo.from(
            CreateDataType(
                id = dataTypeId(catalogId, dataTypeId),
                name = name,
                description = description?.takeIf { it.isNotBlank() },
                tags = tags.orEmpty(),
                schema = schemaOf(objectMapper.parseArgument("schema", schema, ObjectNode::class.java)),
                dataExamples = objectMapper.parseOptionalArgument("dataExamples", dataExamples, ArrayNode::class.java)?.let(::examplesOf).orEmpty(),
                catalogVersion = catalogVersionRef(catalogId, catalogVersion),
            ).execute(),
        )
    }

    @McpTool(
        name = "update_data_type",
        description = "Update a data type. Omitted arguments are left unchanged; given `tags` or `dataExamples` " +
            "replace all of them. A new `schema` takes effect at once in everything that includes the data " +
            "type: check `list_data_type_usages` first. Requires the REFERENCE_EDIT permission.",
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true),
    )
    @McpPermission(Permission.REFERENCE_EDIT)
    fun updateDataType(
        @McpToolParam(description = "Catalog key the data type belongs to.")
        catalogId: String,
        @McpToolParam(description = "Data type key.")
        dataTypeId: String,
        @McpToolParam(description = "New display name.", required = false)
        name: String?,
        @McpToolParam(description = "New description; an empty string removes it.", required = false)
        description: String?,
        @McpToolParam(description = "Tags; replaces all current tags.", required = false)
        tags: List<String>?,
        @McpToolParam(description = "The complete new JSON Schema, as a JSON object string.", required = false)
        schema: String?,
        @McpToolParam(description = DATA_EXAMPLES_DESCRIPTION, required = false)
        dataExamples: String?,
        @McpToolParam(description = CATALOG_VERSION_DESCRIPTION, required = false)
        catalogVersion: String? = null,
        @McpToolParam(description = EXPECTED_REVISION_DESCRIPTION, required = false)
        expectedRevision: Long? = null,
    ): DataTypeInfo = mcpOperation(this::updateDataType) {
        val id = dataTypeId(catalogId, dataTypeId)
        val version = catalogVersionRef(catalogId, catalogVersion)
        val current = GetDataType(id, catalogVersion = version).query() ?: throw notFound("Data type", catalogId, dataTypeId)
        UpdateDataType(
            id = id,
            name = name?.takeIf { it.isNotBlank() } ?: current.name,
            description = if (description == null) current.description else description.ifBlank { null },
            tags = tags ?: current.resource.tags.orEmpty(),
            schema = objectMapper.parseOptionalArgument("schema", schema, ObjectNode::class.java)?.let(::schemaOf) ?: current.schema,
            dataExamples = objectMapper.parseOptionalArgument("dataExamples", dataExamples, ArrayNode::class.java)?.let(::examplesOf) ?: current.dataExamples,
            catalogVersion = version,
            expectedRevision = expectedRevision,
        ).execute()?.let(DataTypeInfo::from) ?: throw notFound("Data type", catalogId, dataTypeId)
    }

    private fun dataTypeId(catalogId: String, dataTypeId: String) = DataTypeId(DataTypeKey.of(dataTypeId), mcpCatalog(catalogId))

    private fun schemaOf(node: ObjectNode): Map<String, Any?> = objectMapper.convertValue(node, SCHEMA_MAP)

    private fun examplesOf(array: ArrayNode): List<DataTypeExampleEntry> = array.values().mapIndexed { index, node ->
        fun text(field: String) = node.get(field)?.asString()?.takeIf { it.isNotBlank() }
            ?: throw ValidationException("dataExamples", "Example ${index + 1} needs a `$field`")
        if (!node.has("data")) throw ValidationException("dataExamples", "Example ${index + 1} needs `data`")
        DataTypeExampleEntry(key = text("key"), name = text("name"), data = objectMapper.convertValue(node.get("data"), Any::class.java))
    }

    private companion object {
        const val PAGE_SIZE = 100
        const val DATA_EXAMPLES_DESCRIPTION = "JSON array of examples the data type accepts, each " +
            "`{\"key\": \"...\", \"name\": \"...\", \"data\": <any JSON value>}`. Replaces all examples."
        val SCHEMA_MAP = object : TypeReference<Map<String, Any?>>() {}
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp.tools

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.mcp.dto.DataContractInfo
import app.epistola.suite.mcp.support.CATALOG_VERSION_DESCRIPTION
import app.epistola.suite.mcp.support.CATALOG_VERSION_READ_DESCRIPTION
import app.epistola.suite.mcp.support.EXPECTED_REVISION_DESCRIPTION
import app.epistola.suite.mcp.support.McpPermission
import app.epistola.suite.mcp.support.catalogVersionReadRef
import app.epistola.suite.mcp.support.catalogVersionRef
import app.epistola.suite.mcp.support.mcpCatalog
import app.epistola.suite.mcp.support.mcpOperation
import app.epistola.suite.mcp.support.mcpTenantId
import app.epistola.suite.mcp.support.notFound
import app.epistola.suite.mcp.support.parseOptionalArgument
import app.epistola.suite.mediator.Mediator
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.contracts.commands.UpdateDataContractResult
import app.epistola.suite.templates.contracts.queries.BundleDataContract
import app.epistola.suite.templates.contracts.queries.BundledDataContract
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.validation.DataModelValidationException
import app.epistola.suite.validation.ValidationException
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode

@Component
class DataContractMcpTools(
    private val mediator: Mediator,
    private val objectMapper: ObjectMapper,
) {

    @McpTool(
        name = "get_data_contract",
        description = "Fetch the data contract for a template — JSON Schema describing what input data " +
            "the template expects, plus named sample datasets — as it is now.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true),
    )
    @McpPermission(Permission.TEMPLATE_VIEW)
    fun getDataContract(
        @McpToolParam(description = "Catalog key.")
        catalogId: String,
        @McpToolParam(description = "Template key.")
        templateId: String,
        @McpToolParam(description = CATALOG_VERSION_READ_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): DataContractInfo? {
        mcpOperation(this::getDataContract) {
            val id = TemplateId(TemplateKey.of(templateId), mcpCatalog(catalogId))
            return mediator.query(GetDataContract(id, catalogVersion = catalogVersionReadRef(catalogId, catalogVersion)))?.let { DataContractInfo.from(templateId, catalogId, it) }
        }
    }

    @McpTool(
        name = "get_bundled_data_contract",
        description = "Fetch a template's data contract as one self-contained JSON Schema, for validating data " +
            "or generating code: every data type it includes is copied into `\$defs` and its references point " +
            "there. Read-only; `get_data_contract` gives the contract as stored, to edit.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true),
    )
    @McpPermission(Permission.TEMPLATE_VIEW)
    fun getBundledDataContract(
        @McpToolParam(description = "Catalog key.")
        catalogId: String,
        @McpToolParam(description = "Template key.")
        templateId: String,
        @McpToolParam(description = CATALOG_VERSION_READ_DESCRIPTION, required = false)
        catalogVersion: String? = null,
    ): JsonNode? {
        mcpOperation(this::getBundledDataContract) {
            val id = TemplateId(TemplateKey.of(templateId), mcpCatalog(catalogId))
            return when (val bundled = BundleDataContract(id, catalogVersion = catalogVersionReadRef(catalogId, catalogVersion)).query()) {
                null -> null
                is BundledDataContract.Bundled -> bundled.schema
                is BundledDataContract.Unresolved -> throw ValidationException("dataModel", "The data contract cannot be bundled: ${bundled.reason}")
            }
        }
    }

    @McpTool(
        name = "update_data_contract",
        description = "Set a template's data contract: the JSON Schema of the data the template reads " +
            "(`dataModel`) and named example datasets (`dataExamples`) that drive previews. Omitted arguments " +
            "are left unchanged. Every example must validate against the schema, and at least one example is " +
            "required. An edit makes the template's ready marks stale; mark it ready again with " +
            "`mark_template_ready` once reviewed. Requires the TEMPLATE_EDIT permission.",
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true),
    )
    @McpPermission(Permission.TEMPLATE_EDIT)
    fun updateDataContract(
        @McpToolParam(description = "Catalog key.")
        catalogId: String,
        @McpToolParam(description = "Template key.")
        templateId: String,
        @McpToolParam(
            description = "JSON Schema object describing the input data, as a JSON string. " +
                "Property names must be valid identifiers; templates reference them in expressions.",
            required = false,
        )
        dataModel: String?,
        @McpToolParam(
            description = "JSON array of examples, each `{\"key\": \"...\", \"name\": \"...\", \"data\": {...}}`. " +
                "Replaces all examples. An example is addressed by its `key` (`id` is taken as one too); " +
                "one without is given a key derived from its name, as a release derives it.",
            required = false,
        )
        dataExamples: String?,
        @McpToolParam(description = CATALOG_VERSION_DESCRIPTION, required = false)
        catalogVersion: String? = null,
        @McpToolParam(description = EXPECTED_REVISION_DESCRIPTION, required = false)
        expectedRevision: Long? = null,
        @McpToolParam(
            description = "Whether data must match each field's `format` (`email`, `date`, …). Omit to keep the " +
                "template's setting. A contract that includes a data type always has its formats checked.",
            required = false,
        )
        checkFormats: Boolean? = null,
    ): DataContractInfo {
        mcpOperation(this::updateDataContract) {
            val id = TemplateId(TemplateKey.of(templateId), mcpCatalog(catalogId))
            val command = UpdateDataContract(
                templateId = id,
                dataModel = objectMapper.parseOptionalArgument("dataModel", dataModel, ObjectNode::class.java),
                dataExamples = objectMapper.parseOptionalArgument("dataExamples", dataExamples, ArrayNode::class.java)
                    ?.let(::toExamples),
                checkFormats = checkFormats,
                catalogVersion = catalogVersionRef(catalogId, catalogVersion),
                expectedRevision = expectedRevision,
            )
            return DataContractInfo.from(templateId, catalogId, sendUpdate(command).contract)
        }
    }

    /** Surfaces which example failed where; the exception's own message names neither. */
    private fun sendUpdate(command: UpdateDataContract): UpdateDataContractResult = try {
        command.execute()
    } catch (e: DataModelValidationException) {
        val details = e.validationErrors.entries.joinToString("; ") { (example, errors) ->
            "$example: " + errors.joinToString(", ") { "${it.path} ${it.message}" }
        }
        throw ValidationException("dataExamples", "Data examples do not match the schema — $details")
    }

    private fun toExamples(array: ArrayNode): List<DataExample> = array.values().mapIndexed { index, node ->
        val data = node.get("data") as? ObjectNode
            ?: throw ValidationException("dataExamples", "Example ${index + 1} needs a `data` object")
        // An example is addressed by its key (ADR 0033); an `id` that is a valid key is taken as one.
        val key = listOf("key", "id").firstNotNullOfOrNull { field ->
            node.get(field)?.asString()?.takeIf { app.epistola.catalog.protocol.CatalogKeys.isValid(it) }
        }
        DataExample(
            id = key ?: "example-${index + 1}",
            name = node.get("name")?.asString()?.takeIf { it.isNotBlank() }
                ?: throw ValidationException("dataExamples", "Example ${index + 1} needs a `name`"),
            data = data,
            key = key,
        )
    }
}

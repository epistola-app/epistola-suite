// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates

import app.epistola.catalog.schema.SchemaReferences
import app.epistola.suite.api.v1.toUiValidationProblemBody
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.common.ResourceModifiedException
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.queries.ResolveAvailableFeatures
import app.epistola.suite.handlers.AuthContext
import app.epistola.suite.handlers.EditorDataTypes
import app.epistola.suite.htmx.catalogVersion
import app.epistola.suite.htmx.templateId
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.contracts.queries.CheckDataContractChange
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.queries.variants.GetVariantSummaries
import app.epistola.suite.templates.validation.DataModelValidationException
import app.epistola.suite.texts.queries.ListOfferableTexts
import app.epistola.suite.texts.queries.ListTextDataTypes
import app.epistola.suite.validation.ValidationException
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * The data contract tab: a template has one data contract, its schema and examples, edited in
 * place. There is no draft to publish and no history; the contract is released with its catalog.
 */
@Component
class DataContractTabHandler(
    private val detailHelper: TemplateDetailHelper,
    private val objectMapper: ObjectMapper,
) {
    fun dataContract(request: ServerRequest): ServerResponse {
        val ctx = detailHelper.loadContext(request) ?: return ServerResponse.notFound().build()
        val editMode = request.params().getFirst("edit") == "true"

        val contract = GetDataContract(templateId = ctx.templateId, catalogVersion = ctx.catalogVersion).query()

        // For view mode: the contract's fields as a simple list, the data types it includes followed.
        val fields = app.epistola.suite.templates.contracts.queries.GetDataContractFields(ctx.templateId, ctx.catalogVersion).query()?.fields
        val schemaFields = fields?.let { schemaFieldViews(it.node) } ?: emptyList()

        // A template starts with its data: the editor offers the fields the contract describes, and
        // with none it can offer nothing. An empty contract someone may change says so and leads on,
        // to describing the data or, skipping it, to the editor (its default variant).
        val auth = AuthContext.from(SecurityContext.current(), TenantKey.of(ctx.tenantId))
        val startWithData = !editMode && ctx.editable && auth.has(Permission.TEMPLATE_EDIT) && schemaFields.isEmpty()
        val editorHref = if (startWithData) {
            GetVariantSummaries(ctx.templateId, ctx.catalogVersion).query()
                .let { variants -> variants.firstOrNull { it.isDefault } ?: variants.firstOrNull() }
                ?.let { "/tenants/${ctx.tenantId}/catalogs/${ctx.catalogSegment}/templates/${ctx.template.id.value}/variants/${it.id.value}/editor" }
        } else {
            null
        }

        val textFields = ResolveAvailableFeatures(TenantKey.of(ctx.tenantId)).query()[KnownFeatures.STANDARD_TEXTS] == true
        // The standard texts of the catalog and of those it declares, to choose a rich-text field's
        // sources from: for someone who may see them.
        val texts = if (editMode && textFields && auth.has(Permission.REFERENCE_VIEW)) contractTexts(ctx) else null

        return detailHelper.renderDetailPage(
            ctx,
            "data-contract",
            mapOf(
                "editMode" to editMode,
                "contractDataModel" to contract?.dataModel,
                "contractDataExamples" to contract?.dataExamples,
                "contractRevision" to contract?.revision,
                // Whether its formats are checked; null when the template has no setting, which leaves it to the dialect.
                "contractCheckFormats" to contract?.checkFormats,
                // The data types the contract's references resolve in, for the editor (ADR 0061 section 5).
                "contractDataTypes" to if (editMode) EditorDataTypes.of(TenantKey.of(ctx.tenantId), ctx.templateId.catalogId, ctx.catalogVersion, ctx.catalogSegment) else null,
                // Whether the editor offers rich text with fields: standard texts are an alpha feature.
                "contractTextFields" to textFields,
                "contractTexts" to texts,
                "schemaFields" to schemaFields,
                "startWithData" to startWithData,
                "editorHref" to editorHref,
            ),
        )
    }

    /**
     * `PATCH /{catalogId}/{id}/contract` — updates the schema and/or examples (JSON, from the data
     * contract editor), and whether its formats are checked (`checkFormats`). Examples that do not
     * satisfy the schema refuse the save, unless `forceUpdate` is set: then it goes through and the
     * failures come back as `warnings`.
     */
    fun update(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()
        val body = request.body(String::class.java)
        val update = objectMapper.readValue(body, ContractUpdateRequest::class.java)

        val result = try {
            UpdateDataContract(
                templateId = templateId,
                dataModel = update.dataModel,
                dataExamples = update.dataExamples,
                clearDataModel = update.clearDataModel ?: false,
                forceUpdate = update.forceUpdate ?: false,
                checkFormats = update.checkFormats,
                catalogVersion = request.catalogVersion(),
                expectedRevision = update.expectedRevision,
            ).execute()
        } catch (e: ResourceModifiedException) {
            return ServerResponse.status(HttpStatus.PRECONDITION_FAILED)
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("detail" to "Someone else saved this data contract after you opened it. Reload the page to see their version."))
        } catch (e: ValidationException) {
            return ServerResponse.badRequest()
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(e.toUiValidationProblemBody(request.servletRequest()))
        } catch (e: DataModelValidationException) {
            val detail = e.validationErrors.entries.joinToString("; ") { (exampleName, errors) ->
                errors.joinToString("; ") { error ->
                    val location = error.path.ifBlank { "root" }
                    "$exampleName at $location: ${error.message}"
                }
            }
            return ServerResponse.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    mapOf(
                        "detail" to "Example data does not match the schema. $detail",
                        "errors" to e.validationErrors,
                    ),
                )
        }

        // The examples as stored, each addressed by its key (ADR 0033): the editor takes their ids.
        val response = mutableMapOf<String, Any?>("success" to true, "revision" to result.revision, "dataExamples" to result.contract.dataExamples)
        if (result.warnings.isNotEmpty()) {
            response["warnings"] = result.warnings
        }
        return ServerResponse.ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(objectMapper.writeValueAsString(response))
    }

    /**
     * `POST /{catalogId}/{id}/contract/compatibility` — what saving the posted `next` schema (null
     * for none) would break for callers, measured against the contract in the draft's base release
     * ([CheckDataContractChange]): the contract editor's check. `base` names that release, null when
     * there is none; each change says whether the stored contract already makes it (`alreadySaved`).
     */
    fun compatibility(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()
        val check = objectMapper.readValue(request.body(String::class.java), CompatibilityRequest::class.java)

        val result = CheckDataContractChange(templateId, check.next, check.checkFormats, request.catalogVersion()).query()
        val changes = result.breakingChanges.map { change ->
            mapOf(
                "type" to change.type,
                "path" to change.path,
                "description" to change.description,
                "certain" to change.certain,
                "alreadySaved" to (change !in result.added),
            )
        }
        return ServerResponse.ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(objectMapper.writeValueAsString(mapOf("base" to result.base, "breakingChanges" to changes)))
    }
}

/**
 * The texts the contract editor chooses a rich-text field's sources from: of the template's catalog
 * and of each it declares, each with its roles. A text of another catalog names a role's data type
 * as that catalog does; it is given as the template's catalog reaches it, through the declaration's
 * alias, so the editor can suggest a binding to a field of that type (ADR 0059, rule 2).
 */
private fun contractTexts(ctx: TemplateDetailContext): ContractTexts {
    val offerable = ListOfferableTexts(ctx.templateId.catalogId, ctx.catalogVersion).query()
    val typeNames = ListTextDataTypes(ctx.templateId.catalogId, ctx.catalogVersion).query().associate { Pair(it.reference, it.name) }
    val names = ListCatalogs(ctx.templateId.tenantKey).query().associate { it.catalogId to it.name }
    return ContractTexts(
        catalogs = offerable.catalogs.map { ContractTextCatalog(it.alias, names[it.catalog] ?: it.catalog.key.value) },
        texts = offerable.texts.map { (alias, text) ->
            val roles = text.roles.map { (name, role) ->
                val type = if (alias == null) role.type.ref else throughAlias(role.type.ref, alias)
                ContractTextRole(name, role.label, type, typeNames[type])
            }
            ContractText(text.key.value, alias, text.name, text.resource.tags, roles, text.alternatives.mapNotNull { it.language }.distinct())
        },
    )
}

/**
 * [reference], a data type reference as the catalog [alias] names writes it, as the template's own
 * catalog reaches it: that catalog's own data type through [alias]. One of a catalog it declares in
 * turn is out of the template's reach, so it is given as written.
 */
internal fun throughAlias(reference: String, alias: String): String {
    val key = reference.removePrefix(SchemaReferences.DATA_TYPE_PREFIX)
    return if (key == reference || '/' in key) reference else "${SchemaReferences.DATA_TYPE_PREFIX}$alias/$key"
}

/** What the contract editor chooses a field's sources from: the catalogs a source can name, and their texts. */
data class ContractTexts(val catalogs: List<ContractTextCatalog>, val texts: List<ContractText>)

/** A catalog a source can name, by [alias] (null for the template's own), with its [name]. */
data class ContractTextCatalog(val alias: String?, val name: String)

/** A standard text, as the contract editor offers it for a rich-text field. */
data class ContractText(
    val key: String,
    /** The alias of the catalog it is in; null for the template's own. */
    val catalog: String?,
    val name: String,
    val tags: List<String>,
    /** The objects its values are read from, which the field binds. */
    val roles: List<ContractTextRole>,
    val languages: List<String>,
)

/** A role of a text: its [name], [label], and its data type as a [type] reference, with that type's [typeName] when the catalog has it. */
data class ContractTextRole(val name: String, val label: String, val type: String, val typeName: String?)

private data class CompatibilityRequest(
    val next: ObjectNode? = null,
    /** Whether the next contract's formats would be checked; null keeps the template's setting. */
    val checkFormats: Boolean? = null,
)

private data class ContractUpdateRequest(
    val dataModel: ObjectNode? = null,
    val dataExamples: List<DataExample>? = null,
    val clearDataModel: Boolean? = null,
    val forceUpdate: Boolean? = null,
    /** Whether the contract's formats are checked (contract ADR 0009 part 2); null keeps the template's setting. */
    val checkFormats: Boolean? = null,
    /** The template's revision as the editor last read or saved it; a save over someone else's is refused (412). */
    val expectedRevision: Long? = null,
)

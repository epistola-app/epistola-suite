// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.catalog.protocol.CatalogKeys
import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.suite.api.v1.toUiValidationProblemBody
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.common.ResourceModifiedException
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.datatypes.DataType
import app.epistola.suite.datatypes.DataTypeInUseException
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.DeleteDataType
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.datatypes.queries.GetDataType
import app.epistola.suite.datatypes.queries.GetReachableDataTypes
import app.epistola.suite.datatypes.queries.ListDataTypes
import app.epistola.suite.htmx.FormData
import app.epistola.suite.htmx.ModelBuilder
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalogParam
import app.epistola.suite.htmx.catalogSegment
import app.epistola.suite.htmx.catalogVersion
import app.epistola.suite.htmx.dataTypeId
import app.epistola.suite.htmx.executeOrFormError
import app.epistola.suite.htmx.form
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.isHtmx
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.redirect
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.requirePermission
import app.epistola.suite.tenants.Tenant
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.validation.FieldLimits
import app.epistola.suite.validation.ValidationException
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import tools.jackson.core.JacksonException
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

/**
 * A catalog's data types (contract ADR 0009): the list, the create dialog, and a page that edits
 * one's schema and examples in the schema editor, which saves through [save].
 */
@Component
class DataTypeHandler(private val objectMapper: ObjectMapper) {

    fun list(request: ServerRequest): ServerResponse {
        val tenant = GetTenant(request.tenantId().key).query() ?: return ServerResponse.notFound().build()
        return ServerResponse.ok().page("data-types/list") { listModel(request, tenant) }
    }

    /** The catalog's data types, as the list page and its refresh after a delete show them. */
    private fun ModelBuilder.listModel(request: ServerRequest, tenant: Tenant?) {
        val tenantId = request.tenantId()
        // The segment may name a draft (`letters@<draft>`); its rows are then the draft's.
        val segment = request.catalogSegment()
        val bar = CatalogDraftBar.of(tenantId.key, segment) { "/tenants/${tenantId.key}/catalogs/${it.value}/data-types" }
        "tenant" to tenant
        "tenantId" to tenantId.key
        "catalogs" to ListCatalogs(tenantId.key).query()
        "selectedCatalog" to segment.value
        "draftSegment" to segment
        "draftBar" to bar
        "dataTypes" to ListDataTypes(segment.catalogIn(tenantId), segment.ref(tenantId.key)).query()
        // Those of the catalogs it declares, at the release each declaration pins: what it can name.
        "fromOtherCatalogs" to FromOtherCatalogs.of(bar, ::declaredDataTypes, { it.first }) { (catalog, dataType), _, catalogName ->
            FromOtherCatalog(dataType.name, "/tenants/${tenantId.key.value}/catalogs/${catalog.address}/data-types/${dataType.key}", catalogName)
        }
    }

    /** The data types of each catalog version [catalog]'s version [ref] declares, with the catalog they are in. */
    private fun declaredDataTypes(catalog: CatalogId, ref: CatalogReleaseRef?): List<Pair<CatalogId, DataTypeResource>> {
        val reach = GetReachableDataTypes(catalog, ref).query()
        val root = reach.catalogs.getValue(reach.root)
        return root.dependencies.values.filterNotNull().distinct()
            .mapNotNull { reach.catalogs[it] }
            .flatMap { reached -> reached.dataTypes.map { reached.catalogId to it } }
    }

    fun newForm(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.REFERENCE_EDIT)
        return request.htmx {
            fragment("data-types/new", "dialog") {
                "tenantId" to tenantId.key
                // The catalog it was opened on, a draft or plain: the dialog creates there.
                "draftSegment" to request.catalogParam()
            }
            onFullPage {
                page("data-types/list") {
                    listModel(request, GetTenant(tenantId.key).query())
                    "openDialog" to true
                }
            }
        }
    }

    fun create(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.REFERENCE_EDIT)
        val form = request.form {
            field("key", label = "ep.app.datatypes.key") {
                required()
                pattern(CatalogKeys.PATTERN)
                minLength(CatalogKeys.MIN_LENGTH)
                maxLength(CatalogKeys.MAX_LENGTH)
                newResourceKey("Data type")
            }
            field("name", label = "ep.common.name") {
                required()
                maxLength(FieldLimits.MAX_NAME_LENGTH)
            }
            field("description", label = "ep.common.form.description") { maxLength(MAX_DESCRIPTION_LENGTH) }
        }
        if (form.hasErrors()) return renderCreateError(request, form, tenantId)

        val segment = request.catalogSegment()
        val key = DataTypeKey.of(form["key"])
        val result = form.executeOrFormError {
            CreateDataType(
                id = DataTypeId(key, segment.catalogIn(tenantId)),
                name = form["name"],
                description = form.formData["description"]?.ifBlank { null },
                // An object without fields: what most data types are, and the editor starts there.
                schema = mapOf("type" to "object", "properties" to emptyMap<String, Any?>()),
                catalogVersion = segment.ref(tenantId.key),
            ).execute()
        }
        if (result.hasErrors()) return renderCreateError(request, result, tenantId)

        val destination = "/tenants/${tenantId.key}/catalogs/${segment.value}/data-types/${key.value}"
        return request.htmx {
            dialogLocation(destination)
            onFullPage { redirect(destination) }
        }
    }

    private fun renderCreateError(request: ServerRequest, formData: FormData, tenantId: TenantId): ServerResponse = request.htmx {
        dialogFieldErrors(
            template = "data-types/new",
            fragmentName = "data-type-form",
            formTarget = "#create-data-type-form",
            formData = formData,
        ) {
            "tenantId" to tenantId.key
            "draftSegment" to request.catalogParam()
        }
        onFullPage {
            page(422, "data-types/list") {
                listModel(request, GetTenant(tenantId.key).query())
                "openDialog" to true
                "formData" to formData.formData
                "errors" to formData.errors
            }
        }
    }

    fun detail(request: ServerRequest): ServerResponse = detailPage(request, error = null)

    private fun detailPage(request: ServerRequest, error: UiText?): ServerResponse {
        val tenantId = request.tenantId()
        val id = request.dataTypeId(tenantId) ?: return ServerResponse.badRequest().build()
        val segment = request.catalogSegment()
        val draftBar = CatalogDraftBar.of(tenantId.key, segment, CatalogDraftBar.inPath(request.path(), segment))
        val dataType = GetDataType(id, catalogVersion = draftBar.ref).query() ?: return ServerResponse.notFound().build()
        val tenant = GetTenant(tenantId.key).query() ?: return ServerResponse.notFound().build()
        return ServerResponse.ok().page("data-types/detail") {
            "tenant" to tenant
            "tenantId" to tenantId.key
            "catalogSegment" to segment.value
            "draftBar" to draftBar
            "dataType" to dataType
            "editable" to draftBar.editable
            // What the schema editor opens with: the schema as stored, and each example by its key.
            "dataTypeSchema" to dataType.schema
            "dataTypeExamples" to dataType.dataExamples.map { EditorExample(it.key, it.name, it.data, it.key) }
            // The data types its references resolve in, its own catalog's and those it declares.
            "dataTypeReach" to EditorDataTypes.of(tenantId.key, id.catalogId, draftBar.ref, segment.value)
            "error" to error
        }
    }

    /**
     * `PATCH /{catalogId}/data-types/{key}/schema` — saves the schema and the examples together
     * (JSON, from the schema editor). What saving a data type refuses comes back as a problem body;
     * a save over someone else's is refused with 412, which the page words.
     */
    fun save(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val id = request.dataTypeId(tenantId) ?: return ServerResponse.badRequest().build()
        // Only a request the page did not build gets here malformed: refused, not failed.
        val body = try {
            objectMapper.readValue(request.body(String::class.java), SaveRequest::class.java)
        } catch (_: JacksonException) {
            return ServerResponse.badRequest().build()
        }
        val version = request.catalogVersion()
        val current = GetDataType(id, catalogVersion = version).query() ?: return ServerResponse.notFound().build()

        val saved = try {
            UpdateDataType(
                id = id,
                name = current.name,
                description = current.description,
                tags = current.resource.tags.orEmpty(),
                schema = body.schema?.let { objectMapper.convertValue(it, MAP) } ?: current.schema,
                dataExamples = body.dataExamples?.let { entriesOf(it, current) } ?: current.dataExamples,
                catalogVersion = version,
                expectedRevision = body.expectedRevision,
            ).execute() ?: return ServerResponse.notFound().build()
        } catch (_: ResourceModifiedException) {
            return ServerResponse.status(HttpStatus.PRECONDITION_FAILED).build()
        } catch (e: ValidationException) {
            return ServerResponse.badRequest()
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(e.toUiValidationProblemBody(request.servletRequest()))
        }
        val response = mapOf(
            "success" to true,
            "revision" to saved.revision,
            "dataExamples" to saved.dataExamples.map { EditorExample(it.key, it.name, it.data, it.key) },
        )
        return ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).body(objectMapper.writeValueAsString(response))
    }

    /**
     * [examples] as stored: an example keeps the key it was opened with, and a new one gets a key
     * derived from its name, unique among them, as a template's examples do.
     */
    private fun entriesOf(examples: List<EditorExample>, current: DataType): List<DataTypeExampleEntry> {
        val stored = current.dataExamples.mapTo(mutableSetOf()) { it.key }
        val keyed = examples.map { it.key ?: it.id.takeIf { id -> id in stored } }
        val taken = keyed.filterNotNullTo(mutableSetOf())
        return examples.zip(keyed).map { (example, key) ->
            val assigned = key ?: CatalogKeys.deriveDataExampleKey(example.name, taken).also { taken += it }
            DataTypeExampleEntry(assigned, example.name, example.data?.let { objectMapper.convertValue(it, Any::class.java) })
        }
    }

    fun delete(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val id = request.dataTypeId(tenantId) ?: return ServerResponse.badRequest().build()
        return try {
            DeleteDataType(id, catalogVersion = request.catalogVersion()).execute()
            val tenant = GetTenant(tenantId.key).query() ?: return ServerResponse.notFound().build()
            request.htmx {
                fragment("data-types/list", "content") { listModel(request, tenant) }
                pushUrl(CatalogPages.list(request, tenantId.key, "data-types"))
                onFullPage { redirect(CatalogPages.list(request, tenantId.key, "data-types")) }
            }
        } catch (e: DataTypeInUseException) {
            // The confirm dialog shows a refusal's `error` (behaviors.js); the exception says what uses it.
            if (request.isHtmx) {
                ServerResponse.badRequest().contentType(MediaType.APPLICATION_JSON).body(mapOf("error" to e.message))
            } else {
                detailPage(request, UiText.verbatim(e.message.orEmpty()))
            }
        }
    }

    private companion object {
        val MAP = object : TypeReference<Map<String, Any?>>() {}

        /** As a code list's: the contract sets no limit on a data type's description. */
        const val MAX_DESCRIPTION_LENGTH = 2000
    }
}

/** An example as the schema editor holds it: [id] addresses it there, [key] once it is stored. */
private data class EditorExample(val id: String, val name: String, val data: Any?, val key: String? = null)

private data class SaveRequest(
    val schema: JsonNode? = null,
    val dataExamples: List<EditorExample>? = null,
    /** The data type's revision as the editor last read or saved it; a save over someone else's is refused (412). */
    val expectedRevision: Long? = null,
)

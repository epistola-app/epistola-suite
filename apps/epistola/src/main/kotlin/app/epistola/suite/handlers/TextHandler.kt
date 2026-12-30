// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.catalog.protocol.CatalogKeys
import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextFields
import app.epistola.catalog.protocol.TextPlaceholder
import app.epistola.catalog.protocol.TextResource
import app.epistola.catalog.protocol.TextRole
import app.epistola.suite.api.v1.toUiValidationProblemBody
import app.epistola.suite.attributes.codelists.queries.ListCodeListEntries
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.catalog.system.systemCatalog
import app.epistola.suite.common.ResourceModifiedException
import app.epistola.suite.common.ids.CodeListId
import app.epistola.suite.common.ids.CodeListKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.queries.ResolveAvailableFeatures
import app.epistola.suite.htmx.FormData
import app.epistola.suite.htmx.ModelBuilder
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalogParam
import app.epistola.suite.htmx.catalogSegment
import app.epistola.suite.htmx.catalogVersion
import app.epistola.suite.htmx.executeOrFormError
import app.epistola.suite.htmx.form
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.isHtmx
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.redirect
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.htmx.textId
import app.epistola.suite.i18n.TenantLocaleResolver
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.requirePermission
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.texts.TextInUseException
import app.epistola.suite.texts.commands.CreateText
import app.epistola.suite.texts.commands.DeleteText
import app.epistola.suite.texts.commands.UpdateText
import app.epistola.suite.texts.queries.GetText
import app.epistola.suite.texts.queries.ListTextDataTypes
import app.epistola.suite.texts.queries.ListTexts
import app.epistola.suite.validation.FieldLimits
import app.epistola.suite.validation.ValidationException
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper
import java.util.Locale

/**
 * A catalog's standard texts (ADR 0059, docs/standard-texts.md, alpha): the list, the create dialog
 * and a text's page, where its settings, its data type and its wording per language are edited and
 * saved together. Every route is gone while the tenant has the feature off.
 */
@Component
class TextHandler(
    private val objectMapper: ObjectMapper,
    private val localeResolver: TenantLocaleResolver,
) {

    private fun available(tenantKey: TenantKey): Boolean = ResolveAvailableFeatures(tenantKey).query()[KnownFeatures.STANDARD_TEXTS] == true

    fun list(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        if (!available(tenantId.key)) return ServerResponse.notFound().build()
        return ServerResponse.ok().page("texts/list") { listModel(request) }
    }

    /** The catalog's texts, as the list page and its refresh after a delete show them. */
    private fun ModelBuilder.listModel(request: ServerRequest) {
        val tenantId = request.tenantId()
        // The segment may name a draft (`letters@<draft>`); its rows are then the draft's.
        val segment = request.catalogSegment()
        "tenant" to GetTenant(tenantId.key).query()
        "tenantId" to tenantId.key
        "catalogs" to ListCatalogs(tenantId.key).query()
        "selectedCatalog" to segment.value
        "draftSegment" to segment
        "draftBar" to CatalogDraftBar.of(tenantId.key, segment) { "/tenants/${tenantId.key}/catalogs/${it.value}/texts" }
        "texts" to ListTexts(segment.catalogIn(tenantId), segment.ref(tenantId.key)).query()
        // Each data type by its reference, so a row names its roles' types as a person does.
        "dataTypeNames" to ListTextDataTypes(segment.catalogIn(tenantId), segment.ref(tenantId.key)).query().associate { Pair(it.reference, it.name) }
    }

    /**
     * The languages a text is usually written in, the tenant's own document language first: the
     * language of each locale the installation offers (`nl` of `nl-NL`), since a text in `nl` fits a
     * letter in any Dutch locale. Another is typed on the text's page.
     */
    private fun languages(tenantKey: TenantKey): List<TextLanguageOption> {
        val own = localeResolver.resolve(tenantKey)
        val offered = ListCodeListEntries(CodeListId(CodeListKey.of("bcp-47"), systemCatalog(tenantKey)), catalogVersion = null).query().map { it.code }
        val viewer = LocaleContextHolder.getLocale()
        return (listOf(own) + offered).map { it.substringBefore('-').lowercase() }.filter { it.isNotBlank() }.distinct()
            .map { tag -> TextLanguageOption(tag, Locale.forLanguageTag(tag).getDisplayLanguage(viewer).replaceFirstChar { it.titlecase(viewer) }.ifBlank { tag }) }
            .let { all -> all.take(1) + all.drop(1).sortedBy { it.name } }
    }

    fun newForm(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        if (!available(tenantId.key)) return ServerResponse.notFound().build()
        requirePermission(tenantId.key, Permission.REFERENCE_EDIT)
        return request.htmx {
            fragment("texts/new", "dialog") {
                "tenantId" to tenantId.key
                // The catalog it was opened on, a draft or plain: the dialog creates there.
                "draftSegment" to request.catalogParam()
                "languages" to languages(tenantId.key)
            }
            onFullPage {
                page("texts/list") {
                    listModel(request)
                    "openDialog" to true
                    "languages" to languages(tenantId.key)
                }
            }
        }
    }

    fun create(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        if (!available(tenantId.key)) return ServerResponse.notFound().build()
        requirePermission(tenantId.key, Permission.REFERENCE_EDIT)
        val form = request.form {
            field("key", label = "ep.app.texts.key") {
                required()
                pattern(CatalogKeys.PATTERN)
                minLength(CatalogKeys.MIN_LENGTH)
                maxLength(CatalogKeys.MAX_LENGTH)
                newResourceKey("Text")
            }
            field("name", label = "ep.common.name") {
                required()
                maxLength(FieldLimits.MAX_NAME_LENGTH)
            }
            field("language", label = "ep.app.texts.language") {
                required()
                maxLength(TextResource.LANGUAGE_MAX_LENGTH)
            }
        }
        if (form.hasErrors()) return renderCreateError(request, form, tenantId)

        val segment = request.catalogSegment()
        val key = TextKey.of(form["key"])
        val result = form.executeOrFormError {
            CreateText(
                id = TextId(key, segment.catalogIn(tenantId)),
                name = form["name"],
                // Its first wording: one empty paragraph, what the editor starts with.
                alternatives = listOf(TextAlternative(mapOf(TextFields.LOCALE to form["language"].trim()), mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph"))))),
                catalogVersion = segment.ref(tenantId.key),
            ).execute()
        }
        if (result.hasErrors()) return renderCreateError(request, result, tenantId)

        val destination = "/tenants/${tenantId.key}/catalogs/${segment.value}/texts/${key.value}"
        return request.htmx {
            dialogLocation(destination)
            onFullPage { redirect(destination) }
        }
    }

    private fun renderCreateError(request: ServerRequest, formData: FormData, tenantId: TenantId): ServerResponse = request.htmx {
        dialogFieldErrors(
            template = "texts/new",
            fragmentName = "text-form",
            formTarget = "#create-text-form",
            formData = formData,
        ) {
            "tenantId" to tenantId.key
            "draftSegment" to request.catalogParam()
            "languages" to languages(tenantId.key)
        }
        onFullPage {
            page(422, "texts/list") {
                listModel(request)
                "openDialog" to true
                "languages" to languages(tenantId.key)
                "formData" to formData.formData
                "errors" to formData.errors
            }
        }
    }

    fun detail(request: ServerRequest): ServerResponse = detailPage(request, error = null)

    private fun detailPage(request: ServerRequest, error: UiText?): ServerResponse {
        val tenantId = request.tenantId()
        if (!available(tenantId.key)) return ServerResponse.notFound().build()
        val id = request.textId(tenantId) ?: return ServerResponse.badRequest().build()
        val segment = request.catalogSegment()
        val draftBar = CatalogDraftBar.of(tenantId.key, segment, CatalogDraftBar.inPath(request.path(), segment))
        val text = GetText(id, catalogVersion = draftBar.ref).query() ?: return ServerResponse.notFound().build()
        val tenant = GetTenant(tenantId.key).query() ?: return ServerResponse.notFound().build()
        val dataTypes = ListTextDataTypes(id.catalogId, draftBar.ref).query()
        return ServerResponse.ok().page("texts/detail") {
            "tenant" to tenant
            "tenantId" to tenantId.key
            "catalogSegment" to segment.value
            "draftBar" to draftBar
            "text" to text
            "editable" to draftBar.editable
            // The tags as the settings field shows them, comma-separated.
            "tagList" to text.resource.tags.joinToString(", ")
            // For the editor: its roles, its placeholders, its wording, the data types a role may name, and
            // what each data type lets a placeholder name. A role naming a type not listed (an alias since
            // undeclared) keeps it: the editor shows the reference.
            "textRoles" to text.roles
            "textPlaceholders" to text.placeholders
            "textAlternatives" to text.alternatives
            "textDataTypes" to dataTypes.map { mapOf(Pair("reference", it.reference), Pair("name", it.name), Pair("alias", it.alias)) }
            "placeholdersByDataType" to dataTypes.associate { type -> Pair(type.reference, type.placeholders) }
            // The languages offered to add, by tag; the page names them in the viewer's language.
            "languages" to languages(tenantId.key).map { it.tag }
            "error" to error
        }
    }

    /**
     * `PATCH /{catalogId}/texts/{key}` — saves a text whole (JSON, from its page): its settings and its
     * content. What saving refuses comes back as a problem body; a save over someone else's is refused
     * with 412, which the page words.
     */
    fun save(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        if (!available(tenantId.key)) return ServerResponse.notFound().build()
        val id = request.textId(tenantId) ?: return ServerResponse.badRequest().build()
        // Only a request the page did not build gets here malformed: refused, not failed.
        val body = try {
            objectMapper.readValue(request.body(String::class.java), SaveTextRequest::class.java)
        } catch (_: JacksonException) {
            return ServerResponse.badRequest().build()
        }
        val saved = try {
            UpdateText(
                id = id,
                name = body.name,
                description = body.description?.ifBlank { null },
                tags = body.tags.map { it.trim() }.filter { it.isNotEmpty() },
                roles = body.roles,
                placeholders = body.placeholders,
                alternatives = body.alternatives.map { TextAlternative(it.attributes.mapValues { (_, value) -> value.trim() }, it.content) },
                catalogVersion = request.catalogVersion(),
                expectedRevision = body.expectedRevision,
            ).execute() ?: return ServerResponse.notFound().build()
        } catch (_: ResourceModifiedException) {
            return ServerResponse.status(HttpStatus.PRECONDITION_FAILED).build()
        } catch (e: ValidationException) {
            return ServerResponse.badRequest()
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(e.toUiValidationProblemBody(request.servletRequest()))
        }
        return ServerResponse.ok().contentType(MediaType.APPLICATION_JSON)
            .body(objectMapper.writeValueAsString(mapOf("success" to true, "revision" to saved.revision)))
    }

    fun delete(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        if (!available(tenantId.key)) return ServerResponse.notFound().build()
        val id = request.textId(tenantId) ?: return ServerResponse.badRequest().build()
        return try {
            DeleteText(id, catalogVersion = request.catalogVersion()).execute()
            request.htmx {
                fragment("texts/list", "content") { listModel(request) }
                pushUrl(CatalogPages.list(request, tenantId.key, "texts"))
                onFullPage { redirect(CatalogPages.list(request, tenantId.key, "texts")) }
            }
        } catch (e: TextInUseException) {
            // The confirm dialog shows a refusal's `error` (behaviors.js); the exception says what offers it.
            if (request.isHtmx) {
                ServerResponse.badRequest().contentType(MediaType.APPLICATION_JSON).body(mapOf("error" to e.message))
            } else {
                detailPage(request, UiText.verbatim(e.message.orEmpty()))
            }
        }
    }
}

/** A language a text may be written in: its [tag] (`nl`) and its [name] in the viewer's language. */
data class TextLanguageOption(val tag: String, val name: String)

/** A text as its page saves it, whole. */
private data class SaveTextRequest(
    val name: String,
    val description: String? = null,
    val tags: List<String> = emptyList(),
    /** The objects its values are read from, by name. */
    val roles: Map<String, TextRole> = emptyMap(),
    val placeholders: List<TextPlaceholder> = emptyList(),
    val alternatives: List<SaveTextAlternative> = emptyList(),
    /** The text's revision as the page last read or saved it; a save over someone else's is refused (412). */
    val expectedRevision: Long? = null,
)

/** One wording of a text as its page saves it: the attributes that pick it, `system.locale` among them. */
private data class SaveTextAlternative(val attributes: Map<String, String>, val content: Map<String, Any?>)

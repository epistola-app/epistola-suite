// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.catalog.protocol.CatalogKeys
import app.epistola.suite.attributes.codelists.commands.CodeListInUseException
import app.epistola.suite.attributes.codelists.commands.CreateCodeList
import app.epistola.suite.attributes.codelists.commands.DeleteCodeList
import app.epistola.suite.attributes.codelists.commands.RefreshCodeList
import app.epistola.suite.attributes.codelists.commands.UpdateCodeListEntryHidden
import app.epistola.suite.attributes.codelists.model.CodeListEntry
import app.epistola.suite.attributes.codelists.model.CodeListSource
import app.epistola.suite.attributes.codelists.queries.GetCodeList
import app.epistola.suite.attributes.codelists.queries.ListCodeListEntries
import app.epistola.suite.attributes.codelists.queries.ListCodeLists
import app.epistola.suite.catalog.AuthType
import app.epistola.suite.catalog.Catalog
import app.epistola.suite.catalog.queries.IsCatalogEditable
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.CodeListId
import app.epistola.suite.common.ids.CodeListKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.handlers.CatalogDraftBar
import app.epistola.suite.htmx.CatalogSegment
import app.epistola.suite.htmx.FormData
import app.epistola.suite.htmx.HxSwap
import app.epistola.suite.htmx.ModelBuilder
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalogParam
import app.epistola.suite.htmx.catalogSegment
import app.epistola.suite.htmx.catalogVersion
import app.epistola.suite.htmx.codeListId
import app.epistola.suite.htmx.executeOrFormError
import app.epistola.suite.htmx.form
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.isHtmx
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.queryParam
import app.epistola.suite.htmx.redirect
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.i18n.Translator
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.requirePermission
import app.epistola.suite.tenants.Tenant
import app.epistola.suite.tenants.queries.GetTenant
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper

@Component
class CodeListHandler(
    private val objectMapper: ObjectMapper,
    private val translator: Translator,
) {

    fun list(request: ServerRequest): ServerResponse {
        val tenant = GetTenant(request.tenantId().key).query() ?: return ServerResponse.notFound().build()
        return ServerResponse.ok().page("code-lists/list") { listModel(request, tenant) }
    }

    /** The catalog's code lists, as the list page and its refresh after a delete show them. */
    private fun ModelBuilder.listModel(request: ServerRequest, tenant: Tenant?) {
        val tenantId = request.tenantId()
        // The segment may name a draft (`letters@<draft>`); its rows are then the draft's.
        val segment = request.catalogSegment()
        val bar = CatalogDraftBar.of(tenantId.key, segment) { "/tenants/${tenantId.key}/catalogs/${it.value}/code-lists" }
        "pageTitle" to translator.t("ep.app.codelists.code-lists-epistola")
        "tenant" to tenant
        "tenantId" to tenantId.key
        "catalogs" to ListCatalogs(tenantId.key).query()
        "selectedCatalog" to segment.value
        "draftSegment" to segment
        "draftBar" to bar
        // What the catalogs this one depends on hold of this kind, listed read-only below its own.
        "fromOtherCatalogs" to FromOtherCatalogs.of(bar, { c, v -> app.epistola.suite.attributes.codelists.queries.ListVisibleCodeLists(c, v).query() }, { it.catalogId }) { l, c, n -> FromOtherCatalog(l.displayName, "/tenants/${tenantId.key}/catalogs/${c.address}/code-lists/${l.slug.value}", n) }
        "codeLists" to ListCodeLists(tenantId = tenantId, catalog = segment.catalogIn(tenantId), catalogVersion = segment.ref(tenantId.key)).query()
    }

    fun newForm(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.REFERENCE_EDIT)
        return request.htmx {
            // In-app trigger (hx-get → #dialog-mount): just the dialog fragment.
            fragment("code-lists/new", "dialog") {
                "tenantId" to tenantId.key
                // Opened from a list filtered to a draft, the dialog creates in that draft.
                // The catalog it was opened on, a draft or plain: a dialog opened from a catalog's page
                // creates there, rather than in whichever catalog sorts first.
                "draftSegment" to request.catalogParam()
            }
            // Direct navigation / boost: the host list page with the dialog
            // embedded in its mount (openDialog=true), opened on load by the JS.
            onFullPage {
                page("code-lists/list") {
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
            field("slug", label = "ep.app.codelists.slug") {
                required()
                pattern(CatalogKeys.PATTERN)
                minLength(3)
                maxLength(50)
                // Folds the old "invalid CodeListKey" branch into field validation
                // (same "Invalid code-list ID format" error) so all failure modes
                // share one error path. Layered ON TOP of the pattern/length rules
                // above — strictly additive, never loosening them.
                asCodeListId()
                newResourceKey("Code list")
            }
            field("displayName", label = "ep.app.codelists.display-name") {
                required()
                maxLength(100)
            }
            field("description", label = "ep.common.form.description") { maxLength(2000) }
            field("sourceType") { required() }
            field("sourceUrl", label = "ep.app.codelists.source-url") { maxLength(2000) }
            field("entriesJson") {}
        }

        if (form.hasErrors()) {
            return renderCreateError(request, form, tenantId)
        }

        // The catalog the dialog was opened in, from the path.
        val catalogSegment = request.catalogSegment()
        // Safe !!: asCodeListId already rejected an invalid non-blank slug, and
        // required() rejected a blank one, so a valid key is guaranteed here.
        val slug = CodeListKey.validateOrNull(form["slug"])!!
        val catalog = catalogSegment.catalogIn(request.tenantId())
        val sourceType = runCatching { CodeListSource.valueOf(form["sourceType"]) }.getOrNull()
            ?: return renderCreateError(request, FormData(form.formData, mapOf("sourceType" to UiText("ep.app.code-list-handler.unknown-source-type"))), tenantId)

        val entries = if (sourceType == CodeListSource.INLINE) {
            parseInlineEntries(request.params().getFirst("entriesJson").orEmpty())
        } else {
            emptyList()
        }

        val result = form.executeOrFormError {
            CreateCodeList(
                id = CodeListId(slug, catalog),
                displayName = form["displayName"],
                description = form.formData["description"]?.ifBlank { null },
                sourceType = sourceType,
                sourceUrl = form.formData["sourceUrl"]?.ifBlank { null },
                authType = AuthType.NONE,
                entries = entries,
                catalogVersion = catalogSegment.ref(tenantId.key),
            ).execute()
        }

        if (result.hasErrors()) {
            return renderCreateError(request, result, tenantId)
        }

        // Success: soft-navigate to the newly created code list's page via a
        // boosted body-swap (HX-Location) — no full-page reload. The dialog goes
        // with the swapped-out body; the list is not refreshed.
        val destination = "/tenants/${tenantId.key}/catalogs/${catalogSegment.value}/code-lists/${slug.value}"
        return request.htmx {
            dialogLocation(destination)
            onFullPage { redirect(destination) }
        }
    }

    /**
     * The single error-render path for [create]: re-render the form inside the
     * dialog (retargeted to the form, not the list) with inline errors + preserved
     * values for HTMX, or the host list page with the dialog embedded and open for
     * a non-HTMX submit. `tenantId` is the prefill the form fragment needs to
     * rebuild its action URL.
     */
    private fun renderCreateError(
        request: ServerRequest,
        formData: FormData,
        tenantId: TenantId,
    ): ServerResponse = request.htmx {
        dialogFieldErrors(
            template = "code-lists/new",
            fragmentName = "code-list-form",
            formTarget = "#create-code-list-form",
            formData = formData,
        ) {
            "tenantId" to tenantId.key
            "draftSegment" to request.catalogParam()
        }
        onFullPage {
            page(422, "code-lists/list") {
                listModel(request, GetTenant(tenantId.key).query())
                "openDialog" to true
                "formData" to formData.formData
                "errors" to formData.errors
            }
        }
    }

    fun detail(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val codeListId = request.codeListId(tenantId) ?: return ServerResponse.badRequest().build()
        val segment = request.catalogSegment()
        val draftBar = CatalogDraftBar.of(tenantId.key, segment, CatalogDraftBar.inPath(request.path(), segment))
        val version = draftBar.ref
        val codeList = GetCodeList(codeListId, catalogVersion = version).query() ?: return ServerResponse.notFound().build()
        val includeHidden = request.queryParam("show") == "all"
        val entries = ListCodeListEntries(codeListId, includeHidden = includeHidden, catalogVersion = version).query()
        val tenant = GetTenant(tenantId.key).query() ?: return ServerResponse.notFound().build()
        val editable = draftBar.editable
        return ServerResponse.ok().page("code-lists/detail") {
            "pageTitle" to translator.t("ep.app.codelists.code-list", codeList.displayName)
            "tenant" to tenant
            "tenantId" to tenantId.key
            "catalogSegment" to segment.value
            "draftBar" to draftBar
            "codeList" to codeList
            "entries" to entries
            "editable" to editable
            "includeHidden" to includeHidden
        }
    }

    fun refresh(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val codeListId = request.codeListId(tenantId) ?: return ServerResponse.badRequest().build()
        RefreshCodeList(codeListId, catalogVersion = request.catalogVersion()).execute()
        return redirect("/tenants/${tenantId.key}/catalogs/${request.catalogSegment().value}/code-lists/${codeListId.key.value}")
    }

    fun delete(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val codeListId = request.codeListId(tenantId) ?: return ServerResponse.badRequest().build()
        return try {
            DeleteCodeList(codeListId, catalogVersion = request.catalogVersion()).execute()
            val tenant = GetTenant(tenantId.key).query() ?: return ServerResponse.notFound().build()
            request.htmx {
                fragment("code-lists/list", "content") { listModel(request, tenant) }
                pushUrl(CatalogPages.list(request, tenantId.key, "code-lists"))
                onFullPage { redirect(CatalogPages.list(request, tenantId.key, "code-lists")) }
            }
        } catch (e: CodeListInUseException) {
            if (request.isHtmx) {
                ServerResponse.badRequest()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(mapOf("error" to (e.message ?: translator.t("ep.app.codelists.cannot-delete"))))
            } else {
                val codeList = GetCodeList(codeListId, catalogVersion = request.catalogVersion()).query()
                    ?: return ServerResponse.notFound().build()
                val tenant = GetTenant(tenantId.key).query()
                    ?: return ServerResponse.notFound().build()
                ServerResponse.ok().page("code-lists/detail") {
                    "pageTitle" to translator.t("ep.app.codelists.code-list", codeList.displayName)
                    "tenant" to tenant
                    "tenantId" to tenantId.key
                    "codeList" to codeList
                    "catalogSegment" to request.catalogSegment().value
                    "entries" to ListCodeListEntries(codeListId, catalogVersion = request.catalogVersion()).query()
                    "editable" to IsCatalogEditable(codeListId.catalogId).query()
                    "includeHidden" to false
                    "error" to (e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.codelists.cannot-delete"))
                }
            }
        }
    }

    fun toggleEntryHidden(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val codeListId = request.codeListId(tenantId) ?: return ServerResponse.badRequest().build()
        val code = request.pathVariable("code")
        val newHidden = request.param("hidden").orElse("false").equals("true", ignoreCase = true)

        val version = request.catalogVersion()
        UpdateCodeListEntryHidden(codeListId, code, hidden = newHidden, catalogVersion = version).execute()

        val codeList = GetCodeList(codeListId, catalogVersion = version).query() ?: return ServerResponse.notFound().build()
        val entry = ListCodeListEntries(codeListId, includeHidden = true, catalogVersion = version).query()
            .firstOrNull { it.code == code }
            ?: return ServerResponse.notFound().build()

        return request.htmx {
            fragment("code-lists/detail", "entry-row") {
                "tenantId" to tenantId.key
                "catalogSegment" to request.catalogSegment().value
                "codeList" to codeList
                "entry" to entry
                "editable" to true
            }
            reswap(HxSwap.OUTER_HTML)
        }
    }

    /**
     * Parses inline-entries JSON of the form `[{"code":"x","label":"X"}, ...]`
     * (the new-code-list form serializes its small entry editor into a hidden
     * input). Tolerates malformed input by returning an empty list — caller-side
     * validation then surfaces the "needs at least one entry" rule.
     */
    private fun parseInlineEntries(json: String): List<CodeListEntry> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            objectMapper.readValue(json, ENTRIES_TYPE).filter { it.code.isNotBlank() && it.label.isNotBlank() }
        }.getOrElse { emptyList() }
    }

    companion object {
        private val ENTRIES_TYPE = object : TypeReference<List<CodeListEntry>>() {}
    }
}

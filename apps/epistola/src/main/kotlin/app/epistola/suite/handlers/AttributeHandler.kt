// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.attributes

import app.epistola.catalog.protocol.CatalogKeys
import app.epistola.suite.attributes.commands.CreateAttributeDefinition
import app.epistola.suite.attributes.commands.DeleteAttributeDefinition
import app.epistola.suite.attributes.commands.UpdateAttributeDefinition
import app.epistola.suite.attributes.queries.GetAttributeDefinition
import app.epistola.suite.attributes.queries.ListAttributeDefinitions
import app.epistola.suite.catalog.Catalog
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.common.ResourceModifiedException
import app.epistola.suite.common.ids.AttributeId
import app.epistola.suite.common.ids.AttributeKey
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.CodeListId
import app.epistola.suite.common.ids.CodeListKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.handlers.CatalogDraftBar
import app.epistola.suite.handlers.CatalogPages
import app.epistola.suite.handlers.CodeListPicker
import app.epistola.suite.handlers.FromOtherCatalog
import app.epistola.suite.handlers.FromOtherCatalogs
import app.epistola.suite.htmx.CatalogSegment
import app.epistola.suite.htmx.HxSwap
import app.epistola.suite.htmx.ModelBuilder
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.attributeId
import app.epistola.suite.htmx.catalogId
import app.epistola.suite.htmx.catalogNamed
import app.epistola.suite.htmx.catalogParam
import app.epistola.suite.htmx.catalogSegment
import app.epistola.suite.htmx.catalogVersion
import app.epistola.suite.htmx.executeOrFormError
import app.epistola.suite.htmx.expectedRevision
import app.epistola.suite.htmx.form
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.i18n.Translator
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.requirePermission
import app.epistola.suite.tenants.queries.GetTenant
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse

@Component
class AttributeHandler(
    private val translator: Translator,
) {

    fun list(request: ServerRequest): ServerResponse = ServerResponse.ok().page("attributes/list") { attributePageModel(request) }

    fun newForm(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.REFERENCE_EDIT)
        // Fragment models are lazy, so only the branch that renders evaluates —
        // one ListCodeLists per request, shared by the list and the dialog's <select>.
        // Opened from a list filtered to a draft, the dialog creates in that draft.
        val selected = request.catalogParam()
        val codeLists by lazy { CodeListPicker.of(tenantId, selected) }
        return request.htmx {
            // In-app trigger (hx-get → #dialog-mount): just the dialog fragment.
            fragment("attributes/new", "dialog") {
                "tenantId" to tenantId.key
                "codeLists" to codeLists.codeLists
                "otherCodeLists" to codeLists.otherCodeLists
                "codeListDeclareUrl" to codeLists.declareUrl
                // The catalog it was opened on, a draft or plain (see ThemeHandler.newForm).
                "draftSegment" to selected
            }
            // Direct navigation / boost: the host list page with the dialog
            // embedded in its mount (openDialog=true), opened on load by the JS.
            onFullPage {
                page("attributes/list") {
                    attributePageModel(request)
                    "openDialog" to true
                    "codeLists" to codeLists.codeLists
                    "otherCodeLists" to codeLists.otherCodeLists
                    "codeListDeclareUrl" to codeLists.declareUrl
                }
            }
        }
    }

    fun create(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.REFERENCE_EDIT)

        val form = request.form {
            field("constraintKind") {}
            field("slug", label = "ep.app.attributes.attribute-id") {
                required()
                pattern(CatalogKeys.PATTERN)
                minLength(3)
                maxLength(50)
                // Folds the old "invalid AttributeKey" branch into field validation
                // (same "Invalid attribute ID format" error) so all three failure
                // modes share one error path — mirroring DocumentTemplateHandler.
                asAttributeId()
                newResourceKey("Attribute")
            }
            field("displayName", label = "ep.app.attributes.display-name") {
                required()
                maxLength(100)
            }
            field("allowedValues") {}
            field("codeList") {}
        }

        // Constraint parsing is preserved verbatim: constraintKind defaults to
        // "free"; the inline/code-list panes feed parseConstraint → the command.
        val constraintKind = form.formData["constraintKind"]?.ifBlank { null } ?: "free"
        val allowedValuesInput = request.params().getFirst("allowedValues")?.trim().orEmpty()
        val codeListSelection = request.params().getFirst("codeList")?.ifBlank { null }
        val (allowedValues, codeListId) = parseConstraint(constraintKind, allowedValuesInput, codeListSelection, tenantId)
        val catalogSegment = request.catalogSegment()

        // Field validation (incl. slug/AttributeKey) and the command-level failure
        // (duplicate slug) both land as `errors` on the FormData, so they share one
        // error path — mirroring EnvironmentHandler.create.
        val result = if (form.hasErrors()) {
            form
        } else {
            form.executeOrFormError {
                CreateAttributeDefinition(
                    // Safe !!/of(): required() rejected blank values and
                    // asAttributeId()/asCatalogId() rejected malformed ones, so this
                    // is reached only with a valid slug and catalog.
                    id = AttributeId(
                        AttributeKey.validateOrNull(form["slug"])!!,
                        catalogSegment.catalogIn(tenantId),
                    ),
                    displayName = form["displayName"],
                    allowedValues = allowedValues,
                    codeListId = codeListId,
                    catalogVersion = catalogSegment.ref(tenantId.key),
                ).execute()
            }
        }

        if (result.hasErrors()) {
            // Prefill shared by both render paths — one code-list query.
            val codeLists = CodeListPicker.of(tenantId, request.catalogParam())
            return request.htmx {
                // Re-render the form inside the dialog (retargeted to the form, not
                // the list) with inline errors + preserved values. `tenantId` and
                // `codeLists` are the prefill the form fragment needs to rebuild
                // its action URL and the code-list <select>.
                dialogFieldErrors(
                    template = "attributes/new",
                    fragmentName = "attribute-form",
                    formTarget = "#create-attribute-form",
                    formData = result,
                ) {
                    "tenantId" to tenantId.key
                    "draftSegment" to request.catalogParam()
                    "codeLists" to codeLists.codeLists
                    "otherCodeLists" to codeLists.otherCodeLists
                    "codeListDeclareUrl" to codeLists.declareUrl
                }
                onFullPage {
                    page(422, "attributes/list") {
                        attributePageModel(request)
                        "openDialog" to true
                        "codeLists" to codeLists.codeLists
                        "otherCodeLists" to codeLists.otherCodeLists
                        "codeListDeclareUrl" to codeLists.declareUrl
                        "formData" to result.formData
                        "errors" to result.errors
                    }
                }
            }
        }

        // Success: soft-navigate to the (unfiltered) attribute list via a boosted
        // body-swap (HX-Location) — no full-page reload. Attributes have no page of
        // their own, so we return to the list; a full boosted GET re-renders the
        // whole list fresh (not an OOB partial), which keeps the visible rows in
        // step with the URL and sidesteps the catalog-filter desync an OOB
        // stay-on-list refresh would cause. onFullPage 303-redirects for the
        // non-HTMX fallback.
        // The list of the catalog (or draft) the attribute was created in, which is where it is.
        val destination = "/tenants/${tenantId.key}/catalogs/${catalogSegment.value}/attributes"
        return request.htmx {
            dialogLocation(destination)
            onFullPage { redirect(destination) }
        }
    }

    fun editForm(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val attributeId = request.attributeId(tenantId)
            ?: return ServerResponse.badRequest().build()

        val version = request.catalogVersion()
        val attribute = GetAttributeDefinition(
            id = attributeId,
            catalogVersion = version,
        ).query() ?: return ServerResponse.notFound().build()
        val codeLists = CodeListPicker.of(tenantId, request.catalogSegment())

        return request.htmx {
            fragment("attributes/list", "edit-attribute-form") {
                "tenantId" to tenantId.key
                "attribute" to attribute
                "codeLists" to codeLists.codeLists
                "otherCodeLists" to codeLists.otherCodeLists
                "codeListDeclareUrl" to codeLists.declareUrl
                "draftSegment" to request.catalogSegment().takeIf { it.draft != null }
            }
            // A dialog of the attribute list, not a page: a direct navigation opens the list.
            onFullPage { redirect(CatalogPages.list(request, tenantId.key, "attributes")) }
        }
    }

    fun update(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val attributeId = request.attributeId(tenantId)
            ?: return ServerResponse.badRequest().build()

        val form = request.form {
            field("displayName", label = "ep.app.attributes.display-name") {
                required()
                maxLength(100)
            }
            field("constraintKind") {}
            field("allowedValues") {}
            field("codeList") {}
        }

        val version = request.catalogVersion()
        val draftSegment = request.catalogSegment().takeIf { it.draft != null }
        val codeLists = CodeListPicker.of(tenantId, request.catalogSegment())

        // A refusal is said in the dialog's error slot, leaving what was typed in place.
        if (form.hasErrors()) return request.htmx { globalFormError("edit-attribute-error", form.errors.values.first()) }

        try {
            val constraintKind = form.formData["constraintKind"]?.ifBlank { null } ?: "free"
            val allowedValuesInput = request.params().getFirst("allowedValues")?.trim().orEmpty()
            val codeListSelection = request.params().getFirst("codeList")?.ifBlank { null }
            val (allowedValues, codeListId) = parseConstraint(constraintKind, allowedValuesInput, codeListSelection, tenantId)
            UpdateAttributeDefinition(
                id = attributeId,
                displayName = form["displayName"],
                allowedValues = allowedValues,
                codeListId = codeListId,
                catalogVersion = version,
                expectedRevision = request.expectedRevision(),
            ).execute() ?: return ServerResponse.notFound().build()
        } catch (_: ResourceModifiedException) {
            // Saved by someone else since it was opened: the form again, from the attribute as it is
            // now and at its revision, to make the change on.
            val attribute = GetAttributeDefinition(id = attributeId, catalogVersion = version).query()
                ?: return ServerResponse.notFound().build()
            return request.htmx {
                fragment("attributes/list", "edit-attribute-form") {
                    "tenantId" to tenantId.key
                    "attribute" to attribute
                    "codeLists" to codeLists.codeLists
                    "otherCodeLists" to codeLists.otherCodeLists
                    "codeListDeclareUrl" to codeLists.declareUrl
                    "draftSegment" to draftSegment
                    "error" to UiText("ep.app.attributes.someone-else-changed-this-attribute-since")
                }
                retarget("#edit-attribute-dialog-body")
                reswap(HxSwap.INNER_HTML)
                status(409)
            }
        } catch (e: Exception) {
            return request.htmx { globalFormError("edit-attribute-error", e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.attribute-handler.update-failed")) }
        }

        // Back to the list as it was shown: the draft's attributes when it was filtered to one.
        val attributes = ListAttributeDefinitions(tenantId = tenantId, catalog = draftSegment?.catalogIn(tenantId), catalogVersion = version).query()
        return request.htmx {
            fragment("attributes/list", "rows") {
                "tenantId" to tenantId.key
                "attributes" to attributes
                "draftSegment" to draftSegment
            }
            trigger("closeDialog")
            onFullPage { redirect(CatalogPages.list(request, tenantId.key, "attributes")) }
        }
    }

    fun delete(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val attributeId = request.attributeId(tenantId)
            ?: return ServerResponse.badRequest().build()

        val version = request.catalogVersion()
        val draftSegment = request.catalogSegment().takeIf { it.draft != null }
        DeleteAttributeDefinition(
            id = attributeId,
            catalogVersion = version,
        ).execute()

        // Refresh the whole list region so the last delete flips to the empty
        // state (the empty-state lives in `attribute-list`, outside the rows
        // tbody). Direct targeted swap into #attribute-list (outerHTML), not an
        // OOB swap, so `oob` stays unset and hx-swap-oob renders null.
        val attributes = ListAttributeDefinitions(tenantId = tenantId, catalog = draftSegment?.catalogIn(tenantId), catalogVersion = version).query()
        return request.htmx {
            fragment("attributes/list", "attribute-list") {
                "tenantId" to tenantId.key
                "attributes" to attributes
                "draftSegment" to draftSegment
            }
            onFullPage { redirect(CatalogPages.list(request, tenantId.key, "attributes")) }
        }
    }

    /**
     * The catalog's attributes as the list page shows them: the page itself, and behind the create dialog
     * when `/new` is opened directly or a create is refused without HTMX. The segment may name a draft
     * (`letters@<draft>`); its rows are then the draft's.
     */
    private fun ModelBuilder.attributePageModel(request: ServerRequest) {
        val tenantId = request.tenantId()
        // The filter may name a draft (`letters@2.0.0`); its rows are then the draft's.
        val segment = request.catalogSegment()
        val tenant = GetTenant(tenantId.key).query()
        val catalogs = ListCatalogs(tenantId.key).query()
        val attributes = ListAttributeDefinitions(tenantId = tenantId, catalog = segment.catalogIn(tenantId), catalogVersion = segment.ref(tenantId.key)).query()
        val bar = segment.let { draftBarFor(tenantId, it) }
        // What the catalogs this one depends on hold of this kind, listed read-only below its own.
        val fromOtherCatalogs = FromOtherCatalogs.of(bar, { c, v -> app.epistola.suite.attributes.queries.ListVisibleAttributeDefinitions(c, v).query() }, { it.catalogId }) { a, c, n -> FromOtherCatalog(a.displayName, "/tenants/${tenantId.key}/catalogs/${c.address}/attributes", n) }
        "pageTitle" to translator.t("ep.app.attributes.attributes-epistola")
        "tenant" to tenant
        "tenantId" to tenantId.key
        "catalogs" to catalogs
        "selectedCatalog" to segment.value
        "draftSegment" to segment
        "draftBar" to bar
        "fromOtherCatalogs" to fromOtherCatalogs
        "attributes" to attributes
    }

    private fun draftBarFor(tenantId: TenantId, segment: CatalogSegment): CatalogDraftBar = CatalogDraftBar.of(tenantId.key, segment) { "/tenants/${tenantId.key}/catalogs/${it.value}/attributes" }

    private fun parseAllowedValues(input: String): List<String> {
        if (input.isBlank()) return emptyList()
        return input.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }

    /**
     * Translates the form's constraint-kind selection into the
     * `(allowedValues, codeListId)` pair expected by the CRUD commands.
     *
     * `codeListSelection` is the form's `codeList` field — encoded as
     * "<catalog>/<slug>" — so we can pack the user's choice across catalogs
     * into a single `<select>`. Returns `null` for `codeListId` on invalid
     * input; the command's own validation will then reject blank slugs etc.
     */
    private fun parseConstraint(
        constraintKind: String,
        allowedValuesInput: String,
        codeListSelection: String?,
        tenantId: TenantId,
    ): Pair<List<String>, CodeListId?> = when (constraintKind) {
        "inline" -> parseAllowedValues(allowedValuesInput) to null
        "code-list" -> emptyList<String>() to parseCodeListSelection(codeListSelection, tenantId)
        else -> emptyList<String>() to null // free format
    }

    private fun parseCodeListSelection(selection: String?, tenantId: TenantId): CodeListId? {
        // "[namespace/]catalogKey/slug" (ADR 0034, section 9).
        val catalogPart = selection?.substringBeforeLast('/', "")?.takeIf { it.isNotBlank() } ?: return null
        val slug = CodeListKey.validateOrNull(selection.substringAfterLast('/')) ?: return null
        val catalog = catalogNamed(tenantId, catalogPart) ?: return null
        return CodeListId(slug, catalog)
    }
}

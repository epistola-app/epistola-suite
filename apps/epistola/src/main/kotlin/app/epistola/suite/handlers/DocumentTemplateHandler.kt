// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates

import app.epistola.catalog.protocol.CatalogKeys
import app.epistola.suite.api.v1.toUiValidationProblemBody
import app.epistola.suite.catalog.Catalog
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.queries.IsCatalogEditable
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.catalog.releases.GetAvailablePresets
import app.epistola.suite.catalog.releases.GetCatalogThemeSettings
import app.epistola.suite.common.ResourceModifiedException
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.FeatureKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.environments.queries.ListDeployments
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.queries.ResolveFeatureToggles
import app.epistola.suite.handlers.ApplicationRequestView
import app.epistola.suite.handlers.AuthContext
import app.epistola.suite.handlers.CatalogDraftBar
import app.epistola.suite.handlers.CatalogPages
import app.epistola.suite.handlers.ThemePicker
import app.epistola.suite.handlers.WorkspaceBuilder
import app.epistola.suite.htmx.CatalogSegment
import app.epistola.suite.htmx.ModelBuilder
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalog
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
import app.epistola.suite.htmx.queryParam
import app.epistola.suite.htmx.queryParamInt
import app.epistola.suite.htmx.redirect
import app.epistola.suite.htmx.resolvedIn
import app.epistola.suite.htmx.templateId
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.htmx.variantId
import app.epistola.suite.i18n.TenantLocaleResolver
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.requirePermission
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.DeleteDataExample
import app.epistola.suite.templates.commands.DeleteDocumentTemplate
import app.epistola.suite.templates.commands.UpdateDataExample
import app.epistola.suite.templates.commands.UpdateDocumentTemplate
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.model.DataExamples
import app.epistola.suite.templates.queries.GetDocumentTemplate
import app.epistola.suite.templates.queries.GetEditorContext
import app.epistola.suite.templates.queries.ListTemplateSummaries
import app.epistola.suite.templates.queries.TemplateSort
import app.epistola.suite.templates.queries.variants.GetVariantSummaries
import app.epistola.suite.templates.validation.DataModelValidationException
import app.epistola.suite.templates.validation.MigrationSuggestion
import app.epistola.suite.templates.validation.SchemaCompatibilityResult
import app.epistola.suite.templates.validation.ValidationError
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.themes.BlockStylePresets
import app.epistola.suite.themes.queries.ResolveTemplateTheme
import app.epistola.suite.validation.ValidationException
import app.epistola.template.model.DocumentStyles
import app.epistola.template.model.PageSettings
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * Request body for validating schema compatibility with existing examples.
 */
data class ValidateSchemaRequest(
    val schema: ObjectNode,
    val examples: List<DataExample>? = null,
)

/**
 * Request body for updating a single data example.
 *
 * @property forceUpdate When true, validation warnings don't block the update
 */
data class UpdateDataExampleRequest(
    val name: String? = null,
    val data: ObjectNode? = null,
    val forceUpdate: Boolean = false,
    /** The template's revision as the editor last read or saved it; a save over someone else's is refused (412). */
    val expectedRevision: Long? = null,
)

/**
 * Response for schema validation preview.
 */
data class ValidateSchemaResponse(
    val compatible: Boolean,
    val errors: List<ValidationError>,
    val migrations: List<MigrationSuggestion>,
) {
    companion object {
        fun from(result: SchemaCompatibilityResult) = ValidateSchemaResponse(
            compatible = result.compatible,
            errors = result.errors,
            migrations = result.migrations,
        )
    }
}

/** Theme defaults needed by the browser editor, without persistence metadata. */
data class EditorThemeConfig(
    val documentStyles: DocumentStyles,
    val pageSettings: PageSettings?,
    val blockStylePresets: BlockStylePresets?,
    val spacingUnit: Float?,
    /** The theme's baseline block margins (`defaultBlockStyles`); null when it names none. */
    val defaultBlockStyles: Map<String, Any?>? = null,
)

/**
 * Backend feature toggles forwarded to the editor page as `editorFeatures`, keyed by
 * the field name the editor bundle reads (`EditorFeatures` in `modules/editor`) and
 * carrying resolved enablement plus the feature's maturity badge. The two sides live
 * in different languages, so nothing can check the pair at compile time — which is
 * why the mapping is one declared table instead of string literals in the render
 * body, and why the TS name is by convention the lowerCamelCase form of the feature
 * key (asserted by `EditorFeatureFlagsTest`, so a typo on either entry fails the
 * build instead of silently disabling the feature). Add a pair to expose a new
 * editor-facing feature.
 */
internal val EDITOR_FEATURES: Map<String, FeatureKey> = mapOf(
    "quality" to KnownFeatures.QUALITY,
    "aiChat" to KnownFeatures.AI_CHAT,
    "editorWalkthrough" to KnownFeatures.EDITOR_WALKTHROUGH,
)

/**
 * Handles core template CRUD operations and template detail views.
 * Variant operations are handled by [VariantRouteHandler].
 * Saving a variant's working model is handled by `VariantContentHandler`.
 * Preview generation is handled by [TemplatePreviewHandler].
 */
@Component
class DocumentTemplateHandler(
    private val objectMapper: ObjectMapper,
    private val detailHelper: TemplateDetailHelper,
    private val localeResolver: TenantLocaleResolver,
) {
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    private companion object {
        const val PAGE_SIZE = 10
    }

    fun list(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val catalogs = ListCatalogs(tenantId.key).query()
        val segment = request.catalogSegment()
        val model = templateListModel(request, tenantId, segment)
        val bar = segment.let { s -> CatalogDraftBar.of(tenantId.key, s) { "/tenants/${tenantId.key}/catalogs/${it.value}/templates" } }
        return ServerResponse.ok().page("templates/list") {
            "catalogs" to catalogs
            "draftBar" to bar
            putAll(model)
        }
    }

    fun search(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        // The list's live search names its catalog as a parameter.
        val model = templateListModel(request, tenantId, request.queryParam("catalog")?.ifBlank { null }?.let { CatalogSegment.parse(it).resolvedIn(tenantId.key) })
        return request.htmx {
            fragment("templates/list", "table") {
                putAll(model)
            }
            onFullPage { redirect(CatalogPages.list(request, tenantId.key, "templates")) }
        }
    }

    /**
     * Builds the shared model for the templates list table: the current page of
     * rows plus the sort and pagination state both `list` (full page) and
     * `search` (HTMX fragment swap) need to render identical controls.
     */
    private fun templateListModel(
        request: ServerRequest,
        tenantId: TenantId,
        // May name a draft (`letters@<draft>`): that catalog's rows are then the draft's.
        catalogSegment: CatalogSegment?,
    ): Map<String, Any?> {
        val searchTerm = request.queryParam("q")?.ifBlank { null }
        val catalogFilter = catalogSegment?.catalogIn(tenantId)

        val sort = TemplateSort.fromParam(request.queryParam("sort"))
        val descending = when (request.queryParam("dir")) {
            "asc" -> false
            "desc" -> true
            else -> sort.defaultDescending
        }

        fun fetchPage(page: Int) = ListTemplateSummaries(
            tenantId = tenantId,
            searchTerm = searchTerm,
            catalog = catalogFilter,
            sort = sort,
            descending = descending,
            limit = PAGE_SIZE,
            offset = (page - 1) * PAGE_SIZE,
            catalogVersion = catalogSegment?.ref(tenantId.key),
        ).query()

        // The page count and the rows come from one query (COUNT(*) OVER()), so
        // they can't disagree. An out-of-range page returns empty with no window
        // value, so when that happens we recover the real total from page 1 and
        // clamp the request down to the last page (preserving the old behavior).
        // Cap the page so (page - 1) * PAGE_SIZE can't overflow Int into a
        // negative SQL OFFSET (Postgres rejects it). A too-high page still
        // returns empty here and is clamped to the last page below.
        val requestedPage = request.queryParamInt("page", 1).coerceIn(1, Int.MAX_VALUE / PAGE_SIZE)
        var result = fetchPage(requestedPage)
        var page = requestedPage
        if (result.items.isEmpty() && requestedPage > 1) {
            val firstPage = fetchPage(1)
            page = requestedPage.coerceAtMost(pageCount(firstPage.total))
            result = if (page == 1) firstPage else fetchPage(page)
        }

        val total = result.total
        val totalPages = pageCount(total)

        return mapOf(
            "tenantId" to tenantId.key,
            "templates" to result.items,
            "selectedCatalog" to (catalogSegment?.value ?: ""),
            // Rows of the filtered catalog link into the draft the filter names.
            "draftSegment" to catalogSegment?.takeIf { it.draft != null },
            "searchTerm" to (searchTerm ?: ""),
            "sort" to sort.param,
            "sortDir" to if (descending) "desc" else "asc",
            // Per-column natural direction so a first click on an inactive column
            // honors its TemplateSort.defaultDescending instead of always going asc.
            "sortDefaultDirs" to TemplateSort.entries.associate { it.param to if (it.defaultDescending) "desc" else "asc" },
            "total" to total,
            "page" to page,
            "totalPages" to totalPages,
            "hasPrev" to (page > 1),
            "hasNext" to (page < totalPages),
            "prevPage" to (page - 1),
            "nextPage" to (page + 1),
        )
    }

    /** Number of pages for [total] rows at [PAGE_SIZE] per page (min 1). */
    private fun pageCount(total: Int): Int = if (total == 0) 1 else ((total + PAGE_SIZE - 1) / PAGE_SIZE)

    /**
     * The full-page list model, used by the newForm / create non-HTMX branches
     * so the list renders behind the embedded create dialog.
     */
    private fun ModelBuilder.templatePageModel(
        request: ServerRequest,
        tenantId: TenantId,
        catalogs: List<Catalog>,
    ) {
        "catalogs" to catalogs
        // Behind the create dialog (no HTMX): the list of the catalog the dialog names.
        putAll(templateListModel(request, tenantId, request.catalogParam()))
    }

    fun newForm(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.TEMPLATE_EDIT)
        // Fragment models are lazy, so only the branch that renders evaluates —
        // one ListCatalogs per request, for the list behind the dialog.
        val allCatalogs by lazy { ListCatalogs(tenantId.key).query() }
        // The catalog the list is filtered to, carried by every trigger. Without it the dialog
        // opens on whichever catalog happens to sort first, which is rarely the one being looked
        // at — so the choice on screen is silently dropped on the way into the form.
        val selectedCatalog = request.param("catalog").orElse(null).orEmpty()
        return request.htmx {
            // In-app trigger (hx-get → #dialog-mount): just the dialog fragment.
            fragment("templates/new", "dialog") {
                "tenantId" to tenantId.key
                // Opened inside a catalog (or a draft of one), the dialog creates there.
                "draftSegment" to request.catalogParam()
                "selectedCatalog" to selectedCatalog
            }
            // Direct navigation / boost: the host list page with the dialog
            // embedded in its mount (openDialog=true), opened on load by the JS.
            onFullPage {
                page("templates/list") {
                    templatePageModel(request, tenantId, allCatalogs)
                    // The embedded dialog creates in this catalog, draft or not.
                    "draftSegment" to request.catalogSegment()
                    "openDialog" to true
                }
            }
        }
    }

    fun create(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.TEMPLATE_EDIT)

        val form = request.form {
            field("slug", label = "ep.app.templates.slug-id") {
                required()
                pattern(CatalogKeys.PATTERN)
                minLength(3)
                maxLength(50)
                // Folds the old "invalid TemplateKey" branch into field validation
                // (same "Invalid template ID format" error) so all three failure
                // modes share one error path. Reported only when no rule above
                // failed first, so the specific message wins. What a new key may
                // be beyond its format (NewResourceKeys) comes from newResourceKey.
                asTemplateId()
                newResourceKey("Template")
            }
            field("name", label = "ep.common.name") {
                required()
            }
            // Optional; its ceiling is counted in code points, as the command counts it.
            field("description") {}
        }

        // Field validation (incl. catalog/CatalogKey and slug/TemplateKey) and the
        // command-level failure (duplicate slug, name length) both land as `errors`
        // on the FormData, so they share one error path — mirroring
        // EnvironmentHandler.create.
        val result = if (form.hasErrors()) {
            form
        } else {
            form.executeOrFormError {
                val segment = request.catalogSegment()
                CreateDocumentTemplate(
                    id = TemplateId(
                        TemplateKey.validateOrNull(form["slug"])!!,
                        segment.catalogIn(tenantId),
                    ),
                    name = form["name"],
                    catalogVersion = segment.ref(tenantId.key),
                    description = form["description"].takeIf { it.isNotBlank() },
                ).execute()
            }
        }

        if (result.hasErrors()) {
            // One ListCatalogs whichever branch renders (fragment models are lazy).
            val allCatalogs by lazy { ListCatalogs(tenantId.key).query() }
            return request.htmx {
                // Re-render the form inside the dialog (retargeted to the form, not
                // the list) with inline errors + preserved values. `tenantId` is the
                // prefill the form fragment needs to rebuild its action URL.
                dialogFieldErrors(
                    template = "templates/new",
                    fragmentName = "template-form",
                    formTarget = "#create-template-form",
                    formData = result,
                ) {
                    "tenantId" to tenantId.key
                    "draftSegment" to request.catalogParam()
                }
                onFullPage {
                    page(422, "templates/list") {
                        templatePageModel(request, tenantId, allCatalogs)
                        // The embedded dialog creates in this catalog, draft or not.
                        "draftSegment" to request.catalogSegment()
                        // The embedded dialog creates in this catalog, draft or not.
                        "draftSegment" to request.catalogSegment()
                        "openDialog" to true
                        "formData" to result.formData
                        "errors" to result.errors
                    }
                }
            }
        }

        // Success: a new template starts with its data, since the editor offers the fields its
        // contract describes. Soft-navigate (HX-Location, a boosted body swap) to the template's
        // Data contract tab, which leads on to describing the data or to the editor.
        // Safe !!/of(): both fields were validated above and the create succeeded.
        val templateKey = TemplateKey.validateOrNull(form["slug"])!!
        val catalogId = request.catalogSegment()
        val destination = "/tenants/${tenantId.key}/catalogs/${catalogId.value}/templates/$templateKey/data-contract"
        return request.htmx {
            dialogLocation(destination)
            onFullPage { redirect(destination) }
        }
    }

    fun editor(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val catalog = request.catalog(request.tenantId())
        val catalogId = catalog.address
        val segment = request.catalogSegment()
        // Resolved first: a route naming a draft the catalog does not have is refused here.
        val draftBar = CatalogDraftBar.of(tenantId.key, segment, CatalogDraftBar.inPath(request.path(), segment))
        val version = segment.ref(tenantId.key)
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()
        val variantId = request.variantId(templateId)
            ?: return ServerResponse.badRequest().build()

        // Get all editor context in a single query
        val context = GetEditorContext(variantId = variantId, catalogVersion = version).query()
            ?: return ServerResponse.notFound().build()

        // Resolve the effective locale through the variant attribute → tenant
        // override → app default chain, so the editor's expression previews
        // format `$formatDate` the same way the PDF renderer will. The variant
        // attributes are already loaded above, so this is one extra GetTenant
        // query — cheap and worth it for WYSIWYG.
        val tenant = GetTenant(tenantId.key).query()
            ?: return ServerResponse.notFound().build()
        val resolvedLocale = localeResolver.resolve(tenant, context.variantAttributes)
        val featureToggles = ResolveFeatureToggles(tenantId.key).query()
        // The catalog's own default theme (contract ADR 0007), as the render uses it.
        val catalogTheme = GetCatalogThemeSettings(segment.catalogIn(tenantId.key), catalogVersion = version).query().defaultTheme
        val editorTheme = ResolveTemplateTheme(
            catalog = segment.catalogIn(tenantId.key),
            templateDefaultThemeId = context.templateThemeKey,
            catalogDefaultThemeId = catalogTheme?.themeKey,
            templateModel = context.templateModel,
            templateThemeCatalog = context.templateThemeCatalog,
            catalogDefaultThemeCatalog = catalogTheme?.catalog,
            catalogVersion = version,
        ).query()?.let {
            EditorThemeConfig(
                documentStyles = it.documentStyles,
                pageSettings = it.pageSettings,
                blockStylePresets = it.blockStylePresets,
                spacingUnit = it.spacingUnit,
                defaultBlockStyles = it.defaultBlockStyles,
            )
        }

        // Test-only seam (issue #418, Instance C): a `leaderTiming` query
        // param (JSON) lets UI tests shrink the editor's leader-hint TTLs so
        // their auto-hide behavior is deterministically observable instead of
        // raced against a wall clock. Absent in production → attribute omitted.
        val leaderTiming = request.queryParam("leaderTiming")?.ifBlank { null }
        val auth = AuthContext.from(SecurityContext.current(), tenantId.key)
        // Whether this editor may change the template: the catalog can be changed here and the
        // viewer may change templates. When not, the editor still opens, to show how the template
        // is built, read-only (the page passes `canSave: false`, the editor refuses every change),
        // and a banner says so and why before anyone tries.
        val editorCanSave = draftBar.editable && auth.has(Permission.TEMPLATE_EDIT)
        val readOnlyNote: UiText? = when {
            editorCanSave -> null

            !draftBar.editable -> UiText(
                "ep.app.templates.read-only-note",
                draftBar.readOnlyReason?.let { UiText.explanation(it) } ?: UiText("ep.app.catalog-pages.merge-read-only"),
            )

            else -> UiText("ep.app.templates.read-only-note-role")
        }

        return ServerResponse.ok().render(
            "templates/editor",
            mapOf(
                "tenantId" to tenantId.key,
                // The catalog's key, which its documents name it by, and its address, which catalog
                // lists name it by (ADR 0034).
                "catalogId" to catalog.key.value,
                "catalogAddress" to catalogId,
                // The catalog segment the editor's own requests carry, so they stay on the draft.
                "catalogSegment" to segment.value,
                // The editor keeps the context bar, slimmed to one line (docs/workspace-shell.md).
                "editorScope" to WorkspaceBuilder.scope(draftBar, null, request.path(), { auth.has(it) }),
                "templateId" to templateId.key,
                "variantId" to variantId.key,
                // The editor's bar names the variant as the template page does, by its title.
                "variantTitle" to (context.variantTitle ?: variantId.key.value),
                "templateName" to context.templateName,
                "variantAttributes" to context.variantAttributes,
                "templateModel" to context.templateModel,
                "variantRevision" to context.variantRevision,
                "editorTheme" to editorTheme,
                // The presets this catalog's content may use (contract ADR 0007); the editor offers these.
                "availablePresets" to GetAvailablePresets(segment.catalogIn(tenantId.key), catalogVersion = version).query()
                    .map { mapOf("key" to it.key, "name" to it.name, "description" to it.description) },
                "dataExamples" to context.dataExamples,
                "dataModel" to context.dataModel,
                "leaderTiming" to leaderTiming,
                "resolvedLocale" to resolvedLocale,
                "editorFeatures" to editorFeatures(featureToggles),
                "editorCanSave" to editorCanSave,
                "readOnlyNote" to readOnlyNote,
            ),
        )
    }

    private fun editorFeatures(featureToggles: Map<FeatureKey, Boolean>): Map<String, Any?> = EDITOR_FEATURES.mapValues { (_, featureKey) ->
        val stage = KnownFeatures.stageOf(featureKey)
        mapOf(
            "enabled" to (featureToggles[featureKey] == true),
            "badge" to stage.label?.let { label ->
                mapOf(
                    "label" to label,
                    "className" to stage.badgeClass,
                )
            },
        )
    }

    fun get(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()

        val version = request.catalogVersion()
        val template = GetDocumentTemplate(id = templateId, catalogVersion = version).query()
            ?: return ServerResponse.notFound().build()

        val dataContract = GetDataContract(templateId = templateId, catalogVersion = version).query()

        return ServerResponse.ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(
                mapOf(
                    "id" to template.id,
                    "name" to template.name,
                    "dataModel" to dataContract?.dataModel,
                    "dataExamples" to (dataContract?.dataExamples ?: DataExamples.EMPTY),
                    "createdAt" to template.createdAt,
                    "updatedAt" to template.updatedAt,
                ),
            )
    }

    /**
     * Toggles PDF/A output from the settings tab's checkbox (a native HTMX
     * `hx-patch` on change). Checkbox semantics: a checked box submits its
     * `pdfaEnabled` param, an unchecked one submits nothing. The value is
     * still inspected — presence alone would silently invert a future
     * hidden-false companion input (`pdfaEnabled=false` must mean false).
     * Returns the output-settings fragment rendered from the persisted
     * value, so the checkbox always reflects server truth.
     */
    fun updatePdfa(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val catalog = request.catalog(request.tenantId())
        val catalogId = catalog.address
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()

        val enabled = request.params().getFirst("pdfaEnabled")
            ?.let { it != "false" }
            ?: false
        val template = UpdateDocumentTemplate(
            id = templateId,
            pdfaEnabled = enabled,
            catalogVersion = request.catalogVersion(),
        ).execute() ?: return ServerResponse.notFound().build()

        return request.htmx {
            fragment("templates/detail/settings", "output-settings") {
                "tenantId" to tenantId.key
                "catalogId" to catalogId
                "catalogSegment" to request.catalogSegment().value
                "template" to template
                "editable" to IsCatalogEditable(catalog).query()
            }
            onFullPage {
                redirect("/tenants/${tenantId.key}/catalogs/$catalogId/templates/${templateId.key}")
            }
        }
    }

    /**
     * Renames the template from the settings tab's name input (a native HTMX
     * `hx-patch` on change, form-encoded `name` param). Returns the name-input
     * fragment plus an OOB fragment syncing the page header title. A blank or
     * unchanged name is a no-op that re-renders the current name.
     */
    fun updateName(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        // The no-op path returns without dispatching UpdateDocumentTemplate, so
        // the command's own TEMPLATE_EDIT check does not cover every request
        // reaching this endpoint. Enforce it here instead.
        requirePermission(tenantId.key, Permission.TEMPLATE_EDIT)
        val catalog = request.catalog(request.tenantId())
        val catalogId = catalog.address
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()

        val requested = request.params().getFirst("name")?.trim().orEmpty()
        val version = request.catalogVersion()
        val current = GetDocumentTemplate(id = templateId, catalogVersion = version).query()
            ?: return ServerResponse.notFound().build()
        val template = if (requested.isBlank() || requested == current.name) {
            current
        } else {
            UpdateDocumentTemplate(id = templateId, name = requested, catalogVersion = version).execute()
                ?: return ServerResponse.notFound().build()
        }

        val model: app.epistola.suite.htmx.ModelBuilder.() -> Unit = {
            "tenantId" to tenantId.key
            "catalogId" to catalogId
            "catalogSegment" to request.catalogSegment().value
            "template" to template
            "editable" to IsCatalogEditable(catalog).query()
        }
        return request.htmx {
            fragment("templates/detail/settings", "name-input", model)
            oob("templates/detail/settings", "page-title-oob", model)
            onFullPage {
                redirect("/tenants/${tenantId.key}/catalogs/$catalogId/templates/${templateId.key}")
            }
        }
    }

    /**
     * Sets the template's description from the settings tab's textarea (a native HTMX `hx-patch` on
     * change, form-encoded `description` param). An empty value removes it. Returns the textarea
     * rendered from the persisted value.
     */
    fun updateDescription(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val catalog = request.catalog(request.tenantId())
        val catalogId = catalog.address
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()

        val template = UpdateDocumentTemplate(
            id = templateId,
            description = request.params().getFirst("description").orEmpty(),
            catalogVersion = request.catalogVersion(),
        ).execute() ?: return ServerResponse.notFound().build()

        return request.htmx {
            fragment("templates/detail/settings", "description-input") {
                "tenantId" to tenantId.key
                "catalogId" to catalogId
                "catalogSegment" to request.catalogSegment().value
                "template" to template
                "editable" to IsCatalogEditable(catalog).query()
            }
            onFullPage {
                redirect("/tenants/${tenantId.key}/catalogs/$catalogId/templates/${templateId.key}")
            }
        }
    }

    /**
     * Updates the template's default theme from the settings tab's theme
     * `<select>` (a native HTMX `hx-patch`, so the request is form-encoded and
     * carries the select's own `themeId` value: `"catalogKey/themeKey"`, or
     * blank for "no theme"). Returns the theme-section fragment.
     */
    fun updateTheme(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val catalog = request.catalog(request.tenantId())
        val catalogId = catalog.address
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()

        val selected = request.params().getFirst("themeId").orEmpty()
        val themeCatalog: app.epistola.suite.common.ids.CatalogId?
        val themeKey: ThemeKey?
        if (selected.isBlank()) {
            themeCatalog = null
            themeKey = null
        } else {
            // The select emits "[namespace/]catalogKey/themeKey" (ADR 0034, section 9); anything else
            // is a tampered request and gets a 400 rather than a silent no-op.
            val catalogPart = selected.substringBeforeLast('/', "")
            val themePart = selected.substringAfterLast('/', "")
            if (catalogPart.isBlank() || themePart.isBlank()) {
                return ServerResponse.badRequest().build()
            }
            themeCatalog = catalogNamed(tenantId, catalogPart) ?: return ServerResponse.badRequest().build()
            themeKey = runCatching { ThemeKey.of(themePart) }
                .getOrElse { return ServerResponse.badRequest().build() }
        }
        val updated = try {
            UpdateDocumentTemplate(
                id = templateId,
                themeId = themeKey,
                themeCatalog = themeCatalog,
                clearThemeId = selected.isBlank(),
                catalogVersion = request.catalogVersion(),
            ).execute() ?: return ServerResponse.notFound().build()
        } catch (e: ValidationException) {
            return ServerResponse.badRequest()
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(e.toUiValidationProblemBody(request.servletRequest()))
        }

        // Load available themes for the fragment
        val picker = ThemePicker.of(templateId.catalogId, request.catalogVersion(), request.catalogSegment())

        return request.htmx {
            fragment("templates/detail/settings", "theme-section") {
                "tenantId" to tenantId.key
                "catalogId" to catalogId
                "catalogSegment" to request.catalogSegment().value
                "template" to updated
                "themes" to picker.themes
                "themeCatalogs" to picker.themeCatalogs
                "otherThemeCatalogs" to picker.otherThemeCatalogs
                "declareUrl" to picker.declareUrl
                "editable" to IsCatalogEditable(catalog).query()
            }
            onFullPage {
                redirect("/tenants/${tenantId.key}/catalogs/$catalogId/templates/${templateId.key}")
            }
        }
    }

    /**
     * Validates a schema against existing data examples without persisting.
     * Returns migration suggestions for incompatible examples.
     */
    fun validateSchema(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        // Checking a draft schema is part of editing a contract, and it evaluates author-supplied
        // regular expressions, so it is not open to every viewer.
        requirePermission(tenantId.key, Permission.TEMPLATE_EDIT)
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()

        val version = request.catalogVersion()
        // Verify the template exists
        GetDocumentTemplate(id = templateId, catalogVersion = version).query()
            ?: return ServerResponse.notFound().build()

        val body = request.body(String::class.java)
        val validateRequest = objectMapper.readValue(body, ValidateSchemaRequest::class.java)

        // Get existing contract version to use its examples if not provided in request
        val dataContract = GetDataContract(templateId = templateId, catalogVersion = version).query()

        val examplesToValidate = validateRequest.examples ?: dataContract?.dataExamples ?: DataExamples.EMPTY

        val result = app.epistola.suite.templates.contracts.queries.AnalyzeSchemaCompatibility(
            templateId = templateId,
            schema = validateRequest.schema,
            examples = examplesToValidate,
            catalogVersion = version,
        ).query()

        return ServerResponse.ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(ValidateSchemaResponse.from(result))
    }

    /**
     * Updates a single data example within a template.
     * Only validates the single example being updated against the schema.
     */
    fun updateDataExample(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()
        val exampleId = request.pathVariable("exampleId")

        val body = request.body(String::class.java)
        val updateRequest = objectMapper.readValue(body, UpdateDataExampleRequest::class.java)

        return try {
            val result = UpdateDataExample(
                templateId = templateId,
                exampleId = exampleId,
                name = updateRequest.name,
                data = updateRequest.data,
                forceUpdate = updateRequest.forceUpdate,
                catalogVersion = request.catalogVersion(),
                expectedRevision = updateRequest.expectedRevision,
            ).execute() ?: return ServerResponse.notFound().build()

            val responseBody = mutableMapOf<String, Any?>(
                "revision" to result.revision,
                "id" to result.example.id,
                "name" to result.example.name,
                "data" to result.example.data,
            )

            if (result.warnings.isNotEmpty()) {
                responseBody["warnings"] = result.warnings
            }

            ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(responseBody)
        } catch (e: ResourceModifiedException) {
            ServerResponse.status(HttpStatus.PRECONDITION_FAILED)
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("detail" to "Someone else saved this data contract after you opened it. Reload the page to see their version."))
        } catch (e: DataModelValidationException) {
            ServerResponse.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("errors" to e.validationErrors))
        }
    }

    /**
     * Deletes a single data example from a template.
     */
    fun deleteDataExample(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()
        val exampleId = request.pathVariable("exampleId")

        val result = try {
            DeleteDataExample(
                templateId = templateId,
                exampleId = exampleId,
                catalogVersion = request.catalogVersion(),
                expectedRevision = request.expectedRevision(),
            ).execute() ?: return ServerResponse.notFound().build()
        } catch (e: ResourceModifiedException) {
            return ServerResponse.status(HttpStatus.PRECONDITION_FAILED)
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("detail" to "Someone else saved this data contract after you opened it. Reload the page to see their version."))
        } catch (e: ValidationException) {
            return ServerResponse.badRequest()
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(e.toUiValidationProblemBody(request.servletRequest()))
        }

        return if (result.deleted) {
            // The template's new revision, for the editor's next save.
            ServerResponse.noContent().header("X-Revision", result.revision.toString()).build()
        } else {
            ServerResponse.notFound().build()
        }
    }

    fun detail(request: ServerRequest): ServerResponse {
        val ctx = detailHelper.loadContext(request) ?: return ServerResponse.notFound().build()

        val auth = AuthContext.from(SecurityContext.current(), ctx.templateId.tenantKey)
        return detailHelper.renderDetailPage(ctx, "variants", variantsModel(ctx.templateId, ctx.editable, auth, ctx.catalogVersion))
    }

    /** `GET /{catalogId}/templates/{id}/application`: how an application asks for this template ([ApplicationRequestView]). */
    fun application(request: ServerRequest): ServerResponse {
        val ctx = detailHelper.loadContext(request) ?: return ServerResponse.notFound().build()
        val catalogId = request.catalog(request.tenantId())
        val catalog = GetCatalog(catalogId).query() ?: return ServerResponse.notFound().build()
        // The example as an application sends it, references to a data type's examples resolved; as
        // stored when the contract does not resolve, which this page only shows.
        val example = try {
            app.epistola.suite.templates.contracts.queries.ResolveDataContract(ctx.templateId, ctx.catalogVersion).query()?.dataExamples?.firstOrNull()
        } catch (_: app.epistola.suite.validation.ValidationException) {
            GetDataContract(templateId = ctx.templateId, catalogVersion = ctx.catalogVersion).query()?.dataExamples?.firstOrNull()
        }
        val view = ApplicationRequestView.of(
            tenantKey = ctx.tenantId,
            registry = catalog.registry,
            namespace = catalog.namespace,
            catalogKey = catalog.id.value,
            templateKey = ctx.templateId.key.value,
            latestPublished = ctx.draftBar?.latestPublished,
            deployments = ListDeployments(ctx.templateId.tenantKey, catalogId).query(),
            variants = GetVariantSummaries(templateId = ctx.templateId, catalogVersion = ctx.catalogVersion).query(),
            example = example?.let { it.name to it.data },
            objectMapper = objectMapper,
        )
        val auth = AuthContext.from(SecurityContext.current(), ctx.templateId.tenantKey)
        return detailHelper.renderDetailPage(
            ctx,
            "application",
            mapOf(
                "applicationRequest" to view,
                // API keys are made under API keys by whoever manages the tenant's users.
                "mayCreateApiKey" to auth.has(Permission.CREDENTIALS_MANAGE),
            ),
        )
    }

    fun delete(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val catalog = request.catalog(request.tenantId())
        val catalogId = catalog.address
        val templateId = request.templateId(tenantId)
            ?: return ServerResponse.badRequest().build()

        DeleteDocumentTemplate(id = templateId, catalogVersion = request.catalogVersion()).execute()

        // A genuine browser-followed redirect (hx-boost="false" on this form) —
        // no response header set here can ever reach client JS across a
        // followed redirect, so the resource-changed signal rides a one-shot
        // flash query param instead, consumed once by embed-bridge.js
        // (docs/embedding.md).
        return redirect("/tenants/${tenantId.key}/catalogs/$catalogId/templates?resourceDeleted=template:${catalog.key.value}:${templateId.key.value}")
    }
}

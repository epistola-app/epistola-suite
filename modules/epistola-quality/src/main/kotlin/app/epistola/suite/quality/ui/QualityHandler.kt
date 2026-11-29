// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.quality.ui

import app.epistola.suite.catalog.queries.FindCatalogsByKey
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.QualityFindingKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.htmx.CatalogSegment
import app.epistola.suite.htmx.HxSwap
import app.epistola.suite.htmx.ModelBuilder
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalogParam
import app.epistola.suite.htmx.catalogSegment
import app.epistola.suite.htmx.form
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.pathId
import app.epistola.suite.htmx.queryParam
import app.epistola.suite.htmx.queryParamInt
import app.epistola.suite.htmx.redirect
import app.epistola.suite.htmx.templateId
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.htmx.variantId
import app.epistola.suite.i18n.Translator
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.quality.EffectiveQualityStatus
import app.epistola.suite.quality.QualityFinding
import app.epistola.suite.quality.QualityFindingPage
import app.epistola.suite.quality.QualitySeverity
import app.epistola.suite.quality.QualitySourceId
import app.epistola.suite.quality.QualitySourceRegistry
import app.epistola.suite.quality.QualitySubject
import app.epistola.suite.quality.commands.AddFindingComment
import app.epistola.suite.quality.commands.IgnoreFinding
import app.epistola.suite.quality.commands.RecordManualFinding
import app.epistola.suite.quality.commands.ResolveManualFinding
import app.epistola.suite.quality.commands.RunQualityChecks
import app.epistola.suite.quality.commands.UnignoreFindingByFinding
import app.epistola.suite.quality.queries.GetFindingComments
import app.epistola.suite.quality.queries.GetFindingsForSubject
import app.epistola.suite.quality.queries.GetQualityFinding
import app.epistola.suite.quality.queries.ListQualityFindings
import app.epistola.suite.quality.queries.QualityFindingSort
import app.epistola.suite.security.Permission
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.templates.queries.ListDocumentTemplates
import app.epistola.suite.templates.queries.variants.ListVariants
import app.epistola.suite.tenants.queries.GetTenant
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse

/**
 * The tenant-wide quality report: every finding from every source, filtered and paged, plus the
 * human half of the ledger — ignore-with-a-reason, comments, and findings raised by hand.
 *
 * Templates live in this module under `templates/quality` and merge onto the host app's classpath at
 * runtime, reusing the app's `layout/shell` chrome — the same arrangement `epistola-support-feedback`
 * uses. Visibility is gated by the **alpha** `quality` feature toggle; the nav item hides with it.
 *
 * Reads need `TEMPLATE_VIEW`, writes `TEMPLATE_EDIT` — enforced by the commands and queries
 * themselves, not re-implemented here.
 */
@Component
class QualityHandler(
    private val registry: QualitySourceRegistry,
    private val translator: Translator,
) {
    /** The editor's panel, for the version the editor has open (`letters@<draft>`), else the next one. */
    fun editorFindings(request: ServerRequest): ServerResponse {
        val variantId = request.editorVariantId() ?: return ServerResponse.badRequest().build()
        val version = request.editorVersion() ?: return ServerResponse.badRequest().build()
        return ServerResponse.ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(editorPanel(variantId, version.ref))
    }

    fun runEditorChecks(request: ServerRequest): ServerResponse {
        val variantId = request.editorVariantId() ?: return ServerResponse.badRequest().build()
        val version = request.editorVersion() ?: return ServerResponse.badRequest().build()
        // A release is read-only and never checked: it shows the checks of the draft it was.
        if (version.ref?.draft is DraftRef.Released) return ServerResponse.badRequest().build()

        val run = RunQualityChecks(variantId, catalogVersion = version.ref).execute()

        return ServerResponse.ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(
                editorPanel(variantId, version.ref).copy(
                    checks = run.sources.map { EditorSourceRun(it.sourceId.value, it.displayName, it.status.name, it.reason) },
                ),
            )
    }

    /** A catalog's findings, at `/tenants/{t}/catalogs/{catalog}/quality`: like every list, it is the catalog's. */
    fun list(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val tenant = GetTenant(tenantId.key).query() ?: return ServerResponse.notFound().build()
        val segment = request.pathCatalogSegment() ?: return ServerResponse.notFound().build()
        val filters = request.filters()
        val page = filters.toQuery(tenantId).query()

        return ServerResponse.ok().page("quality/list") {
            "pageTitle" to translator.t("ep.quality.list.page-title")
            "tenant" to tenant
            "activeNavSection" to "quality"
            // The page is inside the catalog: the shell shows that catalog's bar and nav.
            "workspaceCatalog" to segment
            "catalogSegment" to segment.value
            "stage" to KnownFeatures.metadata[KnownFeatures.QUALITY]?.stage
            "templates" to ListDocumentTemplates(tenantId, catalog = segment.catalogIn(tenantId), limit = TEMPLATE_FILTER_LIMIT, catalogVersion = null).query()
            "sources" to registry.namesFor(tenantId.key).map { (id, name) -> SourceOption(id.value, name) }
            // Which providers check this tenant's text is a tenant setting; the report links there for whoever may change it.
            "canManageSettings" to (SecurityContext.currentOrNull()?.hasPermission(tenantId.key, Permission.INTEGRATIONS_MANAGE) == true)
            findingsModel(tenantId, page, filters)
        }
    }

    fun search(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val filters = request.filters()
        val page = filters.toQuery(tenantId).query()

        return request.htmx {
            fragment("quality/list", "findings") {
                findingsModel(tenantId, page, filters)
            }
            onFullPage { redirect(listPath(tenantId.key, filters.catalog?.address)) }
        }
    }

    /** A finding, at `/tenants/{t}/catalogs/{catalog}/quality/{finding}`, in the catalog of its template. */
    fun detail(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val segment = request.pathCatalogSegment() ?: return ServerResponse.notFound().build()
        val findingKey = request.findingKey() ?: return ServerResponse.badRequest().build()
        val finding = GetQualityFinding(tenantId.key, findingKey).query()
            ?.takeIf { it.catalogAddress == segment.catalogIn(tenantId).address }
            ?: return ServerResponse.notFound().build()
        val tenant = GetTenant(tenantId.key).query()

        return ServerResponse.ok().page("quality/detail") {
            "pageTitle" to translator.t("ep.quality.detail.page-title", finding.ruleId)
            "tenant" to tenant
            "tenantId" to tenantId.key
            "activeNavSection" to "quality"
            "workspaceCatalog" to segment
            "catalogSegment" to segment.value
            "finding" to finding
            "comments" to GetFindingComments(tenantId.key, findingKey).query()
            "sourceName" to sourceNameText(finding.sourceId)
        }
    }

    fun ignore(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val findingKey = request.findingKey() ?: return ServerResponse.badRequest().build()

        val form = request.form { field("reason") { required() } }
        if (form.hasErrors()) {
            // Retargeted into the open dialog. The success path swaps the whole detail body, which
            // disposes of the dialog — so rendering the error there would put it somewhere the
            // reader can no longer see. The command validates the reason too; this is the round
            // trip that keeps the message next to the box that produced it.
            val finding = GetQualityFinding(tenantId.key, findingKey).query()
                ?: return ServerResponse.notFound().build()
            return request.htmx {
                fragment("quality/detail", "ignore-form") {
                    "tenantId" to tenantId.key
                    "catalogSegment" to finding.catalogAddress
                    "finding" to finding
                    "formData" to form.formData
                    "errors" to form.errors
                }
                retarget("#quality-ignore-dialog-body")
                reswap(HxSwap.INNER_HTML)
                status(422)
                onFullPage { redirect(detailPath(tenantId.key, finding)) }
            }
        }

        IgnoreFinding(tenantId.key, findingKey, form["reason"]).execute()
        return refreshedDetail(request, tenantId.key, findingKey)
    }

    fun unignore(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val findingKey = request.findingKey() ?: return ServerResponse.badRequest().build()

        UnignoreFindingByFinding(tenantId.key, findingKey).execute()
        return refreshedDetail(request, tenantId.key, findingKey)
    }

    /**
     * Resolve by hand. Only ever offered for a manual finding — a reconciling source's finding
     * closes when the source stops reporting it, and a Resolve button there would be a lie the next
     * source run overwrites. The command enforces the same restriction.
     */
    fun resolve(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val findingKey = request.findingKey() ?: return ServerResponse.badRequest().build()

        ResolveManualFinding(tenantId.key, findingKey).execute()
        return refreshedDetail(request, tenantId.key, findingKey)
    }

    fun addComment(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val findingKey = request.findingKey() ?: return ServerResponse.badRequest().build()

        val form = request.form { field("body") { required() } }
        // Only spaces passes the browser's `required`: say so by the box.
        if (form.hasErrors()) return request.htmx { globalFormError("quality-comment-error", translator.t("ep.quality.comments.empty")) }

        AddFindingComment(tenantId.key, findingKey, form["body"]).execute()
        val finding = GetQualityFinding(tenantId.key, findingKey).query() ?: return ServerResponse.notFound().build()

        return request.htmx {
            fragment("quality/detail", "comments-section") {
                "tenantId" to tenantId.key
                "catalogSegment" to finding.catalogAddress
                "finding" to finding
                "comments" to GetFindingComments(tenantId.key, findingKey).query()
            }
            onFullPage { redirect(detailPath(tenantId.key, finding)) }
        }
    }

    /** The form for raising a finding by hand against one of the catalog's templates, loaded into the list page's dialog. */
    fun manualForm(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val catalog = request.catalogFilter() ?: return ServerResponse.badRequest().build()

        return request.htmx {
            // Named, so the trailing variant-options fragment does not ride along into the dialog.
            fragment("quality/manual-form", "content") {
                "tenantId" to tenantId.key
                "templates" to ListDocumentTemplates(tenantId, catalog = catalog, limit = TEMPLATE_FILTER_LIMIT, catalogVersion = null).query()
                "severities" to QualitySeverity.entries
            }
            onFullPage { redirect(listPath(tenantId.key, catalog.address)) }
        }
    }

    /**
     * The variants of one template, for the manual form's second picker.
     *
     * Loaded on demand rather than shipping every template's variants with the form: that would be
     * one `ListVariants` per template just to open a dialog, and the reader picks exactly one.
     */
    fun variantOptions(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val templateRef = request.templateRef(tenantId)
            ?: return request.htmx { fragment("quality/manual-form", "variant-options") { "variants" to emptyList<Any>() } }

        return request.htmx {
            fragment("quality/manual-form", "variant-options") {
                "variants" to ListVariants(templateRef, catalogVersion = null).query()
            }
        }
    }

    /**
     * The `template` query param, as the `catalogKey/templateKey` pair it carries.
     *
     * A template key is unique only within its catalog, so the two always travel together — as a
     * value in one `<option>`, and split apart here.
     */
    private fun ServerRequest.templateFilter(): Pair<CatalogKey, TemplateKey>? {
        val raw = queryParam("template")?.takeIf { it.isNotBlank() } ?: return null
        val parts = raw.split('/', limit = 2).takeIf { it.size == 2 } ?: return null
        return runCatching { CatalogKey.of(parts[0]) to TemplateKey.of(parts[1]) }.getOrNull()
    }

    private fun ServerRequest.templateRef(tenantId: TenantId): TemplateId? {
        val (catalog, template) = templateFilter() ?: return null
        return catalogOf(tenantId, catalog)?.let { TemplateId(template, it) }
    }

    /**
     * The catalog a picker's `catalogKey` names: the page's (or partial's) catalog when it has that
     * key, else the tenant's one catalog with it (ADR 0034, section 9).
     */
    private fun ServerRequest.catalogOf(tenantId: TenantId, key: CatalogKey): CatalogId? = catalogFilter()?.takeIf { it.key == key } ?: FindCatalogsByKey(tenantId.key, key).query().only

    fun createManual(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()

        val form = request.form {
            field("template") { required() }
            field("variantKey") { required() }
            field("message") { required() }
            field("severity") { required() }
        }
        // A message of only spaces passes the browser's `required`; the other fields are pickers.
        if (form.hasErrors()) return request.htmx { globalFormError("quality-manual-error", translator.t("ep.quality.manual.incomplete")) }

        // `template` carries catalogKey/templateKey as one value; a malformed pair is a crafted
        // request, not something the form can produce.
        val parts = form["template"].split('/', limit = 2)
        if (parts.size != 2) return ServerResponse.badRequest().build()

        val variantId = runCatching {
            VariantId(
                VariantKey.of(form["variantKey"]),
                TemplateId(TemplateKey.of(parts[1]), requireNotNull(request.catalogOf(tenantId, CatalogKey.of(parts[0])))),
            )
        }.getOrNull() ?: return ServerResponse.badRequest().build()

        val severity = runCatching { QualitySeverity.valueOf(form["severity"]) }.getOrNull()
            ?: return ServerResponse.badRequest().build()

        RecordManualFinding(
            subject = QualitySubject.of(variantId),
            message = form["message"],
            severity = severity,
        ).execute()

        // HX-Redirect rather than a swap: the new finding belongs in the list only if the active
        // filters admit it, and re-running the query is the one way to know. Navigating also
        // disposes of the dialog. A 303 would be followed transparently by the XHR and the header
        // lost — the reason BackupsHandler does the same.
        return request.htmx {
            dialogRedirect(listPath(tenantId.key, parts[0]))
            onFullPage { redirect(listPath(tenantId.key, parts[0])) }
        }
    }

    /**
     * Re-reads and re-renders the detail body after a write.
     *
     * Deliberately re-queries rather than patching the model in place: `effectiveStatus` is derived
     * from a live ignore row, so the only way to render what a reader will actually see next is to
     * ask the same query the page load asks.
     */
    private fun refreshedDetail(
        request: ServerRequest,
        tenantKey: TenantKey,
        findingKey: QualityFindingKey,
    ): ServerResponse {
        val finding = GetQualityFinding(tenantKey, findingKey).query()
            ?: return ServerResponse.notFound().build()

        return request.htmx {
            fragment("quality/detail", "finding-content") {
                "tenantId" to tenantKey
                "catalogSegment" to finding.catalogAddress
                "finding" to finding
                "comments" to GetFindingComments(tenantKey, findingKey).query()
                "sourceName" to sourceNameText(finding.sourceId)
            }
            onFullPage { redirect(detailPath(tenantKey, finding)) }
        }
    }

    /** A catalog's findings; without a catalog, the catalogs, since findings are listed per catalog. */
    private fun listPath(tenantKey: TenantKey, catalog: String?): String = catalog?.let { "/tenants/${tenantKey.value}/catalogs/$it/quality" } ?: "/tenants/${tenantKey.value}/catalogs"

    private fun detailPath(tenantKey: TenantKey, finding: QualityFinding): String = "/tenants/${tenantKey.value}/catalogs/${finding.catalogAddress}/quality/${finding.key.value}"

    /** The catalog a page is in, from its path (`/catalogs/{catalogId}/quality…`). */
    private fun ServerRequest.pathCatalogSegment(): CatalogSegment? = pathVariables()["catalogId"]?.let { runCatching { catalogSegment() }.getOrNull() }

    /** The catalog the findings are of: the page's, or for a partial its `catalog` parameter. */
    private fun ServerRequest.catalogFilter(): CatalogId? = runCatching { catalogParam()?.catalogIn(tenantId()) }.getOrNull()

    /**
     * A source's human name, falling back to its id.
     *
     * The fallback is the normal case for a remote source, not an edge case: findings outlive the
     * source that made them and a remote checker has no bean here at all, so there is frequently no
     * `displayName` to look up. Showing the raw id beats showing nothing.
     */
    private fun sourceNameText(sourceId: QualitySourceId): UiText = when (sourceId) {
        QualitySourceId.MANUAL -> UiText("ep.quality.source.manual")
        else -> UiText.verbatim(registry.displayName(sourceId) ?: sourceId.value)
    }

    /** [sourceNameText] as text, for the JSON the editor panel reads: the script cannot resolve a [UiText]. */
    private fun sourceName(sourceId: QualitySourceId): String = when (sourceId) {
        QualitySourceId.MANUAL -> translator.t("ep.quality.source.manual")
        else -> registry.displayName(sourceId) ?: sourceId.value
    }

    private fun ServerRequest.findingKey(): QualityFindingKey? = pathId("findingId") { runCatching { QualityFindingKey.of(it) }.getOrNull() }

    private fun ServerRequest.editorVariantId(): VariantId? {
        val tenantId = tenantId()
        val templateId = templateId(tenantId) ?: return null
        return variantId(templateId)
    }

    /** The version in the editor's path, `null` inside for the next one; null when the path names no version. */
    private fun ServerRequest.editorVersion(): EditorVersion? = runCatching { EditorVersion(catalogSegment().ref(tenantId().key)) }.getOrNull()

    private data class EditorVersion(val ref: CatalogReleaseRef?)

    private fun editorPanel(variantId: VariantId, version: CatalogReleaseRef?): EditorQualityPanel {
        val subjectFindings = GetFindingsForSubject(
            catalog = variantId.catalogId,
            templateKey = variantId.templateKey,
            variantKey = variantId.key.value,
            catalogVersion = version,
        ).query()
        val findings = subjectFindings.findings.map { finding ->
            EditorQualityFinding(
                id = finding.key.value.toString(),
                sourceId = finding.sourceId.value,
                sourceName = sourceName(finding.sourceId),
                ruleId = finding.ruleId,
                severity = finding.severity.name,
                status = finding.effectiveStatus.name,
                message = finding.message,
                nodeIds = finding.nodeIds,
                primaryNodeId = finding.primaryNodeId,
                path = finding.path,
                docsUrl = finding.docsUrl,
                stale = finding.outdated,
                commentCount = finding.commentCount,
                quote = finding.context.path("quote").takeIf { it.isString }?.asString(),
                suggestions = finding.context.path("suggestions").toList().map { it.asString("") },
            )
        }

        return EditorQualityPanel(
            currentInputKey = subjectFindings.currentInputKey,
            findings = findings,
            openCount = findings.count { it.status == EffectiveQualityStatus.OPEN.name },
            staleCount = findings.count { it.stale },
        )
    }

    /**
     * Absent means OPEN, empty means all.
     *
     * The report defaults to what is actionable — opening on a wall of resolved findings would bury
     * the ones a reader can do something about. Seeing everything stays available, but as a choice
     * the reader makes (the "All" option submits `status=`), which is why absent and empty must mean
     * different things here rather than collapsing into one null.
     */
    private fun ServerRequest.statusFilter(): EffectiveQualityStatus? {
        val raw = queryParam("status") ?: return EffectiveQualityStatus.OPEN
        return raw.toEnumOrNull()
    }

    private fun ServerRequest.filters(): QualityFilters {
        val catalogParam = catalogFilter()

        // The template filter carries `catalogKey/templateKey` and sets *both* query filters — a
        // template key is unique only within its catalog, so filtering on the key alone would also
        // match a same-named template elsewhere.
        //
        // A template from a different catalog than the one selected is **stale**, not a conflict:
        // it is the selection the picker was holding when the catalog changed underneath it, and
        // the browser sends it with that very request. Dropping it here is what stops the rows
        // being filtered by a template the reader can no longer see in the picker.
        val template = templateFilter()?.takeIf { catalogParam == null || it.first == catalogParam.key }

        return QualityFilters(
            catalog = catalogParam ?: template?.first?.let { FindCatalogsByKey(tenantId().key, it).query().only },
            // The version the page is of (`letters@<draft>`, a release), else the catalog's next.
            version = catalogParam?.let { runCatching { catalogParam()?.ref(tenantId().key) }.getOrNull() },
            templateKey = template?.second,
            sourceId = queryParam("source")?.takeIf { it.isNotBlank() }?.let { QualitySourceId(it) },
            severity = queryParam("severity").toEnumOrNull<QualitySeverity>(),
            status = statusFilter(),
            searchTerm = queryParam("q")?.takeIf { it.isNotBlank() },
            sort = QualityFindingSort.fromParam(queryParam("sort")),
            descending = queryParam("dir")?.let { it == "desc" }
                ?: QualityFindingSort.fromParam(queryParam("sort")).defaultDescending,
            page = queryParamInt("page", 1).coerceAtLeast(1),
        )
    }

    private companion object {
        /**
         * The template filter's dropdown. It populates a picker, so a tenant beyond
         * this many templates gets a truncated *filter list*, never a truncated report — the report
         * itself pages in SQL over everything.
         */
        const val TEMPLATE_FILTER_LIMIT = 500
        const val PAGE_SIZE = 50
    }

    /**
     * Each finding's template by its name, as every other list names templates, keyed by the
     * finding's key: the rows showed the template's key. One read per catalog on the page; a
     * template no longer there keeps its key.
     */
    private fun templateNames(tenantId: TenantId, findings: List<QualityFinding>): Map<String, String> {
        val byCatalog = findings.groupBy { CatalogId(it.catalogNamespace, it.catalogKey, tenantId) }
        return byCatalog.flatMap { (catalog, inCatalog) ->
            val names = ListDocumentTemplates(tenantId, catalog = catalog, limit = TEMPLATE_FILTER_LIMIT, catalogVersion = null).query()
                .associate { it.id to it.name }
            inCatalog.map { f -> f.key.value.toString() to (names[f.templateKey] ?: f.templateKey.value) }
        }.toMap()
    }

    /**
     * The model the list page and its HTMX fragment share, so a filter added in one cannot go
     * missing from the other.
     *
     * A [ModelBuilder] extension rather than a `Map` the callers merge: the DSL takes entries only
     * through its `infix String.to`, and routing a map through it invites the silent fall-through to
     * `kotlin.to` that [ModelBuilder]'s own KDoc warns about — where the pair is discarded as an
     * expression-statement and the key never reaches the model, with no signal at all.
     */
    private fun ModelBuilder.findingsModel(
        tenantId: TenantId,
        page: QualityFindingPage,
        filters: QualityFilters,
    ) {
        // Ceiling division; an empty report is still page 1 of 1 rather than 1 of 0.
        val totalPages = if (page.total == 0) 1 else (page.total + PAGE_SIZE - 1) / PAGE_SIZE

        "tenantId" to tenantId.key
        "findings" to page.items
        "templateNames" to templateNames(tenantId, page.items)
        "total" to page.total
        "page" to filters.page
        "totalPages" to totalPages
        "hasPrev" to (filters.page > 1)
        "hasNext" to (filters.page < totalPages)
        "prevPage" to (filters.page - 1)
        "nextPage" to (filters.page + 1)
        "severities" to QualitySeverity.entries
        "statuses" to EffectiveQualityStatus.entries
        "selectedSeverity" to filters.severity
        "selectedStatus" to filters.status
        "selectedSource" to filters.sourceId?.value
        // With the version, so every filter request reads the version the page is of.
        "selectedCatalog" to filters.catalog?.let { catalog -> filters.version?.let { "${catalog.address}@${it.draft}" } ?: catalog.address }
        // Round-trips the same `catalogKey/templateKey` the option carries, so the picker
        // re-selects after a swap.
        "selectedTemplate" to filters.selectedTemplateValue()
        "searchTerm" to filters.searchTerm
        "sort" to filters.sort.param
        "sortDir" to if (filters.descending) "desc" else "asc"
    }

    /** A source the reader can filter by. A pair would render as `getFirst()`/`getSecond()`. */
    data class SourceOption(
        val id: String,
        val name: String,
    )

    data class EditorQualityPanel(
        /** The variant's input key in the version the editor has open (ADR 0044); null when it holds none. */
        val currentInputKey: String?,
        val findings: List<EditorQualityFinding>,
        val openCount: Int,
        val staleCount: Int,
        /** What each source did, after "Check now"; null when the panel was only read. */
        val checks: List<EditorSourceRun>? = null,
    )

    /** One source of a "Check now": whether it checked, was skipped or failed, and why. */
    data class EditorSourceRun(
        val sourceId: String,
        val sourceName: String,
        val status: String,
        val reason: String?,
    )

    data class EditorQualityFinding(
        val id: String,
        val sourceId: String,
        val sourceName: String,
        val ruleId: String,
        val severity: String,
        val status: String,
        val message: String,
        val nodeIds: List<String>,
        val primaryNodeId: String?,
        val path: String?,
        val docsUrl: String?,
        val stale: Boolean,
        val commentCount: Int,
        /** The flagged text, for a language finding; null for a finding about an element as a whole. */
        val quote: String? = null,
        /** Replacements a language checker suggests for [quote]; the author applies one, nothing is applied for them. */
        val suggestions: List<String> = emptyList(),
    )

    private data class QualityFilters(
        val catalog: CatalogId?,
        val version: CatalogReleaseRef?,
        val templateKey: TemplateKey?,
        val sourceId: QualitySourceId?,
        val severity: QualitySeverity?,
        val status: EffectiveQualityStatus?,
        val searchTerm: String?,
        val sort: QualityFindingSort,
        val descending: Boolean,
        val page: Int,
    ) {
        /** The `catalogKey/templateKey` value the picker's option carries, so it re-selects. */
        fun selectedTemplateValue(): String? = templateKey?.let { "${catalog?.key?.value}/${it.value}" }

        fun toQuery(tenantId: TenantId) = ListQualityFindings(
            tenantKey = tenantId.key,
            catalog = catalog,
            catalogVersion = version,
            templateKey = templateKey,
            sourceId = sourceId,
            severity = severity,
            status = status,
            searchTerm = searchTerm,
            sort = sort,
            descending = descending,
            limit = PAGE_SIZE,
            offset = (page - 1) * PAGE_SIZE,
        )
    }
}

/** An unrecognised filter value means "no filter", never a 500 — query strings are user input. */
private inline fun <reified T : Enum<T>> String?.toEnumOrNull(): T? = this?.takeIf { it.isNotBlank() }?.let { runCatching { enumValueOf<T>(it) }.getOrNull() }

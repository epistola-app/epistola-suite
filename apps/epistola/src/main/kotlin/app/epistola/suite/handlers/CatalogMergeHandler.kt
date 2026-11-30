// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.catalog.CatalogReadOnlyException
import app.epistola.suite.catalog.merge.DraftMergePreview
import app.epistola.suite.catalog.merge.GetDraftMergeSides
import app.epistola.suite.catalog.merge.MergeBaseMissingException
import app.epistola.suite.catalog.merge.MergeChange
import app.epistola.suite.catalog.merge.MergeConflictsUnresolvedException
import app.epistola.suite.catalog.merge.MergeEntryNotFoundException
import app.epistola.suite.catalog.merge.MergeNotApplicableException
import app.epistola.suite.catalog.merge.MergeOutcome
import app.epistola.suite.catalog.merge.MergePreviewOutdatedException
import app.epistola.suite.catalog.merge.MergeRefusedException
import app.epistola.suite.catalog.merge.MergeReleaseIntoDraft
import app.epistola.suite.catalog.merge.MergeResolution
import app.epistola.suite.catalog.merge.MergeResource
import app.epistola.suite.catalog.merge.PreviewDraftMerge
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.htmx.CatalogSegment
import app.epistola.suite.htmx.FormData
import app.epistola.suite.htmx.ModelBuilder
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalogSegment
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.requirePermission
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import tools.jackson.databind.ObjectMapper

/**
 * One resource of the merge dialog, in words: what it is called, what kind it is, and what the
 * merge does with it. [field] is the radio group's name for a conflict.
 */
data class MergeRowView(
    val contentKey: String,
    val kind: UiText,
    val name: String,
    /** What happened to it, as a short sentence (`Changed in v1.1.0`). */
    val what: UiText,
    /** For a conflict, the choice that takes the published version's side, in words. */
    val takeLabel: UiText? = null,
    /** For a conflict, the choice that keeps the draft's side, in words. */
    val keepLabel: UiText? = null,
    /**
     * The other rows it goes with, in words (`shared (Dependency)`): what its values refer to that
     * the merge also changes ([MergeResource.needs]), so both are chosen with each other in view.
     */
    val goesWith: List<UiText> = emptyList(),
) {
    val field: String get() = "${CatalogMergeHandler.RESOLUTION_PREFIX}$contentKey]"
}

/** One side of a conflict as the merge dialog compares it: what it is called, and its content as formatted JSON, or null. */
data class MergeSideView(val label: UiText, val json: String?, val testId: String)

/**
 * Merging a published version into the draft a page works in (ADR 0032, section 5; alpha), from
 * the releases a draft lacks on its page and the catalog's page (`catalogs/behind.html`). The
 * dialog previews what merging does per resource ([PreviewDraftMerge]) and asks a side for each
 * conflict; submitting runs [MergeReleaseIntoDraft]. A conflict can be compared on its three sides
 * ([GetDraftMergeSides]), read-only: combining them is for MCP and REST, as merged content.
 */
@Component
class CatalogMergeHandler(private val objectMapper: ObjectMapper) {

    /** `GET /{catalogId}/merge?release=1.1.0`: the preview, as a dialog. */
    fun mergeDialog(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        // Merging changes the draft's content: the dialog is offered to whoever may do that (E9).
        requirePermission(tenantId.key, Permission.TEMPLATE_EDIT)
        val segment = request.catalogSegment()
        val release = request.param("release").orElse("").trim()
        if (release.isEmpty()) return ServerResponse.badRequest().build()
        val preview = PreviewDraftMerge(segment.catalogIn(tenantId.key), release, segment.ref(tenantId.key)).query()
        return request.htmx {
            fragment("catalogs/merge", "merge-dialog") {
                mergeModel(tenantId, segment, preview, choices = emptyMap(), error = null)
            }
            onFullPage { redirect(CatalogPages.draft(tenantId, segment)) }
        }
    }

    /**
     * `GET /{catalogId}/merge/sides?release=1.1.0&entry=theme/brand`: one conflict of the dialog on its
     * three sides, the release both come from, the draft's and the release's, as formatted JSON.
     */
    fun mergeSides(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.CATALOG_VIEW)
        val segment = request.catalogSegment()
        val release = request.param("release").orElse("").trim()
        val entry = request.param("entry").orElse("").trim()
        if (release.isEmpty() || entry.isEmpty()) return ServerResponse.badRequest().build()
        val sides = try {
            GetDraftMergeSides(segment.catalogIn(tenantId.key), release, entry, segment.ref(tenantId.key)).query()
        } catch (e: MergeEntryNotFoundException) {
            return ServerResponse.notFound().build()
        } catch (e: MergeBaseMissingException) {
            return ServerResponse.status(409).build()
        }
        val pretty = objectMapper.writerWithDefaultPrettyPrinter()
        return request.htmx {
            fragment("catalogs/merge", "merge-compare") {
                "sides" to listOf(
                    MergeSideView(sides.mergeBase?.let { UiText("ep.app.catalog-pages.merge-both-started-version", it) } ?: UiText("ep.app.catalog-pages.merge-both-started"), sides.base?.let(pretty::writeValueAsString), "catalog-merge-compare-base"),
                    MergeSideView(UiText("ep.app.catalog-pages.merge-yours"), sides.draft?.let(pretty::writeValueAsString), "catalog-merge-compare-draft"),
                    MergeSideView(UiText("ep.app.catalog-pages.merge-release-side", release), sides.release?.let(pretty::writeValueAsString), "catalog-merge-compare-release"),
                )
            }
            onFullPage { redirect(CatalogPages.draft(tenantId, segment)) }
        }
    }

    /**
     * `POST /{catalogId}/merge` with `release`, the preview's `token`, and, per conflict,
     * `resolution[<type>/<key>]` set to `OURS` or `THEIRS`. On success lands on the draft's page,
     * which no longer lists the version as missing; a refusal shows the dialog again with why, and the
     * choices already made. When the draft or the release changed since the dialog was opened, the
     * merge is refused and the dialog shows the merge as it is now.
     */
    fun merge(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.TEMPLATE_EDIT)
        val segment = request.catalogSegment()
        val release = request.param("release").orElse("").trim()
        if (release.isEmpty()) return ServerResponse.badRequest().build()
        val choices = resolutions(request)
        val token = request.param("token").orElse("").trim().ifEmpty { null }

        fun reRender(message: UiText): ServerResponse {
            val preview = PreviewDraftMerge(segment.catalogIn(tenantId.key), release, segment.ref(tenantId.key)).query()
            return request.htmx {
                dialogFieldErrors(
                    template = "catalogs/merge",
                    fragmentName = "merge-form",
                    formTarget = "#catalog-merge-form",
                    formData = FormData(emptyMap(), mapOf("merge" to UiText.verbatim(""))),
                ) {
                    mergeModel(tenantId, segment, preview, choices, error = message)
                }
                onFullPage { redirect(CatalogPages.draft(tenantId, segment)) }
            }
        }

        try {
            MergeReleaseIntoDraft(segment.catalogIn(tenantId.key), release, choices, segment.ref(tenantId.key), expectedToken = token).execute()
        } catch (e: MergePreviewOutdatedException) {
            return reRender(UiText("ep.app.catalog-pages.merge-outdated", release))
        } catch (e: MergeConflictsUnresolvedException) {
            return reRender(
                if (e.conflicts.size == 1) UiText("ep.app.catalog-pages.merge-choose-one") else UiText("ep.app.catalog-pages.merge-choose-many", e.conflicts.size),
            )
        } catch (e: MergeBaseMissingException) {
            return reRender(e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.catalog-pages.merge-base-missing"))
        } catch (e: MergeRefusedException) {
            return reRender(UiText.verbatim(e.message))
        } catch (e: MergeNotApplicableException) {
            return reRender(UiText.verbatim(e.message))
        } catch (e: CatalogReadOnlyException) {
            return reRender(e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.catalog-pages.merge-read-only"))
        }

        // The draft's own page, rebuilt: what was taken shows among its changes, and the version is
        // no longer listed as missing. It names the release merged, so the page can ask about
        // catalogs the merge left unused.
        val draftPage = CatalogPages.draft(tenantId, segment) + "?merged=" + java.net.URLEncoder.encode(release, Charsets.UTF_8)
        return request.htmx {
            dialogLocation(draftPage)
            onFullPage { redirect(draftPage) }
        }
    }

    /** The side chosen per conflict, from `resolution[<type>/<key>]` fields; anything else is ignored. */
    private fun resolutions(request: ServerRequest): Map<String, MergeResolution> = request.params().entries
        .filter { (name, _) -> name.startsWith(RESOLUTION_PREFIX) && name.endsWith("]") && name.length > RESOLUTION_PREFIX.length + 1 }
        .mapNotNull { (name, values) ->
            val side = MergeResolution.SIDES.firstOrNull { it.wire == values.firstOrNull()?.trim() } ?: return@mapNotNull null
            name.removePrefix(RESOLUTION_PREFIX).removeSuffix("]") to side
        }
        .toMap()

    private fun ModelBuilder.mergeModel(
        tenantId: TenantId,
        segment: CatalogSegment,
        preview: DraftMergePreview,
        choices: Map<String, MergeResolution>,
        error: UiText?,
    ) {
        val release = "v${preview.release}"
        val words = preview.resources.associate { Pair(it.contentKey, UiText("ep.app.catalog-pages.goes-with-item", it.name ?: it.key, CatalogReleaseReadiness.typeLabel(it.type))) }
        fun rowOf(resource: MergeResource, what: UiText) = row(resource, what, resource.needs.mapNotNull(words::get))
        "tenantId" to tenantId.key
        "catalogId" to segment.value
        "preview" to preview
        "releaseLabel" to release
        "taken" to preview.taken.map { rowOf(it, theirsWords(it.theirs, release)) }
        "kept" to preview.resources.filter { it.outcome == MergeOutcome.OURS }.map { rowOf(it, oursWords(it.ours)) }
        "conflicts" to preview.conflicts.map { conflict ->
            // Moved rather than removed (ADR 0042): the release's change belongs where it went.
            val moved = conflict.movedTo
            if (moved != null) {
                rowOf(conflict, UiText("ep.app.catalog-pages.merge-moved", moved.catalogKey, moved.key, changeWord(conflict.theirs), release)).copy(
                    keepLabel = UiText("ep.app.catalog-pages.merge-leave-in", moved.catalogKey),
                    takeLabel = if (conflict.theirs == MergeChange.REMOVED) UiText("ep.app.catalog-pages.merge-remove-as", release) else UiText("ep.app.catalog-pages.merge-bring-back", release),
                )
            } else {
                rowOf(conflict, UiText("ep.app.catalog-pages.merge-conflict-sentence", oursWords(conflict.ours), changeWord(conflict.theirs), release)).copy(
                    keepLabel = if (conflict.ours == MergeChange.REMOVED) UiText("ep.app.catalog-pages.merge-keep-removed") else UiText("ep.app.catalog-pages.merge-keep-yours"),
                    takeLabel = if (conflict.theirs == MergeChange.REMOVED) UiText("ep.app.catalog-pages.merge-remove-as", release) else UiText("ep.app.catalog-pages.merge-take", release),
                )
            }
        }
        "untouchedCount" to preview.resources.count { it.outcome == MergeOutcome.UNCHANGED || it.outcome == MergeOutcome.SAME }
        // By field name, as the radios are named: SpEL reads a plain map most simply.
        "choices" to LinkedHashMap(choices.entries.associate { (key, side) -> Pair("$RESOLUTION_PREFIX$key]", side.wire) })
        "mergeError" to error
    }

    private fun row(resource: MergeResource, what: UiText, goesWith: List<UiText>) = MergeRowView(
        contentKey = resource.contentKey,
        kind = CatalogReleaseReadiness.typeLabel(resource.type),
        name = resource.name ?: resource.key,
        what = what,
        goesWith = goesWith,
    )

    private fun theirsWords(change: MergeChange?, release: String): UiText = when (change) {
        MergeChange.ADDED -> UiText("ep.app.catalog-pages.merge-added-in", release)
        MergeChange.REMOVED -> UiText("ep.app.catalog-pages.merge-removed-in", release)
        else -> UiText("ep.app.catalog-pages.merge-changed-in", release)
    }

    private fun oursWords(change: MergeChange?): UiText = when (change) {
        MergeChange.ADDED -> UiText("ep.app.catalog-pages.merge-you-added")
        MergeChange.REMOVED -> UiText("ep.app.catalog-pages.merge-you-removed")
        else -> UiText("ep.app.catalog-pages.merge-you-changed")
    }

    private fun changeWord(change: MergeChange?): UiText = when (change) {
        MergeChange.ADDED -> UiText("ep.app.catalog-pages.merge-word-added")
        MergeChange.REMOVED -> UiText("ep.app.catalog-pages.merge-word-removed")
        else -> UiText("ep.app.catalog-pages.merge-word-changed")
    }

    companion object {
        /** A conflict's form field is `resolution[<type>/<key>]`. */
        const val RESOLUTION_PREFIX = "resolution["
    }
}

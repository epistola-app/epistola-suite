// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.api.v1.toUiValidationProblemBody
import app.epistola.suite.catalog.commands.DeclareCatalogDependency
import app.epistola.suite.catalog.commands.DeclaredCatalogDependency
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.RemoveUnusedCatalogDependencies
import app.epistola.suite.catalog.commands.UpdateCatalogDependencies
import app.epistola.suite.catalog.commands.UpgradeCatalogDependencies
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.queries.ListCatalogDependencies
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.catalog.releases.CatalogReleaseIsReleasedException
import app.epistola.suite.catalog.releases.CatalogReleaseNotFoundException
import app.epistola.suite.catalog.releases.GetCatalogDraft
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.htmx.CatalogSegment
import app.epistola.suite.htmx.FormData
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalogNamed
import app.epistola.suite.htmx.catalogSegment
import app.epistola.suite.htmx.form
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.requirePermission
import app.epistola.suite.validation.ValidationException
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse

/** One row of the dependency dialog: the catalog chosen (`registry~namespace/key`) and its range. */
data class DependencyRowView(val catalog: String, val version: String)

/** A catalog the dependency dialog offers. */
data class DependencyOptionView(val value: String, val label: String)

/**
 * The actions that prepare the next release of a catalog that can be changed here, from its page's "Next release"
 * section (`catalogs/next-release.html`): marking everything ready and declaring the catalogs it
 * depends on. Releasing itself is [CatalogHandler.release]; a draft is numbered when it is released.
 */
@Component
class CatalogReleaseHandler {

    /** `POST /{catalogId}/ready`: marks every changed resource ready; a refusal is shown in the section. */
    fun markReady(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val segment = request.catalogSegment()
        val error = try {
            MarkCatalogReady(segment.catalogIn(tenantId.key), catalogVersion = segment.ref(tenantId.key)).execute()
            null
        } catch (e: ValidationException) {
            UiText.error(e)
        }
        return nextRelease(request, tenantId, segment, error)
    }

    // ── Dependencies ───────────────────────────────────────────────────────

    fun dependenciesForm(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.TEMPLATE_EDIT)
        val segment = request.catalogSegment()
        val rows = ListCatalogDependencies(segment.catalogIn(tenantId.key), catalogVersion = segment.ref(tenantId.key)).query()
            .map { DependencyRowView("${it.registry}~${it.namespace}/${it.catalogKey}", it.releaseVersion.orEmpty()) }
        return request.htmx {
            fragment("catalogs/next-release", "dependencies-dialog") {
                dependenciesModel(tenantId, segment, rows)
            }
            onFullPage { redirect(browseUrl(tenantId, segment)) }
        }
    }

    /**
     * `POST /{catalogId}/dependencies` with repeated `catalog` (`registry~namespace/key`) and
     * `version` (an exact release) fields, in order. A row without a catalog is dropped; a row
     * without a release pins the catalog's highest release, or builds on its next version when it has
     * none yet.
     */
    fun updateDependencies(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.TEMPLATE_EDIT)
        val segment = request.catalogSegment()

        val catalogs = request.params()["catalog"].orEmpty()
        val versions = request.params()["version"].orEmpty()
        val rows = catalogs.mapIndexed { index, catalog -> DependencyRowView(catalog.trim(), versions.getOrNull(index)?.trim().orEmpty()) }
        // Which submitted row each declaration came from, so an error lands on the row it is about.
        val declared = rows.withIndex().filter { it.value.catalog.isNotEmpty() }

        fun reRender(errors: Map<String, UiText>): ServerResponse = request.htmx {
            dialogFieldErrors(
                template = "catalogs/next-release",
                fragmentName = "dependencies-form",
                formTarget = "#catalog-dependencies-form",
                formData = FormData(emptyMap(), errors),
            ) {
                dependenciesModel(tenantId, segment, rows, withBlankRow = false)
            }
            onFullPage { redirect(browseUrl(tenantId, segment)) }
        }

        val dependencies = declared.map { (index, row) ->
            parseDependency(tenantId, row) ?: return reRender(mapOf("dependencies[$index]" to UiText("ep.app.catalog-release-handler.choose-a-catalog-from-the-list")))
        }

        try {
            UpdateCatalogDependencies(segment.catalogIn(tenantId.key), dependencies, catalogVersion = segment.ref(tenantId.key)).execute()
        } catch (e: ValidationException) {
            // `dependencies[i]…` names the i-th declaration; show it on the row it came from.
            val declarationIndex = Regex("""^dependencies\[(\d+)]""").find(e.field)?.groupValues?.get(1)?.toIntOrNull()
            val rowIndex = declarationIndex?.let { declared.getOrNull(it)?.index }
            return if (rowIndex != null) {
                reRender(mapOf("dependencies[$rowIndex]" to UiText.error(e)))
            } else {
                request.htmx {
                    dialogFormError("catalog-dependencies-error", UiText.error(e))
                    onFullPage { redirect(browseUrl(tenantId, segment)) }
                }
            }
        }

        // Back on the Dependencies page, which now lists what was declared.
        val dependenciesPage = "/tenants/${tenantId.key}/catalogs/${segment.value}/dependencies"
        return request.htmx {
            dialogLocation(dependenciesPage)
            onFullPage { redirect(dependenciesPage) }
        }
    }

    /** `POST /{catalogId}/dependencies/upgrade`: moves every pin to the highest release. */
    fun upgradeDependencies(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val segment = request.catalogSegment()
        val error = try {
            UpgradeCatalogDependencies(segment.catalogIn(tenantId.key), catalogVersion = segment.ref(tenantId.key)).execute()
            null
        } catch (e: ValidationException) {
            UiText.error(e)
        }
        return nextRelease(request, tenantId, segment, error)
    }

    /**
     * `POST /{catalogId}/dependencies/declare`: declares the catalog `dependency` names (`acme/shared`)
     * in this draft, the step a picker confirms before one of that catalog's resources is used. JSON for
     * the script that asked: the aliases declared (none when it was declared already), or the refusal
     * as a problem.
     */
    fun declareDependency(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val segment = request.catalogSegment()
        val dependency = request.param("dependency").orElse(null)?.let { catalogNamed(tenantId, it) }
            ?: return ServerResponse.badRequest().build()
        return try {
            val added = DeclareCatalogDependency(segment.catalogIn(tenantId), dependency, catalogVersion = segment.ref(tenantId.key)).execute()
            ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).body(mapOf("declared" to added.map { it.alias }))
        } catch (e: ValidationException) {
            ServerResponse.badRequest().contentType(MediaType.APPLICATION_PROBLEM_JSON).body(e.toUiValidationProblemBody(request.servletRequest()))
        }
    }

    /**
     * `POST /{catalogId}/dependencies/remove-unused`: removes the declarations (`alias`) the draft page
     * offered after a merge, then shows the draft page again without the question. One used again by
     * now is refused, and the next-release section says so.
     */
    fun removeUnusedDependencies(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.TEMPLATE_EDIT)
        val segment = request.catalogSegment()
        val aliases = request.params()["alias"].orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
        try {
            RemoveUnusedCatalogDependencies(segment.catalogIn(tenantId.key), aliases, catalogVersion = segment.ref(tenantId.key)).execute()
        } catch (e: ValidationException) {
            return nextRelease(request, tenantId, segment, UiText.error(e))
        }
        val draftPage = CatalogPages.draft(tenantId, segment)
        return request.htmx {
            dialogLocation(draftPage)
            onFullPage { redirect(draftPage) }
        }
    }

    private fun parseDependency(tenantId: TenantId, row: DependencyRowView): DeclaredCatalogDependency? {
        val registry = row.catalog.substringBefore('~', "").ifEmpty { return null }
        val rest = row.catalog.substringAfter('~', "")
        val namespace = rest.substringBefore('/', "").ifEmpty { return null }
        val key = rest.substringAfter('/', "").ifEmpty { return null }
        row.version.takeIf { it.isNotEmpty() }?.let { return DeclaredCatalogDependency(registry, namespace, key, releaseVersion = it) }
        // No release named: its highest, or its next version while it has none (contract ADR 0002).
        val target = runCatching { CatalogKey.of(key) }.getOrNull()?.let { GetCatalog(app.epistola.suite.common.ids.CatalogId(namespace, it, tenantId)).query() } ?: return DeclaredCatalogDependency(registry, namespace, key, releaseVersion = "")
        // Released here or received, whichever is higher (ADR 0032).
        val highest = target.latestReleaseVersion
        if (highest != null) return DeclaredCatalogDependency(registry, namespace, key, releaseVersion = highest)
        val next = GetCatalogDraft(target.catalogId).query()
        return DeclaredCatalogDependency(registry, namespace, key, releaseVersion = if (next == null) "" else null, versionId = next?.versionId)
    }

    private fun app.epistola.suite.htmx.ModelBuilder.dependenciesModel(
        tenantId: TenantId,
        segment: CatalogSegment,
        rows: List<DependencyRowView>,
        withBlankRow: Boolean = true,
    ) {
        val options = ListCatalogs(tenantId.key).query()
            .filter { it.id != segment.key }
            .map { DependencyOptionView("${it.registry}~${it.namespace}/${it.id.value}", "${it.name} (${it.namespace}/${it.id.value})") }
        "tenantId" to tenantId.key
        "catalogId" to segment.value
        "rows" to if (withBlankRow || rows.isEmpty()) rows + DependencyRowView("", "") else rows
        "dependencyOptions" to options
    }

    // ── Shared ─────────────────────────────────────────────────────────────

    private fun nextRelease(request: ServerRequest, tenantId: TenantId, segment: CatalogSegment, error: UiText?): ServerResponse = request.htmx {
        fragment("catalogs/next-release", "next-release") {
            nextReleaseModel(tenantId, segment)
            if (error != null) "nextReleaseError" to error
        }
        onFullPage { redirect(browseUrl(tenantId, segment)) }
    }

    private fun app.epistola.suite.htmx.ModelBuilder.nextReleaseModel(tenantId: TenantId, segment: CatalogSegment) {
        "tenantId" to tenantId.key
        "catalogId" to segment.value
        "readiness" to CatalogReleaseReadiness.of(drafts(tenantId, segment))
    }

    private fun drafts(tenantId: TenantId, segment: CatalogSegment): CatalogDraftBar = CatalogDraftBar.of(tenantId.key, segment) { browseUrl(tenantId, it) }

    private fun draftVersion(tenantId: TenantId, segment: CatalogSegment): String? = drafts(tenantId, segment).chosen?.version

    private fun browseUrl(tenantId: TenantId, segment: CatalogSegment) = CatalogPages.draft(tenantId, segment)
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.catalog.Catalog
import app.epistola.suite.catalog.queries.CatalogEditabilities
import app.epistola.suite.catalog.queries.ListCatalogEditability
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.catalog.queries.ListRecentCatalogs
import app.epistola.suite.catalog.releases.CatalogDraft
import app.epistola.suite.catalog.system.SYSTEM_CATALOG_KEY
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.queries.ResolveAvailableFeatures
import app.epistola.suite.htmx.CatalogSegment
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.nav.NavModel
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Component

/**
 * Builds the [Workspace] for a full page: which place the page is in, and the bar and nav for it.
 *
 * The catalog someone was last in is kept in their session, so a page outside any catalog can offer
 * the way back to it, and so are the few catalogs they opened last, which the catalog switcher lists
 * when a tenant has more catalogs than fit. Both are written only when they change; sessions are
 * stored in the database.
 */
@Component
class WorkspaceBuilder {

    fun build(
        tenantKey: TenantKey,
        tenantName: String,
        auth: AuthContext,
        model: Map<String, Any?>,
        request: HttpServletRequest,
        path: String,
        nav: NavModel,
    ): Workspace {
        // A page in a catalog passes its draft bar; a feature module, which cannot build one, the
        // catalog it shows as `workspaceCatalog`.
        val bar = model["draftBar"] as? CatalogDraftBar
            ?: (model["workspaceCatalog"] as? CatalogSegment)?.let { segment ->
                runCatching { CatalogDraftBar.of(tenantKey, segment) { VersionSwitch.samePage(path, tenantKey.value, it) ?: "$path?catalog=${it.value}" } }.getOrNull()
            }
        // One read of which catalogs can be changed here, for both lists.
        val editability by lazy { ListCatalogEditability(tenantKey).query() }
        val all by lazy { ListCatalogs(tenantKey).query() }

        // Each catalog by its address (ADR 0034, section 9).
        fun link(catalog: Catalog): CatalogLink = catalogLink(tenantKey, catalog, editability, current = bar != null && catalog.address == bar.segment.address)
        val recent = if (auth.has(Permission.CATALOG_VIEW)) {
            ListRecentCatalogs(tenantKey).query().map(::link)
        } else {
            emptyList()
        }
        val everyCatalog = if (auth.has(Permission.CATALOG_VIEW)) {
            all
                .filter { it.id != SYSTEM_CATALOG_KEY }
                .map(::link)
                .sortedWith(compareBy({ !it.editable }, { it.name.lowercase() }))
        } else {
            emptyList()
        }
        // The one someone is in goes to the front of the catalogs they opened last.
        val opened = everyCatalog.firstOrNull { it.current }
            ?.let { rememberOpened(request, tenantKey, it.key) }
            ?: recallOpened(request, tenantKey)
        val catalogs = switcherCatalogs(everyCatalog, opened, recent.map { it.key })

        if (bar != null) {
            val features = ResolveAvailableFeatures(tenantKey).query()
            val scope = scope(bar, model["workspaceVersion"] as? String, path, { auth.has(it) }, features[KnownFeatures.QUALITY] == true, features[KnownFeatures.STANDARD_TEXTS] == true)
            remember(request, tenantKey, BackTarget(path + (request.queryString?.let { "?$it" } ?: ""), scope.name, bar.draftTitle.takeIf { scope.sideWork }))
            return Workspace(tenantKey, tenantName, catalogs, recent, scope, back = null, section = null)
        }
        // The active nav item names the page; a page no item leads to (Help) names itself.
        val section = nav.groups.flatMap { it.items }.firstOrNull { it.active }?.label?.let { UiText.verbatim(it) }
            ?: model["workspaceSection"] as? UiText
        val atHome = path.trimEnd('/') == "/tenants/${tenantKey.value}"
        return Workspace(tenantKey, tenantName, catalogs, recent, catalog = null, back = recall(request, tenantKey)?.let { BackLink(it.href, backLabel(it.catalogName, it.versionLabel)) }, section = section, atHome = atHome)
    }

    companion object {
        /** A catalog for the switcher and the tenant nav, by its address, saying whether it can be changed here. */
        fun catalogLink(tenantKey: TenantKey, catalog: Catalog, editability: CatalogEditabilities, current: Boolean): CatalogLink {
            val reason = editability.of(catalog.catalogId)?.reason
            val segment = CatalogSegment(catalog.id, namespace = catalog.namespace)
            return CatalogLink(catalog.id.value, catalog.name, editability.editable(catalog.catalogId), CatalogPages.browse(TenantId(tenantKey), segment), current, reason)
        }

        private const val LAST_CATALOG = "epistola.workspace.lastCatalog"
        private const val OPENED_CATALOGS = "epistola.workspace.openedCatalogs"

        /** How many catalogs the switcher lists before the rest are left to All catalogs. */
        const val SWITCHER_LIMIT = 4

        /**
         * The catalogs the switcher lists. Up to [limit] that is every one of [all]. Beyond that, the
         * one someone is in, then the ones they [opened] last, filled up with the ones [changed] most
         * recently, and after those the rest in their usual order; every catalog stays under All
         * catalogs. The result keeps the order of [all], so the menu does not reshuffle as someone
         * moves between catalogs.
         */
        fun switcherCatalogs(all: List<CatalogLink>, opened: List<String>, changed: List<String>, limit: Int = SWITCHER_LIMIT): List<CatalogLink> {
            if (all.size <= limit) return all
            val byKey = all.associateBy { it.key }
            val chosen = (all.filter { it.current }.map { it.key } + opened + changed + all.map { it.key })
                .filter { it in byKey }
                .distinct()
                .take(limit)
                .toSet()
            return all.filter { it.key in chosen }
        }
        private const val SEPARATOR = "\u001F"

        /**
         * Being inside the catalog [bar] shows. [publishedVersion] is set by a published version's
         * page, which is not a draft: the bar then names that version instead of the work.
         */
        fun scope(bar: CatalogDraftBar, publishedVersion: String?, path: String, may: (Permission) -> Boolean, qualityAvailable: Boolean = false, textsAvailable: Boolean = false): CatalogScope {
            val tenant = "/tenants/${bar.tenantKey.value}"
            val label: UiText = when {
                publishedVersion != null -> UiText.verbatim(publishedVersion)
                !bar.editable -> bar.shown?.let { UiText.verbatim("v${it.version}") } ?: UiText("ep.app.workspace.no-release")
                else -> bar.draftTitle?.takeIf { !bar.isNext }?.let { UiText.verbatim(it) } ?: UiText("ep.app.workspace.next-release")
            }
            val versions = if (bar.editable) {
                bar.draftLinks.map { link ->
                    VersionLink(
                        label = if (link.next) UiText("ep.app.workspace.next-release") else UiText.verbatim(link.label),
                        detail = when {
                            link.next -> link.base?.let { UiText("ep.app.workspace.based-on", it) }
                            else -> link.base?.let { UiText("ep.app.workspace.parallel-from", it) } ?: UiText("ep.app.workspace.parallel")
                        },
                        // The same page in that version (VersionSwitch). The link is the same on every
                        // page, so the bar is not sent again while moving around in a version.
                        href = "$tenant/catalogs/${bar.segment.at(link.draftId.takeUnless { link.next }).value}/switch",
                        current = link.active && publishedVersion == null,
                    )
                }
            } else {
                emptyList()
            }
            return CatalogScope(
                bar = bar,
                versionLabel = label,
                sideWork = bar.onParallelWork,
                sections = CatalogNav.sections(bar, path, may, qualityAvailable, textsAvailable),
                versions = versions,
                statusHref = if (bar.editable && publishedVersion == null) "$tenant/catalogs/${bar.segmentValue}/bar-status" else null,
                versionsHref = "$tenant/catalogs/${bar.segment.address}/releases",
            )
        }

        /**
         * How the way back names where someone was: "Back to the Letters catalog", and the parallel work
         * when it was that. Saying "catalog" matters for a name like Default, which alone reads as a
         * setting; a name that already ends in it ("Epistola Demo Catalog") is not given a second one.
         */
        fun backLabel(scope: CatalogScope): UiText = backLabel(scope.name, if (scope.sideWork) scope.bar.draftTitle else null)

        /** [versionLabel] is the parallel work someone was in, or null when it was the next version. */
        fun backLabel(catalogName: String, versionLabel: String?): UiText {
            val named = catalogName.trimEnd().endsWith("catalog", ignoreCase = true)
            return when {
                versionLabel == null && named -> UiText("ep.app.workspace.back-to-named", catalogName)
                versionLabel == null -> UiText("ep.app.workspace.back-to", catalogName)
                named -> UiText("ep.app.workspace.back-to-named-in", catalogName, versionLabel)
                else -> UiText("ep.app.workspace.back-to-in", catalogName, versionLabel)
            }
        }

        /** Where someone was, kept by its parts, so the way back is worded in the language of the page it is shown on. */
        private data class BackTarget(val href: String, val catalogName: String, val versionLabel: String?)

        private fun remember(request: HttpServletRequest, tenantKey: TenantKey, back: BackTarget) {
            val value = listOf(tenantKey.value, back.href, back.catalogName, back.versionLabel.orEmpty()).joinToString(SEPARATOR)
            val session = request.getSession(false) ?: return
            if (session.getAttribute(LAST_CATALOG) != value) session.setAttribute(LAST_CATALOG, value)
        }

        /**
         * Puts [catalogKey] in front of the catalogs someone opened last in [tenantKey], keeping
         * [SWITCHER_LIMIT] of them, and returns the list. Written only when it changes.
         */
        private fun rememberOpened(request: HttpServletRequest, tenantKey: TenantKey, catalogKey: String): List<String> {
            val opened = (listOf(catalogKey) + recallOpened(request, tenantKey)).distinct().take(SWITCHER_LIMIT)
            val value = (listOf(tenantKey.value) + opened).joinToString(SEPARATOR)
            val session = request.getSession(false) ?: return opened
            if (session.getAttribute(OPENED_CATALOGS) != value) session.setAttribute(OPENED_CATALOGS, value)
            return opened
        }

        private fun recallOpened(request: HttpServletRequest, tenantKey: TenantKey): List<String> {
            val value = request.getSession(false)?.getAttribute(OPENED_CATALOGS) as? String ?: return emptyList()
            val parts = value.split(SEPARATOR)
            return if (parts.firstOrNull() == tenantKey.value) parts.drop(1) else emptyList()
        }

        private fun recall(request: HttpServletRequest, tenantKey: TenantKey): BackTarget? {
            val value = request.getSession(false)?.getAttribute(LAST_CATALOG) as? String ?: return null
            val (tenant, href, name, version) = value.split(SEPARATOR).takeIf { it.size == 4 } ?: return null
            return BackTarget(href, name, version.ifEmpty { null }).takeIf { tenant == tenantKey.value }
        }
    }
}

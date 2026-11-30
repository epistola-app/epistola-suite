// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers.nav

import app.epistola.suite.catalog.queries.CountCatalogsWithUpgradeAvailable
import app.epistola.suite.exchange.ResolveCatalogPublishingAvailability
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.htmx.UiRequestContext
import app.epistola.suite.htmx.nav.NavContributor
import app.epistola.suite.htmx.nav.NavGroup
import app.epistola.suite.htmx.nav.NavIndicator
import app.epistola.suite.htmx.nav.NavItem
import app.epistola.suite.i18n.Translator
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import org.springframework.stereotype.Component

/**
 * The host app's own navigation outside a catalog: the tenant's side nav (docs/workspace-shell.md).
 * Templates, stencils, themes and the other parts are not here: they live in a catalog, and the
 * catalog's own nav ([CatalogNav][app.epistola.suite.handlers.CatalogNav]) lists them.
 * The shell puts the catalogs themselves at the top of the Catalogs group.
 *
 * Items are gated by permission here; the aggregator drops any group left with no visible items
 * (so Operations disappears for users with none of its permissions, and Settings for non-managers).
 * Support-tier groups and items are contributed by the support modules.
 */
@Component
class CoreNavContributor(
    private val translator: Translator,
) : NavContributor {

    override fun groups(context: UiRequestContext): List<NavGroup> = listOf(
        NavGroup(key = "authoring", label = "ep.app.nav.group.catalogs", order = 10, testId = "nav-group-catalogs"),
        NavGroup(key = "documents", label = "ep.app.nav.group.documents", order = 20, testId = "nav-group-documents"),
        NavGroup(key = "operations", label = "ep.app.nav.group.operations", order = 30, testId = "nav-group-operations"),
        NavGroup(key = "settings", label = "ep.app.nav.group.settings", order = 90, testId = "nav-group-settings"),
    )

    override fun items(context: UiRequestContext): List<NavItem> = buildList {
        // Catalogs: the shell lists each catalog above these.
        if (context.hasPermission(Permission.CATALOG_VIEW)) {
            add(NavItem("authoring", "catalogs", "ep.app.nav.catalogs", "catalogs", 40, indicator = catalogUpdates(context)))
        }

        // Documents: where applications get them, and what was made.
        add(NavItem("documents", "environments", "ep.app.nav.environments", "environments", 10))
        if (context.hasPermission(Permission.DOCUMENT_VIEW)) {
            add(NavItem("documents", "generation-history", "ep.app.nav.generation", "generation-history", 20))
        }
        // An operational tool (ADR 0048): reading runs is diagnostics, starting one is managing them.
        if (context.hasPermission(Permission.DIAGNOSTICS_VIEW)) {
            add(NavItem("documents", "load-tests", "ep.app.nav.load-tests", "load-tests", 30))
        }

        // Operations — per-item permissions
        if (context.hasPermission(Permission.DIAGNOSTICS_VIEW)) {
            add(NavItem("operations", "consumers", "ep.app.nav.consumers", "consumers", 30))
            add(NavItem("operations", "logs", "ep.app.nav.logs", "logs", 45))
        }
        // The Audit item is contributed by the epistola-audit module's AuditNavContributor.
        if (context.hasPermission(Permission.CREDENTIALS_MANAGE)) {
            add(NavItem("operations", "applications", "ep.app.nav.applications", "applications", 40))
        }

        // Settings — managers only
        if (context.hasPermission(Permission.TENANT_SETTINGS)) {
            add(NavItem("settings", "features", "ep.app.nav.features", "features", 10))
            add(NavItem("settings", "defaults", "ep.app.nav.defaults", "defaults", 20))
        }
        // Settings that send tenant data out are their own permission (ADR 0048).
        if (context.hasPermission(Permission.INTEGRATIONS_MANAGE)) {
            // The tenant's connections to authorities, and the namespaces each grants it (ADR 0034).
            add(NavItem("settings", "authorities", "ep.app.nav.authorities", "authorities", 25))
            if (ResolveCatalogPublishingAvailability(context.tenantKey).query()) {
                add(
                    NavItem(
                        "settings",
                        "exchange",
                        "ep.app.nav.exchange",
                        "exchange",
                        30,
                        stage = KnownFeatures.stageOf(KnownFeatures.CATALOG_PUBLISHING),
                    ),
                )
            }
        }
    }

    /**
     * How many catalogs with a source have an update waiting, or null when none do.
     *
     * This runs on every page render for every signed-in user, so it is one indexed count over
     * state the background check already recorded — never a call to anybody's server. It is the
     * whole reason that check persists what it finds instead of asking while a page loads.
     */
    private fun catalogUpdates(context: UiRequestContext): NavIndicator? {
        val waiting = CountCatalogsWithUpgradeAvailable(context.tenantKey).query()
        if (waiting <= 0) return null
        return NavIndicator(
            count = waiting,
            label = translator.t("ep.app.nav.catalogs-updates", waiting),
        )
    }
}

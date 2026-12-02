// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.catalog.CATALOG_SCHEMA_VERSION
import app.epistola.suite.catalog.commands.CatalogUpgradeConflictException
import app.epistola.suite.catalog.commands.CheckCatalogUpstream
import app.epistola.suite.catalog.commands.InstallStatus
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.sources.InstallCatalogRelease
import app.epistola.suite.catalog.sources.ListAvailableCatalogReleases
import app.epistola.suite.exchange.ExchangeSourceUri
import app.epistola.suite.handlers.CatalogViews.catalogListModel
import app.epistola.suite.handlers.CatalogViews.refusedDialog
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalog
import app.epistola.suite.htmx.catalogId
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.redirect
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.PermissionDeniedException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse

/** Upgrading a subscribed catalog to a newer release of its source. */
@Component
class CatalogUpgradeHandler {
    // Logs under CatalogHandler, the name these lines had before the handler was split.
    private val log = LoggerFactory.getLogger(CatalogHandler::class.java)

    /**
     * The per-row "check for updates" button.
     *
     * Asks the source now and records the answer, so the next page load already knows it and the
     * background check does not immediately re-ask. Returns the same fragment the list renders from,
     * which is what keeps one definition of the Version cell.
     */
    fun upgradeCheck(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val catalogId = request.catalog(request.tenantId())
        val catalogKey = catalogId.key
        val catalog = GetCatalog(catalogId).query()
            ?: return fragmentOrPage(request, "catalogs/list", "version-status", mapOf("tenantId" to tenantId.key, "catalogId" to catalogId.address, "status" to null))

        val check = try {
            CheckCatalogUpstream(catalogId).execute()
        } catch (e: Exception) {
            log.warn("Upgrade check failed catalog={} reason=\"{}\"", catalogKey, e.message)
            null
        }
        val status = CatalogReleaseStatusView.of(
            catalog,
            check,
            CATALOG_SCHEMA_VERSION,
            fromExchange = ExchangeSourceUri.matches(catalog.sourceUrl),
        )
        return fragmentOrPage(
            request,
            "catalogs/list",
            "version-status",
            mapOf(
                "tenantId" to tenantId.key,
                "catalogId" to catalogId.address,
                "status" to status,
            ),
        )
    }

    private fun upgradeDialog(request: ServerRequest, catalog: app.epistola.suite.common.ids.CatalogId, error: UiText? = null, refused: Boolean = false): ServerResponse {
        val tenantId = catalog.tenantId
        val catalogKey = catalog.key
        val model = HashMap<String, Any?>()
        model["tenantId"] = tenantId.key
        model["catalogId"] = catalogKey.value
        model["error"] = error
        // The catalog is here, so installing another release of it is releasing (EPIS-2026-011).
        model["receiptRefusal"] = ReleaseReceiptText.refusal(catalog)
        try {
            model["available"] = ListAvailableCatalogReleases(catalog).query()
        } catch (e: Exception) {
            log.warn("Listing the available releases failed catalog={} reason=\"{}\"", catalogKey, e.message)
            model["available"] = null
            if (error == null) model["error"] = e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.catalog-upgrade.catalogs-source-could")
        }
        // A refused upgrade says so with a 422; the preview is a plain 200.
        if (refused) return refusedDialog(request, "upgrade-dialog", model)
        return fragmentOrPage(request, "catalogs/list", "upgrade-dialog", model)
    }

    fun upgradePreview(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val catalog = request.catalog(tenantId)
        return upgradeDialog(request, catalog)
    }

    fun upgrade(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val catalog = request.catalog(tenantId)

        val releaseVersion = request.param("releaseVersion").orElse("").trim().ifEmpty { null }
            ?: return upgradeDialog(request, catalog, UiText("ep.app.catalog-upgrade.choose-release-install"), refused = true)

        return try {
            val result = InstallCatalogRelease(catalog, releaseVersion).execute()

            if (result.aborted) {
                val failed = result.results
                    .filter { it.status == InstallStatus.FAILED }
                    .joinToString(", ") { "${it.type}/${it.slug}" }
                return upgradeDialog(request, catalog, UiText("ep.app.catalog-upgrade.installing-stopped-resources", releaseVersion, failed), refused = true)
            }

            request.htmx {
                fragment("catalogs/list", "upgrade-done") {}
                oob("catalogs/list", "catalog-list") {
                    catalogListModel(request)
                    "oob" to true
                }
                onFullPage {
                    redirect("/tenants/${tenantId.key}/catalogs?saved=true")
                }
            }
        } catch (e: CatalogUpgradeConflictException) {
            upgradeDialog(request, catalog, e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.catalog-upgrade.installing-blocked-resources"), refused = true)
        } catch (e: PermissionDeniedException) {
            // A release refused for want of the publisher role: the dialog itself says so, as it
            // knows who is asking. Any other refusal is said as it is.
            upgradeDialog(request, catalog, if (ReleaseReceiptText.of(e) != null) null else e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.error.permission-denied"), refused = true)
        } catch (e: Exception) {
            log.warn("Failed to install a release of catalog reason=\"{}\"", e.message, e)
            upgradeDialog(request, catalog, e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.catalog-upgrade.failed-install-release"), refused = true)
        }
    }
}

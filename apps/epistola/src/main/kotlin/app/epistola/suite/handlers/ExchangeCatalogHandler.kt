// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.catalog.CatalogKey
import app.epistola.suite.catalog.commands.InstallStatus
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.exchange.ExchangeSourceUri
import app.epistola.suite.exchange.GetExchangeCatalogDetail
import app.epistola.suite.exchange.InstallExchangeCatalog
import app.epistola.suite.exchange.SearchExchangeCatalogs
import app.epistola.suite.exchange.UpgradeExchangeCatalog
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalog
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.PermissionDeniedException
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.requirePermission
import app.epistola.suite.validation.ValidationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse

/**
 * Browsing Epistola Exchange and installing from it.
 *
 * Its own handler rather than more of [CatalogHandler], which is already long enough that finding
 * anything in it is a chore. Mounted under `/catalogs/` all the same, so the navigation keeps
 * highlighting Catalogs and installing reads as what it is: another way to get a catalog, beside
 * subscribing to a URL and importing a ZIP.
 *
 * Installing takes [Permission.CATALOG_MANAGE], the catalog-lifecycle permission, which is what
 * `InstallExchangeCatalog` and the archive import it dispatches require: receiving a release writes
 * no draft. Checked here so someone without it is told before a release is downloaded.
 */
@Component
class ExchangeCatalogHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    fun browse(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CATALOG_VIEW)
        val query = request.param("q").orElse(null)
        return ServerResponse.ok().page("catalogs/exchange-browse") {
            "activeNavSection" to "catalogs"
            "tenantId" to tenantKey
            "q" to query
            "result" to SearchExchangeCatalogs(tenantKey, query).query()
            "canInstall" to canInstall(tenantKey)
        }
    }

    /** The results list alone, for the search box's debounced `hx-get`. */
    fun search(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CATALOG_VIEW)
        val query = request.param("q").orElse(null)
        return fragmentOrPage(
            request,
            "catalogs/exchange-browse",
            "results",
            mapOf(
                "tenantId" to tenantKey,
                "q" to query,
                "result" to SearchExchangeCatalogs(tenantKey, query).query(),
                "canInstall" to canInstall(tenantKey),
            ),
        )
    }

    /** One catalog and the releases of it this tenant may install. */
    fun detail(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CATALOG_VIEW)
        val namespace = request.pathVariable("namespace")
        val catalogKey = request.pathVariable("catalogKey")
        val detail = GetExchangeCatalogDetail(tenantKey, namespace, catalogKey).query()
            ?: return installError(
                request,
                UiText("ep.app.exchange-catalog.epistola-not-offer", namespace, catalogKey),
            )
        return fragmentOrPage(
            request,
            "catalogs/exchange-browse",
            "detail-dialog",
            mapOf(
                "tenantId" to tenantKey,
                "detail" to detail,
                // What the local catalog id would be, so the dialog can say so before anyone
                // discovers it by colliding with something. Only a catalog held by something
                // *else* counts: re-opening this dialog for a catalog already installed from these
                // same coordinates is a re-install or an upgrade, not a collision.
                "localCatalogId" to catalogKey,
                "existing" to GetCatalog(app.epistola.suite.common.ids.CatalogId(namespace, CatalogKey.of(catalogKey), app.epistola.suite.common.ids.TenantId(tenantKey))).query()
                    ?.takeIf { it.sourceUrl != ExchangeSourceUri.of(namespace, catalogKey) },
                "canInstall" to canInstall(tenantKey),
                // Installed already from these coordinates: another release of it is releasing
                // (EPIS-2026-011). Found by its source, as a received catalog keeps its publisher's namespace.
                "receiptRefusal" to ListCatalogs(tenantKey).query()
                    .firstOrNull { it.sourceUrl == ExchangeSourceUri.of(namespace, catalogKey) }
                    ?.let { ReleaseReceiptText.refusal(it.catalogId) },
            ),
        )
    }

    fun install(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requireInstallPermissions(tenantId.key)
        val namespace = request.pathVariable("namespace")
        val catalogKey = request.pathVariable("catalogKey")
        val version = request.param("version").orElse(null)?.ifBlank { null }

        return try {
            val result = InstallExchangeCatalog(tenantId.key, namespace, catalogKey, version).execute()
            if (result.aborted) {
                val failed = result.imported.results.filter { it.status == InstallStatus.FAILED }
                val names = failed.take(FAILED_RESOURCES_SHOWN).joinToString(", ") { "${it.type}/${it.slug}" }
                val reason = failed.firstNotNullOfOrNull { it.errorMessage }
                val detail = names + (reason?.let { " ($it)" } ?: "")
                return installError(
                    request,
                    if (result.rolledBack) {
                        UiText("ep.app.exchange-catalog.not-installed-resource", result.release.version, failed.size, detail)
                    } else {
                        UiText("ep.app.exchange-catalog.not-installed-resource-could", result.release.version, failed.size, detail)
                    },
                )
            }
            request.htmx {
                dialogSuccess("catalogs/list", "catalog-list", "/tenants/${tenantId.key}/catalogs") {
                    catalogListModel(tenantId.key)
                }
                onFullPage { redirect("/tenants/${tenantId.key}/catalogs?saved=true") }
            }
        } catch (e: ValidationException) {
            installError(request, UiText.error(e))
        } catch (e: PermissionDeniedException) {
            log.info("Install refused namespace={} catalog={} permission={}", namespace, catalogKey, e.permission)
            installError(request, ReleaseReceiptText.of(e) ?: e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.error.permission-denied"))
        } catch (e: IllegalArgumentException) {
            // The import refuses this way for things the reader can act on — an unmet cross-catalog
            // dependency above all. Its own branch so a refusal is not logged as a failure: a stack
            // trace at WARN says something unexpected happened, and this is the import working.
            log.info("Install refused namespace={} catalog={} reason=\"{}\"", namespace, catalogKey, e.message)
            installError(request, e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.exchange-catalog.epistola-refused"))
        } catch (e: Exception) {
            log.warn("Install failed namespace={} catalog={} reason=\"{}\"", namespace, catalogKey, e.message, e)
            installError(request, UiText("ep.app.exchange-catalog.could-not-installed", e.message ?: ""))
        }
    }

    /**
     * The upgrade dialog for an Exchange catalog.
     *
     * Release metadata only, not the resource-by-resource diff a catalog from a manifest URL gets: that
     * diff is built by walking a manifest, and an Exchange release is an archive. What the dialog
     * can say instead is the guarantee — a failed resource abandons the whole upgrade — which is
     * the thing a reader actually needs before pressing the button.
     */
    fun upgradeDialog(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CATALOG_VIEW)
        val catalogId = request.catalog(tenantKey)
        val catalog = GetCatalog(catalogId).query()
        val coordinates = ExchangeSourceUri.parse(catalog?.sourceUrl)
            ?: return installError(request, UiText("ep.app.exchange-catalog.not-installed-epistola"))
        val detail = GetExchangeCatalogDetail(tenantKey, coordinates.namespace, coordinates.catalogKey).query()
            ?: return installError(request, UiText("ep.app.exchange-catalog.epistola-no-longer", coordinates))

        return fragmentOrPage(
            request,
            "catalogs/exchange-browse",
            "upgrade-dialog",
            mapOf(
                "tenantId" to tenantKey,
                "catalogId" to catalogId.address,
                "catalog" to catalog,
                // The catalog's highest release, received or released here, as the catalog list shows it.
                "highestRelease" to catalog?.latestReleaseVersion,
                "detail" to detail,
                "canInstall" to canInstall(tenantKey),
                // The catalog is here, so updating it is releasing (EPIS-2026-011).
                "receiptRefusal" to ReleaseReceiptText.refusal(catalogId),
            ),
        )
    }

    fun upgrade(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requireInstallPermissions(tenantId.key)
        val catalog = request.catalog(tenantId)
        val catalogKey = catalog.key
        val version = request.param("version").orElse(null)?.ifBlank { null }

        return try {
            val result = UpgradeExchangeCatalog(catalog, version).execute()
            if (result.aborted) {
                val failed = result.imported.results.filter { it.status == InstallStatus.FAILED }
                val names = failed.take(FAILED_RESOURCES_SHOWN).joinToString(", ") { "${it.type}/${it.slug}" }
                val reason = failed.firstNotNullOfOrNull { it.errorMessage }
                return installError(
                    request,
                    UiText("ep.app.exchange-catalog.not-applied-resource", result.release.version, failed.size, names + (reason?.let { " ($it)" } ?: "")),
                )
            }
            request.htmx {
                dialogSuccess("catalogs/list", "catalog-list", "/tenants/${tenantId.key}/catalogs") {
                    catalogListModel(tenantId.key)
                }
                onFullPage { redirect("/tenants/${tenantId.key}/catalogs?saved=true") }
            }
        } catch (e: ValidationException) {
            installError(request, UiText.error(e))
        } catch (e: PermissionDeniedException) {
            log.info("Upgrade refused catalog={} permission={}", catalogKey, e.permission)
            installError(request, ReleaseReceiptText.of(e) ?: e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.error.permission-denied"))
        } catch (e: IllegalArgumentException) {
            log.info("Upgrade refused catalog={} reason=\"{}\"", catalogKey, e.message)
            installError(request, e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.exchange-catalog.epistola-refused-release"))
        } catch (e: Exception) {
            log.warn("Upgrade failed catalog={} reason=\"{}\"", catalogKey, e.message, e)
            installError(request, UiText("ep.app.exchange-catalog.could-not-upgraded", e.message ?: ""))
        }
    }

    /**
     * A refusal renders into the dialog's own error slot and leaves it open.
     *
     * Replacing the dialog container instead would swap the dialog out for a bare message, taking
     * the version the reader had chosen with it — the same stay-on-dialog contract the subscribe
     * dialog already documents.
     */
    private fun installError(request: ServerRequest, message: UiText): ServerResponse = request.htmx {
        dialogFormError("exchange-install-error", message)
        onFullPage { redirect("/tenants/${request.tenantId().key}/catalogs") }
    }

    private fun canInstall(tenantKey: TenantKey): Boolean = SecurityContext.current().hasPermission(tenantKey, Permission.CATALOG_MANAGE)

    private fun requireInstallPermissions(tenantKey: TenantKey) {
        requirePermission(tenantKey, Permission.CATALOG_MANAGE)
    }

    private companion object {
        const val FAILED_RESOURCES_SHOWN = 5
    }
}

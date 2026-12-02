// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.commands

import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.PermissionDeniedException
import app.epistola.suite.security.SecurityContext

/**
 * Who may receive a release into a catalog (EPIS-2026-011).
 *
 * A first install creates the catalog and needs managing catalogs only. A release received into a
 * catalog the tenant already has puts new content where its consumers look, which is releasing:
 * [ImportCatalogZip] requires [Permission.CATALOG_RELEASE] for it, however the archive arrives (an
 * upload, a registry, Epistola Exchange, an upgrade from the catalog's source). The screens that
 * offer those actions ask [refusal] first, so a control that would be refused is not
 * offered, and say [PUBLISHER_NEEDED] in its place.
 */
object ReleaseReceipt {

    /** Why a release cannot be received here by this caller, and who can. */
    const val PUBLISHER_NEEDED =
        "This tenant already has this catalog, and adding a release to it needs the publisher role. Ask a publisher to add it."

    /**
     * Why receiving a release into [catalog] would be refused for the caller, or null when it would
     * not be on this account: [PUBLISHER_NEEDED] when the catalog is here and they may not release.
     */
    fun refusal(catalog: CatalogId): String? = PUBLISHER_NEEDED.takeIf {
        !SecurityContext.current().hasPermission(catalog.tenantKey, Permission.CATALOG_RELEASE) && GetCatalog(catalog).query() != null
    }

    /** Whether [e] is the refusal [ImportCatalogZip] gives for a release into a catalog the tenant has. */
    fun isRefusal(e: Throwable): Boolean = e is PermissionDeniedException && e.permission == Permission.CATALOG_RELEASE
}

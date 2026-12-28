// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.suite.catalog.releases.CatalogDraftLifecycle
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import org.jdbi.v3.core.Handle
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Refuses to release a draft holding a theme whose bases cannot be followed to the last one (contract
 * ADR 0015 part 5). A save refuses it where it can see it; a merge, an import or a dependency pinned to
 * another release can still bring it about.
 */
@Component
class ThemeReleaseCheck(private val inheritance: ThemeInheritance) : CatalogDraftLifecycle {
    override fun draftDiscarded(handle: Handle, tenantKey: TenantKey, versionId: UUID) = Unit

    override fun catalogDeleted(handle: Handle, catalog: CatalogId) = Unit

    override fun draftReleasing(handle: Handle, tenantKey: TenantKey, versionId: UUID): (version: String) -> Unit {
        val catalog = handle.createQuery(
            "SELECT c.namespace, c.catalog_key FROM catalog_versions v JOIN catalogs c ON c.tenant_key = v.tenant_key AND c.catalog_id = v.catalog_id WHERE v.tenant_key = :t AND v.version_id = :v",
        )
            .bind("t", tenantKey)
            .bind("v", versionId)
            .map { rs, _ -> CatalogId(rs.getString("namespace"), CatalogKey.of(rs.getString("catalog_key")), TenantId(tenantKey)) }
            .one()
        inheritance.requireResolvable(handle, ContentVersion(catalog, versionId))
        return {}
    }
}

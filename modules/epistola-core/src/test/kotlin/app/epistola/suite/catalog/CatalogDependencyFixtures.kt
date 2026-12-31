// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog

import app.epistola.suite.catalog.commands.DeclaredCatalogDependency
import app.epistola.suite.catalog.commands.UpdateCatalogDependencies
import app.epistola.suite.catalog.dependencies.CatalogDependencyDeclaration
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.queries.ListCatalogDependencies
import app.epistola.suite.catalog.releases.GetCatalogDraft
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.testCatalog

/**
 * Declares that [catalogKey] depends on the tenant's catalog [on], pinning [release], or by default
 * its highest release, or, when it has none, its next version's draft (which releasing [on] turns
 * into a pin of the release it becomes), next to what it declares already (replacing an earlier
 * declaration of [on]). With [draft], it names that draft whether [on] has a release or not. Runs inside a mediator scope.
 */
fun declareDependency(tenantKey: TenantKey, catalogKey: CatalogKey, on: CatalogKey, release: String? = null, draft: Boolean = false): List<CatalogDependencyDeclaration> {
    val target = requireNotNull(GetCatalog(testCatalog(tenantKey, on)).query()) { "No catalog '${on.value}'" }
    val pinned = if (draft) null else release ?: target.latestReleaseVersion
    val draftKey = if (pinned == null) requireNotNull(GetCatalogDraft(testCatalog(tenantKey, on)).query()) { "Catalog '${on.value}' has neither a release nor a draft" }.versionId else null
    val others = ListCatalogDependencies(testCatalog(tenantKey, catalogKey), catalogVersion = null).query()
        .filter { it.catalogKey != on.value }
        .map { DeclaredCatalogDependency(it.registry, it.namespace, it.catalogKey, it.releaseVersion, it.draftId) }
    return UpdateCatalogDependencies(
        testCatalog(tenantKey, catalogKey),
        others + DeclaredCatalogDependency(target.registry, target.namespace, on.value, pinned, draftKey),
        catalogVersion = null,
    ).execute()
}

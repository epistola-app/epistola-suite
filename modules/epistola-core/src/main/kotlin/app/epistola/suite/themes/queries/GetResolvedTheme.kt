// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.themes.InheritedTheme
import app.epistola.suite.themes.ThemeBasesUnresolvedException
import app.epistola.suite.themes.ThemeInheritance
import app.epistola.suite.themes.ThemeReads
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * A theme with everything it inherits, and which theme each value came from (contract ADR 0015,
 * `getResolvedTheme`). Null when there is no such theme.
 *
 * @throws ThemeBasesUnresolvedException when a base cannot be followed, which only a draft can hold.
 */
data class GetResolvedTheme(
    val id: ThemeId,
    /** The catalog version this addresses: a draft or a release (ADR 0033); null for its catalog's current version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<InheritedTheme?>,
    RequiresPermission {
    override val permission get() = Permission.THEME_VIEW
    override val tenantKey get() = id.tenantKey
}

@Component
class GetResolvedThemeHandler(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
    private val inheritance: ThemeInheritance,
) : QueryHandler<GetResolvedTheme, InheritedTheme?> {
    override fun handle(query: GetResolvedTheme): InheritedTheme? {
        val at = jdbi.withHandle<ContentVersion, Exception> { it.versionOf(query.id.catalogId, query) }
        val theme = jdbi.withHandle<app.epistola.suite.themes.Theme?, Exception> { ThemeReads.get(it, objectMapper, at, query.id.key) } ?: return null
        val result = inheritance.resolve(theme, at)
        return result.resolved ?: throw ThemeBasesUnresolvedException(query.id.key, result.findings.joinToString("; ") { it.message })
    }
}

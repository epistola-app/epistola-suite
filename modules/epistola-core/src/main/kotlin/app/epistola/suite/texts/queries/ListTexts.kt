// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.texts.Text
import app.epistola.suite.texts.TextStore
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/** The standard texts of one catalog version, by name: what a template of it may offer. */
data class ListTexts(
    val catalog: CatalogId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<List<Text>>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_VIEW
    override val tenantKey get() = catalog.tenantKey
}

@Component
class ListTextsHandler(
    private val jdbi: Jdbi,
    private val texts: TextStore,
) : QueryHandler<ListTexts, List<Text>> {
    override fun handle(query: ListTexts): List<Text> = jdbi.withHandle<List<Text>, Exception> { texts.list(it, it.versionOf(query.catalog, query)) }
}

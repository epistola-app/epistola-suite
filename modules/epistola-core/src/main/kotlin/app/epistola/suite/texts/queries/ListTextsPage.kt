// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.PageRequest
import app.epistola.suite.common.ResultPage
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.texts.Text
import app.epistola.suite.texts.TextStore
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * One page of the standard texts of a catalog version, by name, paged in SQL: those whose name or
 * description contains [searchTerm] and that carry [tag], each when given.
 */
data class ListTextsPage(
    val catalog: CatalogId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
    val searchTerm: String? = null,
    val tag: String? = null,
    val page: PageRequest,
) : ReleaseReadable,
    Query<ResultPage<Text>>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_VIEW
    override val tenantKey get() = catalog.tenantKey
}

@Component
class ListTextsPageHandler(
    private val jdbi: Jdbi,
    private val texts: TextStore,
) : QueryHandler<ListTextsPage, ResultPage<Text>> {
    override fun handle(query: ListTextsPage): ResultPage<Text> = jdbi.withHandle<ResultPage<Text>, Exception> {
        texts.page(it, it.versionOf(query.catalog, query), query.searchTerm, query.tag, query.page)
    }
}

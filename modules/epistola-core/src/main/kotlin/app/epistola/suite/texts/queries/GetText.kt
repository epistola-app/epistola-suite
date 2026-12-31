// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.texts.Text
import app.epistola.suite.texts.TextStore
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/** A standard text as a catalog version holds it; null when it holds none. */
data class GetText(
    val id: TextId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<Text?>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_VIEW
    override val tenantKey get() = id.tenantKey
}

@Component
class GetTextHandler(
    private val jdbi: Jdbi,
    private val texts: TextStore,
) : QueryHandler<GetText, Text?> {
    // A draft or a release, read the same way (ADR 0033).
    override fun handle(query: GetText): Text? = jdbi.withHandle<Text?, Exception> { texts.get(it, it.versionOf(query.id.catalogId, query), query.id) }
}

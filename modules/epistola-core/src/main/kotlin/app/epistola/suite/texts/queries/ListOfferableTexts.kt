// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts.queries

import app.epistola.suite.catalog.dependencies.VisibleVersions
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.ReleaseReadable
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
 * The standard texts a field of a template of one version of [catalog] can offer (ADR 0059, rule 2):
 * those of the catalog itself and of each catalog it declares, at the version the declaration names,
 * as the contract editor chooses an offer's sources from them.
 */
data class ListOfferableTexts(
    val catalog: CatalogId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<OfferableTexts>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_VIEW
    override val tenantKey get() = catalog.tenantKey
}

/** The catalogs an offer's source can name, the template's own first, and their texts. */
data class OfferableTexts(val catalogs: List<OfferableCatalog>, val texts: List<OfferableText>)

/** A catalog an offer's source can name: by [alias], null for the template's own. */
data class OfferableCatalog(val alias: String?, val catalog: CatalogId)

/** A [text] of the catalog [alias] names (null for the template's own). */
data class OfferableText(val alias: String?, val text: Text)

@Component
class ListOfferableTextsHandler(
    private val jdbi: Jdbi,
    private val texts: TextStore,
) : QueryHandler<ListOfferableTexts, OfferableTexts> {
    override fun handle(query: ListOfferableTexts): OfferableTexts = jdbi.withHandle<OfferableTexts, Exception> { handle ->
        // Its own first, then each declaration with an alias in declaration order: what a source can name.
        val visible = VisibleVersions.of(handle, query.catalog, query).filterIndexed { index, version -> index == 0 || version.alias != null }
        OfferableTexts(
            catalogs = visible.map { OfferableCatalog(it.alias, it.catalog) },
            texts = visible.flatMap { version -> texts.list(handle, ContentVersion(version.catalog, version.versionId)).map { OfferableText(version.alias, it) } },
        )
    }
}

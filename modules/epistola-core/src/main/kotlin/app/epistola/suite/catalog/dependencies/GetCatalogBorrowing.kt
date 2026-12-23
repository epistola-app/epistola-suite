// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.dependencies

import app.epistola.catalog.protocol.DependencyRef
import app.epistola.suite.catalog.CatalogContentBuilder
import app.epistola.suite.catalog.SemVer
import app.epistola.suite.catalog.queries.BrowseCatalog
import app.epistola.suite.catalog.queries.CatalogResourceState
import app.epistola.suite.catalog.queries.GetCatalogReleaseDetail
import app.epistola.suite.catalog.queries.GetCatalogResourceChanges
import app.epistola.suite.catalog.queries.ListCatalogReleaseSummaries
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.catalog.releases.AssessDraftNumber
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.CatalogReleaseStatus
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.catalog.releases.ListCatalogReleases
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.catalog.system.SYSTEM_CATALOG_KEY
import app.epistola.suite.catalog.system.SYSTEM_CATALOG_NAMESPACE
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * What a catalog version takes from other catalogs, made explicit (docs/catalog-workspace-navigation.md).
 *
 * A template can use themes, stencils, images, code lists and fonts of another catalog. Using one
 * declares that catalog ([UsedCatalogDeclarer]), and a draft renders it as the declaration says
 * ([DraftDependencyView]): from the release it pins, or from the draft it names, which releasing
 * releases first. So this answers, per other catalog: whether it is used and by what, what the
 * declaration says, what a pinned release offers, and what a named draft would be released as.
 */
data class GetCatalogBorrowing(
    val catalog: CatalogId,
    /** The catalog version this addresses; null for its catalog's current version. */
    override val catalogVersion: CatalogReleaseRef?,
) : CatalogReleaseScoped,
    Query<CatalogBorrowing>,
    RequiresPermission {
    override val tenantKey: TenantKey get() = catalog.tenantKey
    val catalogKey: CatalogKey get() = catalog.key
    override val permission get() = Permission.CATALOG_VIEW
}

/**
 * @property catalogs every other catalog this version uses or declares, used ones first.
 * @property others the tenant's other catalogs, which it could use.
 */
data class CatalogBorrowing(val catalogs: List<BorrowedCatalog>, val others: List<OtherCatalog>) {
    /** The catalogs whose named draft publishing here publishes first. */
    val publishedAlong: List<BorrowedCatalog> get() = catalogs.filter { it.publishAlong }

    /**
     * Used but not declared: a catalog upgraded from 1.x, or one the tenant does not have. Releasing
     * refuses it until it is declared on the Dependencies page.
     */
    val undeclared: List<BorrowedCatalog> get() = catalogs.filter { it.used && !it.declared }

    /**
     * Declared but no longer used: after a merge took a version without what used it, say. Publishing
     * would still pin them; whether they go is the author's call (`RemoveUnusedCatalogDependencies`).
     */
    val unused: List<BorrowedCatalog> get() = catalogs.filter { it.declared && !it.used }

    /**
     * What a merge can leave behind for the author to remove: [unused], but the system catalog, which
     * every catalog declares from the start whether it uses it or not, so its being unused is no
     * leftover of anything.
     */
    val leftOver: List<BorrowedCatalog> get() = unused.filterNot { it.namespace == SYSTEM_CATALOG_NAMESPACE && it.catalogKey == SYSTEM_CATALOG_KEY.value }

    /** Declared by name, pinning nothing: releasing pins each to its latest release ([BorrowedCatalog.pinsAtRelease]). */
    val pinnedAtRelease: List<BorrowedCatalog> get() = catalogs.filter { it.pinsAtRelease }
}

/**
 * Another catalog as this version sees it.
 *
 * @property release the release its resources render from: the release the declaration pins. Null
 *   when it names a draft instead, or is not declared.
 * @property draftName the draft of it the declaration names, which this version renders live and
 *   releasing releases first; null when it pins a release.
 * @property uses what this version uses of it, in the order found.
 * @property offers what [release] holds of the kinds a template can use.
 */
data class BorrowedCatalog(
    val catalogKey: String,
    val name: String,
    val declared: Boolean,
    val release: String?,
    val uses: List<BorrowedResource>,
    val offers: List<BorrowedResource>,
    /** What the named draft has not published yet, of any kind; empty when it pins a release. */
    val unpublished: List<BorrowedResource> = emptyList(),
    /** The number the named draft would be published as, picked from its changes; null when it has none. */
    val nextNumber: String? = null,
    /** The public id of the named draft, with its name; both null when it pins a release. */
    val draftId: String? = null,
    val draftName: String? = null,
    /** Its latest published version that kept its content, which an editor's preview shows when nothing is unpublished. */
    val latest: String? = null,
    /**
     * What [latest] changed, against [release], in a way that breaks something used here: compared
     * per use, not by version number (docs/workspace-shell.md). A newer version that removes or
     * changes the interface of something nobody here uses still fits.
     */
    val newerBreaks: List<UseBreak> = emptyList(),
    /**
     * The name this version's content uses for it (ADR 0034): the alias it is declared under, or, for
     * a catalog used but not declared, the key its references name.
     */
    val alias: String = catalogKey,
    /** Its namespace: with [catalogKey], its address (ADR 0034, section 9). */
    val namespace: String = "",
) {
    val used: Boolean get() = uses.isNotEmpty()

    /** `namespace/key`, as its pages are addressed. */
    val address: String get() = "$namespace/$catalogKey"

    /** This catalog in [tenantKey], by its address. */
    fun catalogIn(tenantKey: TenantKey): CatalogId = CatalogId(namespace, CatalogKey.of(catalogKey), app.epistola.suite.common.ids.TenantId(tenantKey))

    /** What this version uses of it that the named draft changed and has not published. */
    val unpublishedUsed: List<BorrowedResource> get() = uses.filter { used -> unpublished.any { it.type == used.type && it.key == used.key } }

    /**
     * Declared by name, pinning no release and naming no draft (as the 2.0 upgrade declares what a 1.x
     * catalog used): releasing pins it to [latest]. Without a latest release, releasing is refused.
     */
    val pinsAtRelease: Boolean get() = declared && release == null && draftName == null

    /** The declaration names a draft with something to publish: publishing here publishes it first. */
    val publishAlong: Boolean get() = draftName != null && nextNumber != null

    /** A newer published version than the pinned one, which fits what is used here: upgrading to it is offered. */
    val newerFits: String? get() = newer?.takeIf { newerBreaks.isEmpty() }

    /** A newer published version that does not fit what is used here: this stays on [release], and says why. */
    val newerDoesNotFit: String? get() = newer?.takeIf { newerBreaks.isNotEmpty() }

    private val newer: String? get() = latest?.takeIf { used && release != null && it != release }
}

/** Something used here that a newer version of its catalog breaks, and how, in that catalog's terms. */
data class UseBreak(val type: String, val key: String, val name: String?, val reason: String)

/** A resource of another catalog: its kind (`theme`, `stencil`, `image`, `codeList`, `font`), key and name. */
data class BorrowedResource(val type: String, val key: String, val name: String?)

/** A catalog of the tenant this version does not use, with its latest published version. */
data class OtherCatalog(val catalogKey: String, val name: String, val latestRelease: String?, val namespace: String = "") {
    /** `namespace/key`, as its pages are addressed (ADR 0034, section 9). */
    val address: String get() = "$namespace/$catalogKey"
}

@Component
class GetCatalogBorrowingHandler(
    private val jdbi: Jdbi,
    private val contentBuilder: CatalogContentBuilder,
    private val store: CatalogDependencyStore,
    private val compatibility: UseCompatibility,
) : QueryHandler<GetCatalogBorrowing, CatalogBorrowing> {

    override fun handle(query: GetCatalogBorrowing): CatalogBorrowing {
        val at = jdbi.withHandle<ContentVersion, Exception> { it.versionOf(query.catalog, query) }
        val content = contentBuilder.build(at)
        val own = query.catalogKey.value
        // As publishing reads them: one declared by name, of a catalog with nothing released yet, names
        // its next version, which publishing here publishes first.
        val declared = jdbi.withHandle<List<CatalogDependencyDeclaration>, Exception> { handle ->
            store.declarations(handle, at).map { store.asPublished(handle, query.tenantKey, it) }
        }
        val references = catalogUses(content).filter { it.first != own }
        val catalogs = ListCatalogs(query.tenantKey).query().filter { it.catalogId != query.catalog }

        // By alias, as content names another catalog (ADR 0034, section 9): the catalog its declaration
        // names, or, used but not declared, the tenant's one catalog with that key.
        val involved = (references.map { it.first } + declared.map { it.alias }).distinct()
        val borrowed = involved.mapNotNull { alias ->
            val declaration = declared.firstOrNull { it.alias == alias }
            val catalog = declaration?.catalogIn(query.tenantKey)?.let { id -> catalogs.firstOrNull { it.catalogId == id } }
                ?: catalogs.filter { it.id.value == alias }.singleOrNull().takeIf { declaration == null }
                ?: return@mapNotNull null
            val key = catalog.id.value
            val release = declaration?.releaseVersion
            val offers = release?.let { GetCatalogReleaseDetail(catalog.catalogId, it).query() }?.resources.orEmpty()
                .filter { it.resourceType in BORROWABLE }
                .map { BorrowedResource(it.resourceType, it.resourceKey, it.name) }
                .sortedWith(compareBy({ BORROWABLE.indexOf(it.type) }, { it.name?.lowercase() ?: it.key }))
            // Named from the release it renders from; failing that (nothing published, or not in it),
            // from the catalog as it is now, which is where the editor picked it.
            val current by lazy { BrowseCatalog(catalog.catalogId, catalogVersion = null).query().resources }
            val uses = references.filter { it.first == alias }.map { it.second }.distinct().map { used ->
                val name = offers.firstOrNull { it.type == used.type && it.key == used.key }?.name
                    ?: current.firstOrNull { it.type == used.type && it.slug == used.key }?.name
                used.copy(name = name)
            }
            // A named draft: what it has not published, and the number publishing it along gives it.
            val namedDraft = declaration?.draftId?.let { CatalogReleaseRef(catalog.catalogId, DraftRef.Id(it)) }
            // Its resources and what it holds beside them (its own dependencies, default theme, presets,
            // license): a draft whose only change is one of those has something to publish too.
            val unpublished = namedDraft?.let { ref ->
                val changes = GetCatalogResourceChanges(catalog.catalogId, ref).query()
                changes.resources
                    .filter { it.state != CatalogResourceState.RELEASED }
                    .map { change -> BorrowedResource(change.type, change.slug, change.name) } +
                    changes.settings.map { change -> BorrowedResource(change.type, change.key, change.name) }
            }.orEmpty()
            val nextNumber = namedDraft?.takeIf { unpublished.isNotEmpty() }?.let { AssessDraftNumber(catalog.catalogId, it.draft).query()?.suggested }
            val latest = latestRelease(catalog.catalogId)
            val newerBreaks = if (release != null && latest != null && isAbove(latest, release) && uses.isNotEmpty()) {
                compatibility.breaks(catalog.catalogId, release, latest, uses)
            } else {
                emptyList()
            }
            BorrowedCatalog(key, catalog.name, declaration != null, release, uses, offers, unpublished, nextNumber, declaration?.draftId, declaration?.draftName, latest, newerBreaks, alias = alias, namespace = catalog.namespace)
        }.sortedWith(compareBy({ !it.used }, { it.name.lowercase() }))

        val others = catalogs.filter { c -> borrowed.none { it.address == c.address } }
            .map { OtherCatalog(it.id.value, it.name, latestRelease(it.catalogId), it.namespace) }
            .sortedBy { it.name.lowercase() }
        return CatalogBorrowing(borrowed, others)
    }

    private fun isAbove(version: String, than: String): Boolean {
        val a = SemVer.parseOrNull(version) ?: return false
        val b = SemVer.parseOrNull(than) ?: return false
        return a > b
    }

    private fun latestRelease(catalog: CatalogId): String? = ListCatalogReleaseSummaries(catalog, limit = 1).query().firstOrNull()?.version

    private companion object {
        /** The kinds a template can use from another catalog, in the order the page lists them. */
        val BORROWABLE = listOf("stencil", "theme", "image", "font", "codeList")
    }
}

/**
 * What [content] uses of other catalogs, by the alias it names each by: its references (themes,
 * stencils, images, code lists, fonts, quality profiles), its default theme and its variants'
 * attributes. One definition for [CatalogBorrowing] and for whatever else decides that a declaration
 * is no longer used.
 */
internal fun catalogUses(content: app.epistola.suite.catalog.CatalogContent): List<Pair<String, BorrowedResource>> = content.dependencies.orEmpty().map { it.toBorrowed() } + settingUses(content)

/**
 * What the version uses of other catalogs outside its resources' references: the default theme the
 * catalog settings name, and the attributes of another catalog its variants carry
 * (`<alias>.<key>`, as [attributeCatalogs] reads them).
 */
private fun settingUses(content: app.epistola.suite.catalog.CatalogContent): List<Pair<String, BorrowedResource>> {
    val theme = content.catalog.defaultTheme?.let { ref -> ref.catalogKey?.let { it to BorrowedResource("theme", ref.key, null) } }
    val attributes = content.resourceDetails.values.map { it.resource }
        .filterIsInstance<app.epistola.catalog.protocol.TemplateResource>()
        .flatMap { template -> template.variants.orEmpty().flatMap { it.attributes.orEmpty().keys } }
        .mapNotNull { key -> attributeCatalogs(listOf(key)).singleOrNull()?.let { it.value to BorrowedResource("attribute", key.substringAfter('.'), null) } }
    return listOfNotNull(theme) + attributes
}

private fun DependencyRef.toBorrowed(): Pair<String, BorrowedResource> = when (this) {
    is DependencyRef.Theme -> catalogKey to BorrowedResource("theme", key, null)
    is DependencyRef.Stencil -> catalogKey to BorrowedResource("stencil", key, null)
    is DependencyRef.Image -> catalogKey to BorrowedResource("image", key, null)
    is DependencyRef.CodeList -> catalogKey to BorrowedResource("codeList", key, null)
    is DependencyRef.Font -> catalogKey to BorrowedResource("font", key, null)
    is DependencyRef.QualityProfile -> catalogKey to BorrowedResource("qualityProfile", key, null)
    is DependencyRef.DataType -> catalogKey to BorrowedResource("dataType", key, null)
}

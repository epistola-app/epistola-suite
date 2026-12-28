// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.dependencies

import app.epistola.catalog.protocol.CatalogResource
import app.epistola.suite.catalog.CatalogReferences
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.revisions.ReleaseContentAssembler
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantKey
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Where a draft reads another catalog's resources from: what its declarations say, so a draft
 * renders with what its release would be cut with (contract ADR 0003).
 *
 * - A declaration pinning a release reads that release's retained content.
 * - A declaration naming a draft reads that draft, live.
 * - A catalog only a pinned release depends on comes from the release that release pinned, nearest
 *   first, as rendering a release does.
 * - A catalog nothing declares is read live from its current version, as before declarations
 *   existed; writes declare what they reference, so this is a catalog upgraded from 1.x or a
 *   reference to one the tenant lacks.
 *
 * The catalog the draft belongs to is never in it: its own resources resolve in the draft.
 */
class DraftDependencyView internal constructor(
    val ownCatalog: CatalogId,
    private val sources: Map<CatalogId, Source>,
    /** For each catalog it reads, what its references' aliases mean there: its declarations, or the pins of the release it is read from. */
    private val aliases: Map<CatalogId, Map<String, CatalogId>>,
    private val assembler: ReleaseContentAssembler?,
    /** What an alias means in a catalog read live, which no declaration of this draft covers. */
    private val live: ((CatalogId, String) -> CatalogId?)?,
    /** What a release pins, by alias. */
    private val pins: (Source.Release) -> Map<String, Source.Release> = { emptyMap() },
) {
    /** One catalog's source. */
    sealed interface Source {
        /** A release, read from its retained content. */
        data class Release(val catalog: CatalogId, val version: String) : Source

        /** A draft, read live: its internal [versionId] and its public [key]. */
        data class Draft(val catalog: CatalogId, val versionId: UUID, val key: String) : Source
    }

    private val tenantKey: TenantKey get() = ownCatalog.tenantKey

    /**
     * The catalog a reference by [alias] means in content of [from] (ADR 0034, section 9): [from]
     * itself without an alias, else what [from]'s declarations, or the release it is read from, name
     * by it; null when nothing does.
     */
    fun resolve(from: CatalogId, alias: String?): CatalogId? = when {
        CatalogReferences.own(from, alias) -> from

        // A catalog nothing declares is read live: what the alias means there, else the tenant's one
        // catalog with that key, as before declarations existed.
        else -> aliases[from]?.get(alias) ?: live?.invoke(from, requireNotNull(alias))
    }

    /** Where [catalog] comes from, or null for the draft's own catalog and one nothing declares (live). */
    fun sourceOf(catalog: CatalogId): Source? = if (catalog == ownCatalog) null else sources[catalog]

    /** [catalog]'s release this draft reads, when it reads one. */
    fun releaseOf(catalog: CatalogId): Source.Release? = sourceOf(catalog) as? Source.Release

    /** [catalog]'s draft this draft reads, when it names one. */
    fun draftOf(catalog: CatalogId): Source.Draft? = sourceOf(catalog) as? Source.Draft

    /**
     * The release that content of release [from] means by [alias]: [from] itself without one, else the
     * one it pins; null when it pins none. Not [releaseOf]: two catalogs can pin different releases of
     * a third (ADR 0026), and content of each is read with its own.
     */
    fun releaseNamedBy(from: Source.Release, alias: String?): Source.Release? = if (CatalogReferences.own(from.catalog, alias)) from else pins(from)[alias]

    /** What a reference names: its [catalog], and the [release] of it that is read, null when it is read live or from a draft. */
    data class Named(val catalog: CatalogId, val release: Source.Release?)

    /**
     * What [alias] names in content of [from] at [version], null for a draft: content of a release
     * reads that release and the ones it pins, other content what this draft reads. Null when it names nothing.
     */
    fun named(from: CatalogId, version: String?, alias: String?): Named? {
        val pinned = version?.let { releaseNamedBy(Source.Release(from, it), alias) }
        val catalog = pinned?.catalog ?: resolve(from, alias) ?: return null
        return Named(catalog, pinned ?: releaseOf(catalog))
    }

    /** A resource of the release [catalog] is read from, or null when it reads no release or that one lacks it. */
    fun released(catalog: CatalogId, type: String, key: String): CatalogResource? = releaseOf(catalog)?.let { released(it, type, key) }

    /** A resource of [release], or null when that lacks it. */
    fun released(release: Source.Release, type: String, key: String): CatalogResource? = assembler?.readResource(release.catalog, release.version, type, key)

    /** Bytes a retained release holds under [contentHash]. */
    fun releasedBinary(contentHash: String): ByteArray? = assembler?.readBinary(tenantKey, contentHash)

    companion object {
        /** A view that reads every other catalog live: for a render outside any draft's declarations. */
        fun live(ownCatalog: CatalogId, references: CatalogReferences? = null): DraftDependencyView = DraftDependencyView(ownCatalog, emptyMap(), emptyMap(), null, references?.let { r -> { from: CatalogId, alias: String -> r.resolveInNext(from, alias) ?: r.uniqueByKey(from, alias) } })
    }
}

/** Builds [DraftDependencyView]s. */
@Component
class DraftDependencyViews(
    private val jdbi: Jdbi,
    private val store: CatalogDependencyStore,
    private val assembler: ReleaseContentAssembler,
    private val references: CatalogReferences,
) {
    /**
     * The view of version [at] of its catalog, by its declarations. A subscribed catalog's installed
     * release declares nothing of its own here, so it reads every other catalog live.
     */
    fun of(at: ContentVersion): DraftDependencyView = jdbi.withHandle<DraftDependencyView, Exception> { handle ->
        val catalog = at.catalog
        val sources = LinkedHashMap<CatalogId, DraftDependencyView.Source>()
        val aliases = LinkedHashMap<CatalogId, Map<String, CatalogId>>()
        val releases = ArrayDeque<DraftDependencyView.Source.Release>()
        val own = store.declarations(handle, at)
        aliases[catalog] = own.associate { it.alias to it.catalogIn(catalog.tenantKey) }
        for (declaration in own) {
            val other = declaration.catalogIn(catalog.tenantKey)
            if (other == catalog) continue
            val draftKey = declaration.draftId
            val version = declaration.releaseVersion
            val source = when {
                draftKey != null -> store.draftOf(handle, catalog.tenantKey, declaration, draftKey)
                    ?.let { (versionId, _) -> DraftDependencyView.Source.Draft(other, versionId, draftKey) }

                version != null -> DraftDependencyView.Source.Release(other, version).also(releases::addLast)

                else -> null
            } ?: continue
            sources[other] = source
        }
        val pinned = ConcurrentHashMap<DraftDependencyView.Source.Release, List<CatalogDependencyDeclaration>>()
        fun pinsOf(release: DraftDependencyView.Source.Release): List<CatalogDependencyDeclaration> = pinned.getOrPut(release) {
            jdbi.withHandle<List<CatalogDependencyDeclaration>, Exception> { store.releasePins(it, release.catalog, release.version) }
        }
        val visited = releases.toMutableSet()
        while (releases.isNotEmpty()) {
            val from = releases.removeFirst()
            val pins = pinsOf(from)
            aliases.putIfAbsent(from.catalog, pins.associate { it.alias to it.catalogIn(catalog.tenantKey) })
            for (pin in pins) {
                val version = pin.releaseVersion ?: continue
                val other = pin.catalogIn(catalog.tenantKey)
                if (other == catalog || other in sources) continue
                val release = DraftDependencyView.Source.Release(other, version)
                sources[other] = release
                if (visited.add(release)) releases.addLast(release)
            }
        }
        DraftDependencyView(
            catalog,
            sources,
            aliases,
            assembler,
            live = { from, alias ->
                // A catalog the version neither is nor pins: as this version declares it, else as its own next version does.
                (if (from == catalog) references.resolve(at, alias) else references.resolveInNext(from, alias)) ?: references.uniqueByKey(from, alias)
            },
            pins = { release ->
                pinsOf(release).mapNotNull { pin -> pin.releaseVersion?.let { pin.alias to DraftDependencyView.Source.Release(pin.catalogIn(catalog.tenantKey), it) } }.toMap()
            },
        )
    }
}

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
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Where a draft reads another catalog's resources from: what its declarations say, so a draft
 * renders with what its release would be cut with (contract ADR 0003).
 *
 * - A declaration pinning a release reads that release's retained content.
 * - A declaration naming a draft reads that draft, live, and what that draft uses by its declarations.
 * - A catalog only a pinned release or a named draft depends on comes from the release that one
 *   pinned, nearest first, as rendering a release does.
 * - A catalog nothing declares is read live from its current version, as before declarations
 *   existed; writes declare what they reference, so this is a catalog upgraded from 1.x or a
 *   reference to one the tenant lacks.
 *
 * The catalog the draft belongs to is never in it: its own resources resolve in the draft.
 */
class DraftDependencyView internal constructor(
    val ownCatalog: CatalogId,
    private val sources: Map<CatalogId, Source>,
    /** For each catalog it reads, what its references' aliases mean there: the declarations of the draft, or the pins of the release, it is read from. */
    private val aliases: Map<CatalogId, Map<String, CatalogId>>,
    private val assembler: ReleaseContentAssembler?,
    /** What an alias means in a catalog read live, which no declaration of this draft covers. */
    private val live: ((CatalogId, String) -> CatalogId?)?,
    /** What a release or a draft declares, by alias. */
    private val pins: (Source) -> Map<String, Source> = { emptyMap() },
) {
    /** One catalog's source. */
    sealed interface Source {
        val catalog: CatalogId

        /** A release, read from its retained content. */
        data class Release(override val catalog: CatalogId, val version: String) : Source

        /** A draft, read live: its internal [versionId] and its public [key]. */
        data class Draft(override val catalog: CatalogId, val versionId: UUID, val key: String) : Source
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
     * What a reference names: its [catalog], and the [source] of it that is read, null when it is read
     * live. [version] says which that is to [named], for the references of what is read there: null for
     * where this view reads the catalog itself.
     */
    data class Named(val catalog: CatalogId, val source: Source?, val version: String?) {
        val release: Source.Release? get() = source as? Source.Release
        val draft: Source.Draft? get() = source as? Source.Draft
    }

    /**
     * What [alias] names in content of [from] at [version] ([Named.version]). Not [sourceOf]: two
     * catalogs can use different versions of a third (ADR 0026), and content of each is read with its
     * own. Content of a release
     * reads that release and the ones it pins, content of a draft another one names that draft and what
     * it declares, other content what this draft reads. Null when it names nothing.
     */
    fun named(from: CatalogId, version: String?, alias: String?): Named? {
        val written = version?.let { sourceAt(from, it) }
        val pinned = if (CatalogReferences.own(from, alias)) written else (written ?: draftOf(from))?.let { pins(it)[alias] }
        val catalog = pinned?.catalog ?: resolve(from, alias) ?: return null
        val source = pinned ?: sourceOf(catalog)
        return Named(catalog, source, versionOf(source))
    }

    /** How content read from [source] says so: a release its version, a draft other than the one this view reads its id and key. */
    private fun versionOf(source: Source?): String? = when (source) {
        is Source.Release -> source.version
        is Source.Draft -> if (source == sourceOf(source.catalog)) null else "$DRAFT${source.versionId}:${source.key}"
        null -> null
    }

    private fun sourceAt(catalog: CatalogId, version: String): Source {
        if (!version.startsWith(DRAFT)) return Source.Release(catalog, version)
        val (id, key) = version.removePrefix(DRAFT).split(':', limit = 2)
        return Source.Draft(catalog, UUID.fromString(id), key)
    }

    /** A resource of the release [catalog] is read from, or null when it reads no release or that one lacks it. */
    fun released(catalog: CatalogId, type: String, key: String): CatalogResource? = releaseOf(catalog)?.let { released(it, type, key) }

    /** A resource of [release], or null when that lacks it. */
    fun released(release: Source.Release, type: String, key: String): CatalogResource? = assembler?.readResource(release.catalog, release.version, type, key)

    /** Bytes a retained release holds under [contentHash]. */
    fun releasedBinary(contentHash: String): ByteArray? = assembler?.readBinary(tenantKey, contentHash)

    companion object {
        /** What the version of content of a draft starts with; a release's is a version number. */
        private const val DRAFT = "draft:"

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
        val toFollow = ArrayDeque<DraftDependencyView.Source>()
        val own = store.declarations(handle, at)
        aliases[catalog] = own.associate { it.alias to it.catalogIn(catalog.tenantKey) }
        /** What [declaration] names, unless this view has a source for that catalog already: the nearest one is read. */
        fun follow(declaration: CatalogDependencyDeclaration) {
            val other = declaration.catalogIn(catalog.tenantKey)
            if (other == catalog || other in sources) return
            val source = sourceOf(handle, declaration, catalog.tenantKey) ?: return
            sources[other] = source
            toFollow.addLast(source)
        }
        own.forEach(::follow)
        val declared = ConcurrentHashMap<DraftDependencyView.Source, List<CatalogDependencyDeclaration>>()
        val pins = ConcurrentHashMap<DraftDependencyView.Source, Map<String, DraftDependencyView.Source>>()
        fun declarationsOf(source: DraftDependencyView.Source): List<CatalogDependencyDeclaration> = declared.getOrPut(source) {
            jdbi.withHandle<List<CatalogDependencyDeclaration>, Exception> {
                when (source) {
                    is DraftDependencyView.Source.Release -> store.releasePins(it, source.catalog, source.version)
                    is DraftDependencyView.Source.Draft -> store.declarations(it, ContentVersion(source.catalog, source.versionId))
                }
            }
        }
        while (toFollow.isNotEmpty()) {
            val from = toFollow.removeFirst()
            val declarations = declarationsOf(from)
            aliases.putIfAbsent(from.catalog, declarations.associate { it.alias to it.catalogIn(catalog.tenantKey) })
            declarations.forEach(::follow)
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
            pins = { source ->
                pins.getOrPut(source) {
                    jdbi.withHandle<Map<String, DraftDependencyView.Source>, Exception> { reading ->
                        declarationsOf(source).mapNotNull { pin -> sourceOf(reading, pin, catalog.tenantKey)?.let { pin.alias to it } }.toMap()
                    }
                }
            },
        )
    }

    /** The release or draft [declaration] names; null when it names neither, or a draft that is gone. */
    private fun sourceOf(handle: Handle, declaration: CatalogDependencyDeclaration, tenantKey: TenantKey): DraftDependencyView.Source? {
        val catalog = declaration.catalogIn(tenantKey)
        val draftKey = declaration.draftId
        return when {
            draftKey != null -> store.draftOf(handle, tenantKey, declaration, draftKey)?.let { (versionId, _) -> DraftDependencyView.Source.Draft(catalog, versionId, draftKey) }
            else -> declaration.releaseVersion?.let { DraftDependencyView.Source.Release(catalog, it) }
        }
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.catalog.protocol.CatalogThemeRef
import app.epistola.catalog.protocol.ThemeResource
import app.epistola.catalog.theme.ResolvedThemeBases
import app.epistola.catalog.theme.ScopedTheme
import app.epistola.catalog.theme.ThemeBaseFinding
import app.epistola.catalog.theme.ThemeBaseFindingCodes
import app.epistola.catalog.theme.ThemeBases
import app.epistola.catalog.theme.ThemeCatalog
import app.epistola.catalog.theme.ThemeLookup
import app.epistola.catalog.theme.ThemeScope
import app.epistola.suite.catalog.CatalogReferences
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.dependencies.CatalogDependencyStore
import app.epistola.suite.catalog.dependencies.DraftDependencyView
import app.epistola.suite.catalog.dependencies.DraftDependencyViews
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.ContentVersions
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import app.epistola.suite.validation.validate
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/** One of the themes a theme was resolved from: the catalog that holds it, on its [registry], and the release it is read from, null for a draft. */
data class ThemeChainEntry(val catalog: CatalogId, val registry: String, val version: String?, val key: ThemeKey, val name: String)

/**
 * A theme with what it inherits filled in (contract ADR 0015).
 *
 * @property chain the themes it came from, the strongest first: the theme itself, then its bases.
 * @property sources the index in [chain] of the theme that set each value, by JSON Pointer.
 */
data class InheritedTheme(val theme: Theme, val chain: List<ThemeChainEntry>, val sources: Map<String, Int>)

/** What following a theme's bases gave: [resolved], or null with the [findings] that say why not. */
class ThemeInheritanceResult internal constructor(
    /** The theme with what it inherits, or null when [findings] say why it cannot be followed. */
    val theme: Theme?,
    val findings: List<ThemeBaseFinding>,
    internal val bases: ResolvedThemeBases?,
    chain: () -> List<ThemeChainEntry>,
) {
    /** [theme] with the themes it came from, which are looked up only when asked for. */
    val resolved: InheritedTheme? by lazy { theme?.let { InheritedTheme(it, chain(), requireNotNull(bases).sources) } }
}

/**
 * Themes that inherit from other themes, as the suite stores them (contract ADR 0015). The merge is the
 * contract's ([ThemeBases]); this finds each base where the version that uses it reads it: in the
 * version itself, or in the release or draft its declarations name ([DraftDependencyView]).
 */
@Component
class ThemeInheritance(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
    private val themes: ThemeStore,
    private val dependencyStore: CatalogDependencyStore,
    private val dependencyViews: DraftDependencyViews,
) {
    /** [theme], of [catalog], with everything it inherits, as version [at] reads it. */
    fun resolve(theme: Theme, at: ContentVersion, dependencies: DraftDependencyView = dependencyViews.of(at)): ThemeInheritanceResult {
        val scope = Scope(theme.catalogId, at, dependencies, dependencies.sourceOf(theme.catalogId), dependencies.releaseOf(theme.catalogId)?.version)
        val resolution = ThemeBases.resolve(ScopedTheme(resource(theme), scope))
        return result(theme, at, resolution.resolved, resolution.findings)
    }

    private fun result(theme: Theme, at: ContentVersion, bases: ResolvedThemeBases?, findings: List<ThemeBaseFinding>) = ThemeInheritanceResult(
        theme = bases?.let { theme.with(it.theme) },
        chain = {
            bases?.chain.orEmpty().map { link ->
                val scope = link.scope as Scope
                ThemeChainEntry(scope.id, registryOf(scope.id), scope.release?.version ?: releasedAs(scope.id, at), ThemeKey.of(link.resource.key), link.resource.name)
            }
        },
        findings = findings,
        bases = bases,
    )

    /** The release [at] is, when it is a version of [catalog]; null for a draft. */
    private fun releasedAs(catalog: CatalogId, at: ContentVersion): String? = at.takeIf { it.catalog == catalog }?.versionId?.let { version ->
        jdbi.withHandle<String?, Exception> { handle ->
            handle.createQuery("SELECT version FROM catalog_versions WHERE tenant_key = :t AND version_id = :v AND state = 'released'")
                .bind("t", at.tenantKey).bind("v", version).mapTo(String::class.java).findOne().orElse(null)
        }
    }

    private fun registryOf(catalog: CatalogId): String = jdbi.withHandle<String, Exception> { handle ->
        handle.createQuery("SELECT registry FROM catalogs WHERE tenant_key = :t AND namespace = :n AND catalog_key = :k")
            .bind("t", catalog.tenantKey).bind("n", catalog.namespace).bind("k", catalog.key).mapTo(String::class.java).one()
    }

    /**
     * Makes other changes to what the themes of draft [at] inherit from wait until this transaction
     * ends. Taken before [requireSound]: two saves that each look fine can together make a cycle.
     */
    fun lockBases(handle: Handle, at: ContentVersion) {
        handle.createQuery("SELECT 1 FROM catalog_versions WHERE tenant_key = :t AND version_id = :v FOR NO KEY UPDATE")
            .bind("t", at.tenantKey)
            .bindVersion("v", at.versionId)
            .mapTo(Int::class.java)
            .findOne()
    }

    /**
     * Refuses what saving theme [key] of draft [at] on other bases made of them: a theme that inherits
     * from itself, or from too many, for the theme itself and for every theme of the draft that inherits
     * from it. A base that is not there is the save guard's to refuse, as for any reference
     * ([app.epistola.suite.catalog.revisions.DraftReferenceGuard]).
     */
    fun requireSound(handle: Handle, at: ContentVersion, key: ThemeKey) {
        val based = based(handle, at)
        val changed = based.firstOrNull { it.id == key } ?: return
        val foreign = changed.inheritsFrom.map { it.catalogKey }.filterNot { CatalogReferences.own(at.catalog, it) }
        val declared = if (foreign.isEmpty()) emptySet() else dependencyStore.declarations(handle, at).map { it.alias }.toSet()
        foreign.firstOrNull { it !in declared }?.let { alias ->
            throw ValidationException("inheritsFrom", "This catalog does not depend on '$alias': declare it as a dependency first", ValidationCode.DEPENDENCY_CATALOG_UNDECLARED)
        }
        val dependencies = dependencyViews.of(at)
        inheriting(based, key, at.catalog).forEach { theme ->
            resolve(theme, at, dependencies).findings.forEach { finding -> refusal(finding)?.let { throw it } }
        }
    }

    /** Refuses draft [at] while a theme of it cannot be resolved with its bases (contract ADR 0015 part 5). */
    fun requireResolvable(handle: Handle, at: ContentVersion) {
        val based = based(handle, at)
        if (based.isEmpty()) return
        val dependencies = dependencyViews.of(at)
        based.flatMap { resolve(it, at, dependencies).findings }.firstOrNull()?.let { finding ->
            throw refusal(finding) ?: ValidationException("inheritsFrom", "Theme '${finding.theme.key}': ${finding.message}", ValidationCode.CATALOG_REFERENCE_UNRESOLVED)
        }
    }

    /** The themes of [at] that inherit from another. */
    private fun based(handle: Handle, at: ContentVersion): List<Theme> = handle
        .createQuery("SELECT $THEME_COLUMNS FROM version_themes t WHERE t.tenant_key = :t AND t.version_id = :v AND jsonb_exists(COALESCE(t.payload -> 'resource', t.payload), 'inheritsFrom') ORDER BY t.id")
        .bind("t", at.tenantKey)
        .bindVersion("v", at.versionId)
        .map(ThemeRows.of(objectMapper, at.catalog))
        .list()

    /** Theme [key] and those of [based], the themes of a draft of [catalog] with bases, that inherit from it, directly or through others. */
    private fun inheriting(based: List<Theme>, key: ThemeKey, catalog: CatalogId): List<Theme> {
        val found = mutableSetOf(key.value)
        do {
            val more = based.filter { theme -> theme.id.value !in found && theme.inheritsFrom.any { CatalogReferences.own(catalog, it.catalogKey) && it.key in found } }
        } while (found.addAll(more.map { it.id.value }))
        return based.filter { it.id.value in found }
    }

    private fun refusal(finding: ThemeBaseFinding): ValidationException? = when (finding.code) {
        ThemeBaseFindingCodes.BASE_CYCLE -> ValidationException("inheritsFrom", "Theme '${finding.theme.key}': ${finding.message}", ValidationCode.THEME_BASE_CYCLE)
        ThemeBaseFindingCodes.TOO_MANY_BASES -> ValidationException("inheritsFrom", "Theme '${finding.theme.key}': ${finding.message}", ValidationCode.THEME_BASES_TOO_MANY)
        else -> null
    }

    private fun resource(theme: Theme): ThemeResource = themes.resource(theme.id.value, theme.fields())

    /**
     * Where the references of [id]'s themes lead, as version [at] reads them through [dependencies].
     * Themes of a release, or of a draft that is named, name others by what that one declares, as
     * rendering a release does; two of them can use different versions of one catalog. [version] says
     * which this is ([DraftDependencyView.Named.version]).
     */
    private inner class Scope(
        val id: CatalogId,
        private val at: ContentVersion,
        private val dependencies: DraftDependencyView,
        private val source: DraftDependencyView.Source?,
        private val version: String?,
    ) : ThemeScope {
        val release: DraftDependencyView.Source.Release? get() = source as? DraftDependencyView.Source.Release

        override val catalog = ThemeCatalog(registry = null, namespace = id.namespace, key = id.key.value, version = version)

        override fun find(alias: String?, key: String): ThemeLookup {
            val target = scopeOf(alias) ?: return ThemeLookup.UndeclaredAlias
            val themeKey = ThemeKey.validateOrNull(key) ?: return ThemeLookup.Missing
            val found = jdbi.withHandle<Theme?, Exception> { ThemeReads.get(it, objectMapper, target.version(it), themeKey) } ?: return ThemeLookup.Missing
            return ThemeLookup.Found(ScopedTheme(resource(found), target))
        }

        private fun scopeOf(alias: String?): Scope? {
            if (CatalogReferences.own(id, alias)) return this
            return dependencies.named(id, version, alias)?.let { Scope(it.catalog, at, dependencies, it.source, it.version) }
        }

        private fun version(handle: Handle) = ContentVersion(
            id,
            when (source) {
                is DraftDependencyView.Source.Release -> ContentVersions.release(handle, id, source.version)
                is DraftDependencyView.Source.Draft -> source.versionId
                null -> versionRead(handle, id, at, dependencies)
            },
        )
    }

    companion object {
        /**
         * The version of [catalog] that version [at] reads: the release or draft [dependencies] say it
         * uses, else [at] itself for its own catalog, else that catalog's next version. A release that
         * is not here reads nothing.
         */
        internal fun versionRead(handle: Handle, catalog: CatalogId, at: ContentVersion, dependencies: DraftDependencyView?): java.util.UUID? {
            val released = dependencies?.releaseOf(catalog)
            return when {
                released != null -> ContentVersions.release(handle, released.catalog, released.version)
                dependencies?.draftOf(catalog) != null -> dependencies.draftOf(catalog)?.versionId
                catalog == at.catalog -> at.versionId
                else -> ContentVersions.next(handle, catalog)
            }
        }
    }
}

/** [this] with the styling of [resolved]: what a theme says once its bases are filled in. */
private fun Theme.with(resolved: ThemeResource): Theme = copy(
    documentStyles = resolved.documentStyles.orEmpty().filterNonNull(),
    pageSettings = resolved.pageSettings,
    blockStylePresets = resolved.blockStylePresets?.let(::BlockStylePresets),
    spacingUnit = resolved.spacingUnit,
    defaultBlockStyles = resolved.defaultBlockStyles,
    inheritsFrom = emptyList(),
)

/**
 * Refuses [bases] for theme [id] when one has no key, one is named twice, or there are more than a theme can
 * ever have, before any is looked up. What they inherit from in turn counts too ([ThemeInheritance.requireSound]).
 */
internal fun validateBases(id: ThemeId, bases: List<CatalogThemeRef>) {
    validate("inheritsFrom", bases.all { ThemeKey.validateOrNull(it.key) != null }) { "Each theme to inherit from needs its key" }
    val twice = bases.groupBy { it.catalogKey.takeUnless { alias -> CatalogReferences.own(id.catalogId, alias) } to it.key }.values.firstOrNull { it.size > 1 }?.first()
    validate("inheritsFrom", twice == null) { "This names the theme '${twice?.key}' more than once: a theme inherits from each only once" }
    if (bases.size >= ThemeBases.MAX_THEMES) {
        throw ValidationException("inheritsFrom", "A theme and the themes it inherits from are at most ${ThemeBases.MAX_THEMES} themes", ValidationCode.THEME_BASES_TOO_MANY)
    }
}

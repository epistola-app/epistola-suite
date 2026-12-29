// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.releases

import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.ContentVersions
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.catalog.releases.writable
import app.epistola.suite.catalog.releases.writableVersionOf
import app.epistola.suite.catalog.requireCatalogEditable
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import app.epistola.suite.validation.validate
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/** A theme a catalog version names as its default: its key and the catalog it lives in. */
data class CatalogDefaultTheme(val themeKey: ThemeKey, val catalog: CatalogId) {
    val catalogKey: CatalogKey get() = catalog.key
}

/**
 * A block style preset a catalog version declares (contract ADR 0007); its themes style it. One that is
 * stored may break the rules: the 1.x upgrade copied presets as the themes had them. So they are checked
 * where a catalog is given its presets ([requireValid]), not where they are read.
 */
data class CatalogPreset(val key: String, val name: String, val description: String? = null) {
    /** Refuses a preset no catalog can declare. */
    fun requireValid() {
        validate("presets", isKey(key)) { "Preset key '$key' must be lowercase letters, digits and dashes, at most $MAX_KEY_LENGTH characters" }
        validate("presets", name.isNotBlank() && name.length <= MAX_NAME_LENGTH) { "Preset '$key' needs a name of at most $MAX_NAME_LENGTH characters" }
        validate("presets", (description?.length ?: 0) <= 500) { "The description of preset '$key' is longer than 500 characters" }
    }

    companion object {
        /** The key rule for presets: what themes already use as preset keys. */
        val PRESET_KEY = Regex("^[a-z][a-z0-9]*(?:-[a-z0-9]+)*$")

        /** The contract's limit (`CatalogPresets.KEY_MAX_LENGTH`). */
        const val MAX_KEY_LENGTH = 50

        const val MAX_NAME_LENGTH = 100

        /** Whether a catalog can declare a preset under [key]. */
        fun isKey(key: String): Boolean = PRESET_KEY.matches(key) && key.length <= MAX_KEY_LENGTH
    }
}

/** A catalog version's theme settings: the theme its inheriting templates render with, and its presets. */
data class CatalogThemeSettings(
    /** The theme a template that names none renders with; null renders with the rendering defaults alone. */
    val defaultTheme: CatalogDefaultTheme?,
    /** The presets the version declares, by key. */
    val presets: List<CatalogPreset>,
)

/**
 * The theme settings of a version of [catalog] (contract ADR 0007): [catalogVersion], or its next
 * version.
 */
data class GetCatalogThemeSettings(
    val catalog: CatalogId,
    override val catalogVersion: CatalogReleaseRef?,
) : Query<CatalogThemeSettings>,
    ReleaseReadable,
    RequiresPermission {
    override val tenantKey: TenantKey get() = catalog.tenantKey
    val catalogKey: CatalogKey get() = catalog.key
    override val permission get() = Permission.CATALOG_VIEW
}

@Component
class GetCatalogThemeSettingsHandler(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
) : QueryHandler<GetCatalogThemeSettings, CatalogThemeSettings> {
    override fun handle(query: GetCatalogThemeSettings): CatalogThemeSettings = jdbi.withHandle<CatalogThemeSettings, Exception> { handle ->
        val at = handle.versionOf(query.catalog, query)
        handle.createQuery(
            """
            SELECT r.resource_key AS theme_key, tc.namespace AS theme_catalog_namespace, tc.catalog_key AS theme_catalog_key, v.presets::text AS presets
            FROM catalog_versions v
            LEFT JOIN catalog_resources r ON r.tenant_key = v.tenant_key AND r.resource_id = v.default_theme_resource_id
            LEFT JOIN catalogs tc ON tc.tenant_key = r.tenant_key AND tc.catalog_id = r.catalog_id
            WHERE v.tenant_key = :t AND v.version_id = :v
            """,
        )
            .bind("t", query.tenantKey)
            .bindVersion("v", at.versionId)
            .map { rs, _ ->
                val themeKey = rs.getString("theme_key")
                CatalogThemeSettings(
                    defaultTheme = themeKey?.let { CatalogDefaultTheme(ThemeKey.of(it), CatalogId(rs.getString("theme_catalog_namespace"), CatalogKey.of(rs.getString("theme_catalog_key")), query.catalog.tenantId)) },
                    presets = presetsOf(objectMapper, rs.getString("presets")),
                )
            }
            .findOne()
            .orElse(CatalogThemeSettings(defaultTheme = null, presets = emptyList()))
    }
}

/** The presets stored as `[{key, name, description}]`. */
internal fun presetsOf(objectMapper: ObjectMapper, json: String?): List<CatalogPreset> {
    if (json.isNullOrBlank()) return emptyList()
    return objectMapper.readTree(json).iterator().asSequence().toList().map { node ->
        CatalogPreset(
            key = node.get("key").asString(),
            name = node.get("name")?.takeUnless { it.isNull }?.asString() ?: node.get("key").asString(),
            description = node.get("description")?.takeUnless { it.isNull }?.asString(),
        )
    }
}

/**
 * Sets the default theme of draft [catalogVersion] of [catalog], else of its next version (contract ADR 0007): the theme a
 * template that names none renders with. [theme] may live in the catalog itself or in another one,
 * which the catalog then declares it uses; null clears it. A theme of another catalog is looked for
 * where the version reads that catalog from: the release its declaration pins, or the draft it
 * names; only a catalog it does not declare yet is read from its next version.
 */
data class SetCatalogDefaultTheme(
    val catalog: CatalogId,
    val theme: CatalogDefaultTheme?,
    override val catalogVersion: CatalogReleaseRef?,
) : Command<CatalogThemeSettings>,
    CatalogReleaseScoped,
    RequiresPermission {
    override val tenantKey: TenantKey get() = catalog.tenantKey
    val catalogKey: CatalogKey get() = catalog.key
    override val permission get() = Permission.TEMPLATE_EDIT
}

@Component
class SetCatalogDefaultThemeHandler(
    private val jdbi: Jdbi,
    private val dependencyStore: app.epistola.suite.catalog.dependencies.CatalogDependencyStore,
) : CommandHandler<SetCatalogDefaultTheme, CatalogThemeSettings> {
    override fun handle(command: SetCatalogDefaultTheme): CatalogThemeSettings {
        requireCatalogEditable(command.catalog)
        val at = jdbi.withHandle<ContentVersion, Exception> { it.versionOf(command.catalog, command) }
        jdbi.useHandle<Exception> { handle ->
            // A theme of another catalog is a use of it: one the version does not declare is refused,
            // as every reference to an undeclared catalog is (contract ADR 0003, DraftReferenceGuard).
            command.theme?.catalog?.takeIf { it != command.catalog }?.let { other ->
                if (dependencyStore.declarations(handle, at).none { it.catalogIn(command.tenantKey) == other }) {
                    throw ValidationException(
                        "defaultTheme",
                        "This catalog does not depend on ${other.key.value}: declare it as a dependency first, then use what it has.",
                        ValidationCode.CATALOG_NOT_DECLARED,
                    )
                }
            }
            val resourceId = command.theme?.let { theme -> themeIdentity(handle, at, theme) }
            handle.writable(at)
            handle.createUpdate("UPDATE catalog_versions SET default_theme_resource_id = :theme WHERE tenant_key = :t AND version_id = :v")
                .bind("t", command.tenantKey)
                .bindVersion("v", at.versionId)
                .bind("theme", resourceId)
                .execute()
        }
        return GetCatalogThemeSettings(command.catalog, command.catalogVersion).query()
    }

    /**
     * The identity of [theme] where version [at] reads its catalog from: its own content, the release
     * its declaration of that catalog pins, the draft it names, or, undeclared (or pinning nothing),
     * that catalog's next version.
     */
    private fun themeIdentity(handle: org.jdbi.v3.core.Handle, at: ContentVersion, theme: CatalogDefaultTheme): java.util.UUID {
        val tenantKey = at.tenantKey
        val name = "${theme.catalog.address}/${theme.themeKey.value}"
        val declaration = theme.catalog.takeIf { it != at.catalog }
            ?.let { other -> dependencyStore.declarations(handle, at).firstOrNull { it.catalogIn(tenantKey) == other } }
        val draftKey = declaration?.draftId
        val pinned = declaration?.releaseVersion
        return when {
            draftKey != null -> {
                val (versionId, label) = dependencyStore.draftOf(handle, tenantKey, declaration, draftKey)
                    ?: throw ValidationException("defaultTheme", "Theme '$name' cannot be looked up: the draft of '${theme.catalogKey.value}' this catalog uses is gone")
                // That draft's themes, read where every version's are (ADR 0033).
                themeIn(handle, tenantKey, versionId, theme)
                    ?: throw ValidationException("defaultTheme", "Theme '$name' is not in $label of '${theme.catalogKey.value}', which this catalog uses")
            }

            pinned != null -> themeIn(handle, tenantKey, ContentVersions.release(handle, theme.catalog, pinned), theme)
                ?: throw ValidationException("defaultTheme", "Theme '$name' is not in v$pinned of '${theme.catalogKey.value}', the release this catalog uses")

            // Its own catalog: this version. Another, undeclared or pinning nothing: its next version.
            else -> themeIn(handle, tenantKey, if (theme.catalog == at.catalog) at.versionId else ContentVersions.next(handle, theme.catalog), theme)
                ?: throw ValidationException("defaultTheme", "Theme '$name' does not exist")
        }
    }

    /** The identity of [theme] in version [versionId], or null when it holds none. */
    private fun themeIn(handle: org.jdbi.v3.core.Handle, tenantKey: TenantKey, versionId: java.util.UUID?, theme: CatalogDefaultTheme): java.util.UUID? = handle
        .createQuery("SELECT resource_id FROM version_themes WHERE tenant_key = :t AND version_id = :v AND id = :theme")
        .bind("t", tenantKey)
        .bindVersion("v", versionId)
        .bind("theme", theme.themeKey)
        .mapTo(java.util.UUID::class.java)
        .findOne()
        .orElse(null)
}

/**
 * Sets the presets draft [catalogVersion] of [catalog], else its next version, declares (contract ADR 0007), replacing
 * them. Keys are unique.
 */
data class SetCatalogPresets(
    val catalog: CatalogId,
    val presets: List<CatalogPreset>,
    override val catalogVersion: CatalogReleaseRef?,
) : Command<CatalogThemeSettings>,
    CatalogReleaseScoped,
    RequiresPermission {
    override val tenantKey: TenantKey get() = catalog.tenantKey
    val catalogKey: CatalogKey get() = catalog.key
    override val permission get() = Permission.TEMPLATE_EDIT

    init {
        val duplicates = presets.groupBy { it.key }.filterValues { it.size > 1 }.keys
        validate("presets", duplicates.isEmpty()) { "Preset keys must be unique: ${duplicates.joinToString(", ")}" }
        presets.forEach { it.requireValid() }
    }
}

@Component
class SetCatalogPresetsHandler(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
) : CommandHandler<SetCatalogPresets, CatalogThemeSettings> {
    override fun handle(command: SetCatalogPresets): CatalogThemeSettings {
        requireCatalogEditable(command.catalog)
        val json = objectMapper.writeValueAsString(command.presets.sortedBy { it.key }.map { mapOf("key" to it.key, "name" to it.name, "description" to it.description) })
        jdbi.useHandle<Exception> { handle ->
            val at = handle.writableVersionOf(command.catalog, command)
            handle.createUpdate("UPDATE catalog_versions SET presets = CAST(:presets AS JSONB) WHERE tenant_key = :t AND version_id = :v")
                .bind("t", command.tenantKey)
                .bindVersion("v", at.versionId)
                .bind("presets", json)
                .execute()
        }
        return GetCatalogThemeSettings(command.catalog, command.catalogVersion).query()
    }
}

/** A preset the content of a catalog may use (contract ADR 0007), and the catalog that declares it. */
data class AvailablePreset(val key: String, val name: String, val description: String?, val catalog: CatalogId) {
    val catalogKey: CatalogKey get() = catalog.key
}

/**
 * The presets the content of [catalogKey] may use (contract ADR 0007): the ones its version declares,
 * then those its dependencies declare, each key once (the catalog's own first). Empty when none of them
 * declares any; the editor then falls back to the presets its theme styles.
 */
data class GetAvailablePresets(
    val catalog: CatalogId,
    override val catalogVersion: CatalogReleaseRef?,
) : Query<List<AvailablePreset>>,
    ReleaseReadable,
    RequiresPermission {
    override val tenantKey: TenantKey get() = catalog.tenantKey
    val catalogKey: CatalogKey get() = catalog.key
    override val permission get() = Permission.CATALOG_VIEW
}

@Component
class GetAvailablePresetsHandler : QueryHandler<GetAvailablePresets, List<AvailablePreset>> {
    override fun handle(query: GetAvailablePresets): List<AvailablePreset> {
        val own = GetCatalogThemeSettings(query.catalog, query.catalogVersion).query().presets
            .map { AvailablePreset(it.key, it.name, it.description, query.catalog) }
        // Each dependency by the catalog its declaration names (ADR 0034, section 9).
        val fromDependencies = app.epistola.suite.catalog.queries.ListCatalogDependencies(query.catalog, query.catalogVersion).query()
            .map { it.catalogIn(query.tenantKey) }
            .distinct()
            // A dependency's presets as its next version declares them, as before.
            .flatMap { dependency -> GetCatalogThemeSettings(dependency, catalogVersion = null).query().presets.map { AvailablePreset(it.key, it.name, it.description, dependency) } }
        return (own + fromDependencies).distinctBy { it.key }
    }
}

/**
 * The block style presets a template or stencil may name (contract ADR 0007): once its catalog declares
 * presets, a block naming one that is not among the available presets is refused when saved. A catalog
 * that declares none is not checked, whatever the catalogs it depends on declare, so older content and
 * imported archives keep working.
 */
object PresetUse {
    fun requireAvailable(
        catalog: CatalogId,
        document: app.epistola.suite.templates.model.TemplateDocument,
        catalogVersion: CatalogReleaseRef? = null,
    ) {
        val named = document.nodes.values.mapNotNull { it.stylePreset?.takeIf(String::isNotBlank) }.toSet()
        if (named.isEmpty()) return
        if (GetCatalogThemeSettings(catalog, catalogVersion).query().presets.isEmpty()) return
        val available = GetAvailablePresets(catalog, catalogVersion).query().map { it.key }.toSet()
        val unknown = (named - available).sorted()
        if (unknown.isNotEmpty()) {
            throw ValidationException(
                "templateModel",
                "Preset ${unknown.joinToString(", ") { "'$it'" }} is not one of this catalog's presets. Declare it on the catalog's Details page, or choose another.",
                app.epistola.suite.validation.ValidationCode.TEMPLATE_STYLE_PRESET_UNKNOWN,
            )
        }
    }
}

/**
 * The theme settings release [version] of [catalogKey] was published with (contract ADR 0007), read
 * from what it froze; empty settings for a release published before catalogs had them.
 */
data class GetReleasedThemeSettings(
    val catalog: CatalogId,
    val version: String,
) : Query<CatalogThemeSettings>,
    RequiresPermission {
    override val tenantKey: TenantKey get() = catalog.tenantKey
    val catalogKey: CatalogKey get() = catalog.key
    override val permission get() = Permission.CATALOG_VIEW
}

@Component
class GetReleasedThemeSettingsHandler(
    private val assembler: app.epistola.suite.catalog.revisions.ReleaseContentAssembler,
    private val references: app.epistola.suite.catalog.CatalogReferences,
    private val jdbi: org.jdbi.v3.core.Jdbi,
) : QueryHandler<GetReleasedThemeSettings, CatalogThemeSettings> {
    override fun handle(query: GetReleasedThemeSettings): CatalogThemeSettings {
        val info = assembler.readCatalogInfo(query.catalog, query.version)
            ?: return CatalogThemeSettings(defaultTheme = null, presets = emptyList())
        return CatalogThemeSettings(
            // Its catalog by alias, from the release's pins (ADR 0034, section 9).
            defaultTheme = info.defaultTheme?.let { theme ->
                jdbi.withHandle<CatalogId?, Exception> { references.resolveInRelease(it, query.catalog, query.version, theme.catalogKey) }
                    ?.let { CatalogDefaultTheme(ThemeKey.of(theme.key), it) }
            },
            presets = info.presets.map { CatalogPreset(it.key, it.name, it.description) },
        )
    }
}

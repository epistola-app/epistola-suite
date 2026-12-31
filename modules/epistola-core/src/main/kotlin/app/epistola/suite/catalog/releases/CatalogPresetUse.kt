// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.releases

import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.requireCatalogEditable
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.validation.validate
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/** A template or stencil whose blocks name a preset. */
data class PresetUser(val kind: String, val name: String, val catalogKey: String)

/**
 * Where the presets of [catalog] are named by a block, by preset key: in its own version
 * [catalogVersion] (else its next one), and in the next version of each catalog that depends on it.
 */
data class GetPresetUsage(
    val catalog: CatalogId,
    override val catalogVersion: CatalogReleaseRef?,
) : Query<Map<String, List<PresetUser>>>,
    ReleaseReadable,
    RequiresPermission {
    override val tenantKey: TenantKey get() = catalog.tenantKey
    override val permission get() = Permission.CATALOG_VIEW
}

@Component
class GetPresetUsageHandler(private val jdbi: Jdbi) : QueryHandler<GetPresetUsage, Map<String, List<PresetUser>>> {
    override fun handle(query: GetPresetUsage): Map<String, List<PresetUser>> = jdbi.withHandle<Map<String, List<PresetUser>>, Exception> { handle ->
        val at = handle.versionOf(query.catalog, query)
        handle.createQuery(
            """
            WITH versions AS (
                SELECT CAST(:v AS UUID) AS version_id, CAST(:key AS TEXT) AS catalog_key
                UNION
                SELECT c.next_version_id, c.catalog_key
                FROM catalogs c
                JOIN catalog_version_dependencies d ON d.tenant_key = c.tenant_key AND d.version_id = c.next_version_id
                WHERE c.tenant_key = :t AND d.namespace = :namespace AND d.dependency_key = :key
            )
            SELECT DISTINCT n.value ->> 'stylePreset' AS preset, used.kind, used.name, used.catalog_key
            FROM (
                SELECT 'template' AS kind, dt.name, versions.catalog_key, tv.template_model AS content
                FROM versions
                JOIN version_template_variants tv ON tv.tenant_key = :t AND tv.version_id = versions.version_id
                JOIN version_templates dt ON dt.tenant_key = tv.tenant_key AND dt.version_id = tv.version_id AND dt.resource_id = tv.template_resource_id
                UNION ALL
                SELECT 'stencil', s.name, versions.catalog_key, s.content
                FROM versions
                JOIN version_stencils s ON s.tenant_key = :t AND s.version_id = versions.version_id
            ) used
            CROSS JOIN LATERAL jsonb_each(used.content -> 'nodes') AS n(key, value)
            WHERE COALESCE(n.value ->> 'stylePreset', '') <> ''
            ORDER BY preset, used.name, used.kind, used.catalog_key
            """,
        )
            .bind("t", query.tenantKey)
            .bindVersion("v", at.versionId)
            .bind("namespace", query.catalog.namespace)
            .bind("key", query.catalog.key.value)
            .map { rs, _ -> rs.getString("preset") to PresetUser(rs.getString("kind"), rs.getString("name"), rs.getString("catalog_key")) }
            .list()
            .groupBy({ it.first }, { it.second })
    }
}

/**
 * Adds [preset] to the presets [catalog] declares, so its templates and stencils can name it and each
 * of its themes can style it (contract ADR 0007).
 *
 * The first preset a catalog declares turns on the check that its blocks name only available ones
 * ([PresetUse]). So that does not refuse content that works today, the presets its themes style and
 * its blocks name are declared along with it, but for those a catalog it depends on declares.
 */
data class DeclareCatalogPreset(
    val catalog: CatalogId,
    val preset: CatalogPreset,
    override val catalogVersion: CatalogReleaseRef?,
) : Command<List<AvailablePreset>>,
    CatalogReleaseScoped,
    RequiresPermission {
    override val tenantKey: TenantKey get() = catalog.tenantKey
    override val permission get() = Permission.TEMPLATE_EDIT

    init {
        preset.requireValid()
    }
}

@Component
class DeclareCatalogPresetHandler(private val jdbi: Jdbi) : CommandHandler<DeclareCatalogPreset, List<AvailablePreset>> {
    override fun handle(command: DeclareCatalogPreset): List<AvailablePreset> {
        requireCatalogEditable(command.catalog)
        jdbi.useHandle<Exception> { handle ->
            // Two presets declared at once must both stay: the second waits, then reads the first.
            handle.createQuery("SELECT 1 FROM catalog_versions WHERE tenant_key = :t AND version_id = :v FOR UPDATE")
                .bind("t", command.tenantKey)
                .bindVersion("v", handle.writableVersionOf(command.catalog, command).versionId)
                .mapTo(Int::class.java)
                .one()
        }
        val declared = GetCatalogThemeSettings(command.catalog, command.catalogVersion).query().presets
        validate("presets", declared.none { it.key == command.preset.key }) { "This catalog already has a preset '${command.preset.key}'" }
        val inUse = if (declared.isEmpty()) presetsInUse(command) else emptyList()
        SetCatalogPresets(command.catalog, (declared + command.preset + inUse).distinctBy { it.key }, command.catalogVersion).execute()
        return GetAvailablePresets(command.catalog, command.catalogVersion).query()
    }

    private fun presetsInUse(command: DeclareCatalogPreset): List<CatalogPreset> {
        val available = GetAvailablePresets(command.catalog, command.catalogVersion).query().map { it.key }.toSet()
        val styled = jdbi.withHandle<Map<String, String>, Exception> { handle -> styledPresets(handle, handle.versionOf(command.catalog, command)) }
        val named = GetPresetUsage(command.catalog, command.catalogVersion).query()
            .filterValues { users -> users.any { it.catalogKey == command.catalog.key.value } }.keys
        val undeclarable = (named - available).filterNot(CatalogPreset::isKey).sorted()
        validate("presets", undeclarable.isEmpty()) {
            "Blocks of this catalog use the preset ${undeclarable.joinToString(", ") { "'$it'" }}, whose key a catalog cannot have: choose another preset for them first"
        }
        return (styled.keys + named - available).filter(CatalogPreset::isKey).sorted()
            .map { key -> CatalogPreset(key, styled[key]?.takeIf(String::isNotBlank)?.take(CatalogPreset.MAX_NAME_LENGTH) ?: key) }
    }

    /** The presets the themes of version [at] style, by key, with the label one of them gives it. */
    private fun styledPresets(handle: Handle, at: ContentVersion): Map<String, String> = handle.createQuery(
        """
        SELECT p.key AS preset, MIN(COALESCE(p.value ->> 'label', '')) AS label
        FROM version_themes t CROSS JOIN LATERAL jsonb_each(COALESCE(t.block_style_presets, '{}'::jsonb)) AS p(key, value)
        WHERE t.tenant_key = :t AND t.version_id = :v
        GROUP BY p.key
        """,
    )
        .bind("t", at.tenantKey)
        .bindVersion("v", at.versionId)
        .map { rs, _ -> rs.getString("preset") to rs.getString("label") }
        .list()
        .toMap()
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.commands

import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.inVersionOrNext
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantKey
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/** The catalog rows an import writes and the dependency probe it runs; callers own the transaction. */
@Component
class CatalogImportRows(
    private val jdbi: Jdbi,
    private val references: app.epistola.suite.catalog.CatalogReferences,
) {
    /**
     * The archive's theme settings (contract ADR 0007) on version [at], which it was imported into: its
     * default theme, found among the themes the import put in place (or in the catalog it names), and
     * the presets it declares. A default theme that is not there is left unset rather than failing the
     * import; the validator already checked it resolves.
     */
    fun updateThemeSettings(at: ContentVersion, info: app.epistola.catalog.protocol.CatalogInfo, objectMapper: tools.jackson.databind.ObjectMapper) {
        // The catalog its alias names, by what the version declares (stored before this, ADR 0034, section 9).
        val themeCatalog = info.defaultTheme?.let { references.resolveReceived(at, it.catalogKey, null) }
        val presets = objectMapper.writeValueAsString(info.presets.sortedBy { it.key }.map { mapOf("key" to it.key, "name" to it.name, "description" to it.description) })
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate(
                """
                UPDATE catalog_versions SET
                    default_theme_resource_id = (
                        SELECT th.resource_id FROM version_themes th
                        WHERE th.tenant_key = :t AND th.catalog_id = ${catalogAt("t", "themeCatalog")} AND th.id = CAST(:theme AS TEXT)
                          AND ${inVersionOrNext("th", "v")}
                    ),
                    presets = CAST(:presets AS JSONB)
                WHERE tenant_key = :t AND version_id = :v
                """,
            )
                .bind("t", at.tenantKey)
                .bindVersion("v", at.versionId)
                .bindCatalog("themeCatalog", themeCatalog)
                .bind("theme", info.defaultTheme?.key)
                .bind("presets", presets)
                .execute()
        }
    }

    fun touchImportedAt(catalog: CatalogId) {
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate("UPDATE catalogs SET imported_at = NOW() WHERE tenant_key = :t AND catalog_id = epistola_catalog_id(:t, :c_ns, :c)")
                .bind("t", catalog.tenantKey)
                .bindCatalog("c", catalog)
                .execute()
        }
    }

    /**
     * Inserts an empty catalog row for a release received from [sourceUrl] (null for an archive
     * somebody uploaded); the database opens its next version.
     */
    fun insertCatalog(
        catalog: CatalogId,
        name: String,
        description: String?,
        sourceUrl: String?,
        registry: String,
    ) {
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate(
                """
                INSERT INTO catalogs (catalog_key, tenant_key, registry, namespace, name, description, source_url, created_at, updated_at)
                VALUES (:c, :t, :registry, :namespace, :name, :description, :sourceUrl, NOW(), NOW())
                """,
            )
                .bindCatalog("c", catalog)
                .bind("registry", registry)
                .bind("namespace", catalog.namespace)
                .bind("t", catalog.tenantKey)
                .bind("name", name)
                .bind("description", description)
                .bind("sourceUrl", sourceUrl)
                .execute()
        }
    }

    /**
     * The catalog as a received release describes it: its name, description and metadata, its
     * content changed now. The release it received is the installed one once it is recorded
     * ([RecordInstalledRelease] moves the next version to it). Run last, only on a fully successful
     * import.
     */
    fun updateReceived(
        catalog: CatalogId,
        name: String,
        description: String?,
        catalogMetadataJson: String,
    ) {
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate(
                """
                UPDATE catalogs
                SET name = :name, description = :description, catalog_metadata = :catalogMetadata::jsonb,
                    content_updated_at = NOW(), updated_at = NOW()
                WHERE tenant_key = :t AND catalog_id = epistola_catalog_id(:t, :c_ns, :c)
                """,
            )
                .bind("t", catalog.tenantKey)
                .bindCatalog("c", catalog)
                .bind("name", name)
                .bind("description", description)
                .bind("catalogMetadata", catalogMetadataJson)
                .execute()
        }
    }

    /** The catalog's name, description and metadata from a restored archive. */
    fun updateMetadata(
        catalog: CatalogId,
        name: String,
        description: String?,
        catalogMetadataJson: String,
    ) {
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate(
                """
                UPDATE catalogs
                SET name = :name, description = :description, catalog_metadata = :catalogMetadata::jsonb,
                    content_updated_at = NOW(), updated_at = NOW()
                WHERE tenant_key = :t AND catalog_id = epistola_catalog_id(:t, :c_ns, :c)
                """,
            )
                .bind("t", catalog.tenantKey)
                .bindCatalog("c", catalog)
                .bind("name", name)
                .bind("description", description)
                .bind("catalogMetadata", catalogMetadataJson)
                .execute()
        }
    }

    /**
     * Checks all dependencies in a single query per resource type.
     * Returns the list of dependencies that do NOT exist in the target system.
     */
    fun findMissingDependencies(
        tenantKey: TenantKey,
        deps: List<app.epistola.catalog.protocol.DependencyRef>,
    ): List<app.epistola.catalog.protocol.DependencyRef> {
        if (deps.isEmpty()) return emptyList()

        val found = mutableSetOf<String>() // unique key per dependency

        jdbi.withHandle<Unit, Exception> { handle ->
            // Catalog-scoped: themes
            val themeDeps = deps.filterIsInstance<app.epistola.catalog.protocol.DependencyRef.Theme>()
            if (themeDeps.isNotEmpty()) {
                handle.createQuery("SELECT rc.catalog_key, th.id FROM version_themes th JOIN catalogs rc ON rc.tenant_key = th.tenant_key AND rc.catalog_id = th.catalog_id AND rc.next_version_id = th.version_id WHERE th.tenant_key = :tenantKey AND th.id IN (<slugs>)")
                    .bind("tenantKey", tenantKey)
                    .bindList("slugs", themeDeps.map { it.key })
                    .map { rs, _ -> "theme:${rs.getString("catalog_key")}:${rs.getString("id")}" }
                    .list()
                    .let { found.addAll(it) }
            }

            // Catalog-scoped: stencils
            val stencilDeps = deps.filterIsInstance<app.epistola.catalog.protocol.DependencyRef.Stencil>()
            if (stencilDeps.isNotEmpty()) {
                handle.createQuery("SELECT rc.catalog_key, st.id FROM version_stencils st JOIN catalogs rc ON rc.tenant_key = st.tenant_key AND rc.catalog_id = st.catalog_id AND rc.next_version_id = st.version_id WHERE st.tenant_key = :tenantKey AND st.id IN (<slugs>)")
                    .bind("tenantKey", tenantKey)
                    .bindList("slugs", stencilDeps.map { it.key })
                    .map { rs, _ -> "stencil:${rs.getString("catalog_key")}:${rs.getString("id")}" }
                    .list()
                    .let { found.addAll(it) }
            }

            // Catalog-scoped: images. This probe matched tenant-wide until wire v7, which was
            // only ever safe because an image's slug was a generated UUID -- two catalogs can both
            // hold a `logo`, and a match in the wrong one reported a dependency as satisfied that
            // was not. The dependency names its catalog now, so the probe can too.
            val imageDeps = deps.filterIsInstance<app.epistola.catalog.protocol.DependencyRef.Image>()
            if (imageDeps.isNotEmpty()) {
                handle.createQuery(
                    "SELECT rc.catalog_key, a.id::text AS id FROM version_images a JOIN catalogs rc ON rc.tenant_key = a.tenant_key AND rc.catalog_id = a.catalog_id AND rc.next_version_id = a.version_id WHERE a.tenant_key = :tenantKey AND a.id::text IN (<slugs>)",
                )
                    .bind("tenantKey", tenantKey)
                    .bindList("slugs", imageDeps.map { it.key })
                    .map { rs, _ -> "image:${rs.getString("catalog_key")}:${rs.getString("id")}" }
                    .list()
                    .let { found.addAll(it) }
            }

            // Catalog-scoped: code lists. Matches the same `catalog_key + slug`
            // shape as themes/stencils so the look-up cost is one PK probe.
            val codeListDeps = deps.filterIsInstance<app.epistola.catalog.protocol.DependencyRef.CodeList>()
            if (codeListDeps.isNotEmpty()) {
                handle.createQuery("SELECT rc.catalog_key, cl.id AS slug FROM version_code_lists cl JOIN catalogs rc ON rc.tenant_key = cl.tenant_key AND rc.catalog_id = cl.catalog_id AND rc.next_version_id = cl.version_id WHERE cl.tenant_key = :tenantKey AND cl.id IN (<slugs>)")
                    .bind("tenantKey", tenantKey)
                    .bindList("slugs", codeListDeps.map { it.key })
                    .map { rs, _ -> "codeList:${rs.getString("catalog_key")}:${rs.getString("slug")}" }
                    .list()
                    .let { found.addAll(it) }
            }

            // Catalog-scoped: fonts. Same `catalog_key + slug` PK-probe shape
            // as themes/stencils/code lists.
            val fontDeps = deps.filterIsInstance<app.epistola.catalog.protocol.DependencyRef.Font>()
            if (fontDeps.isNotEmpty()) {
                handle.createQuery("SELECT rc.catalog_key, fo.slug FROM version_fonts fo JOIN catalogs rc ON rc.tenant_key = fo.tenant_key AND rc.catalog_id = fo.catalog_id AND rc.next_version_id = fo.version_id WHERE fo.tenant_key = :tenantKey AND fo.slug IN (<slugs>)")
                    .bind("tenantKey", tenantKey)
                    .bindList("slugs", fontDeps.map { it.key })
                    .map { rs, _ -> "font:${rs.getString("catalog_key")}:${rs.getString("slug")}" }
                    .list()
                    .let { found.addAll(it) }
            }

            // Catalog-scoped: data types (ADR 0061). Same probe on the catalog's next version.
            val dataTypeDeps = deps.filterIsInstance<app.epistola.catalog.protocol.DependencyRef.DataType>()
            if (dataTypeDeps.isNotEmpty()) {
                handle.createQuery("SELECT rc.catalog_key, dt.id AS slug FROM version_data_types dt JOIN catalogs rc ON rc.tenant_key = dt.tenant_key AND rc.catalog_id = dt.catalog_id AND rc.next_version_id = dt.version_id WHERE dt.tenant_key = :tenantKey AND dt.id IN (<slugs>)")
                    .bind("tenantKey", tenantKey)
                    .bindList("slugs", dataTypeDeps.map { it.key })
                    .map { rs, _ -> "dataType:${rs.getString("catalog_key")}:${rs.getString("slug")}" }
                    .list()
                    .let { found.addAll(it) }
            }
        }

        return deps.filter { dep ->
            when (dep) {
                is app.epistola.catalog.protocol.DependencyRef.Theme -> "theme:${dep.catalogKey}:${dep.key}" !in found

                is app.epistola.catalog.protocol.DependencyRef.Stencil -> "stencil:${dep.catalogKey}:${dep.key}" !in found

                is app.epistola.catalog.protocol.DependencyRef.Image -> "image:${dep.catalogKey}:${dep.key}" !in found

                is app.epistola.catalog.protocol.DependencyRef.CodeList -> "codeList:${dep.catalogKey}:${dep.key}" !in found

                is app.epistola.catalog.protocol.DependencyRef.Font -> "font:${dep.catalogKey}:${dep.key}" !in found

                // The suite stores no quality profiles yet, so one named in another catalog is never there.
                is app.epistola.catalog.protocol.DependencyRef.QualityProfile -> true

                is app.epistola.catalog.protocol.DependencyRef.DataType -> "dataType:${dep.catalogKey}:${dep.key}" !in found
            }
        }
    }
}

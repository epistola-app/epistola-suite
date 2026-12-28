// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes.queries

import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.inVersionOrNext
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.addressedVersion
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

private const val DEFAULT_USAGE_PAGE_SIZE = 50
private const val MAX_USAGE_PAGE_SIZE = 100

enum class ThemeUsageSource {
    VARIANT_OVERRIDE,
    TEMPLATE_DEFAULT,
    CATALOG_DEFAULT,
}

data class ThemeUsage(
    val templateKey: TemplateKey,
    val templateCatalogKey: CatalogKey,
    val templateName: String,
    val variantKey: VariantKey,
    val variantTitle: String,
    val source: ThemeUsageSource,
    /** The namespace of the template's catalog: with [templateCatalogKey], its address (ADR 0034, section 9). */
    val templateCatalogNamespace: String = "",
    /** The name of the theme the variant uses, when that one inherits from this theme; null when it uses this theme itself. */
    val throughTheme: String? = null,
) {
    /** The template's catalog's address, `namespace/key`. */
    val templateCatalogAddress: String get() = "$templateCatalogNamespace/${templateCatalogKey.value}"
}

/** A theme that inherits from the one asked about, directly or through others. */
data class InheritingTheme(
    val key: ThemeKey,
    val name: String,
    /** The address of its catalog, `namespace/key`. */
    val catalogAddress: String,
)

data class ThemeUsagePage(
    val items: List<ThemeUsage>,
    val total: Int,
    /** Also those that no template uses: a change to this theme reaches them all. */
    val inheritedBy: List<InheritingTheme>,
)

/**
 * Lists draft and published template versions whose current theme selection
 * cascade resolves to [themeId], or to a theme that inherits from it, directly or through
 * others (contract ADR 0015).
 *
 * Resolution mirrors [app.epistola.suite.themes.ThemeStyleResolver]:
 * version override, then template default, then the default theme of the template's
 * catalog version (contract ADR 0007). An unqualified
 * version override is only assigned to a theme when its key is unique within
 * the tenant; otherwise the reference itself is ambiguous.
 */
data class GetThemeUsagePage(
    val themeId: ThemeId,
    val limit: Int = DEFAULT_USAGE_PAGE_SIZE,
    val offset: Int = 0,
    /** The catalog version this addresses; null for its catalog's current version. */
    override val catalogVersion: CatalogReleaseRef?,
) : CatalogReleaseScoped,
    Query<ThemeUsagePage>,
    RequiresPermission {
    override val permission: Permission get() = Permission.THEME_VIEW
    override val tenantKey: TenantKey get() = themeId.tenantKey
}

@Component
class GetThemeUsagePageHandler(
    private val jdbi: Jdbi,
) : QueryHandler<GetThemeUsagePage, ThemeUsagePage> {
    override fun handle(query: GetThemeUsagePage): ThemeUsagePage = jdbi.withHandle<ThemeUsagePage, Exception> { handle ->
        val limit = query.limit.coerceIn(1, MAX_USAGE_PAGE_SIZE)
        val offset = query.offset.coerceAtLeast(0)
        val version = handle.addressedVersion(query)

        val rows = handle.createQuery(
            """
            ${usingTheme()},
            resolved_usage AS (
                SELECT
                    template.id AS template_key,
                    template_catalog.catalog_key AS template_catalog_key,
                    template_catalog.namespace AS template_catalog_namespace,
                    template.name AS template_name,
                    variant.id AS variant_key,
                    variant.title AS variant_title,
                    CASE
                        WHEN COALESCE(variant.template_model -> 'themeRef' ->> 'type', 'inherit') = 'override'
                            THEN 'VARIANT_OVERRIDE'
                        WHEN template.theme_resource_id IS NOT NULL
                            THEN 'TEMPLATE_DEFAULT'
                        ELSE 'CATALOG_DEFAULT'
                    END AS usage_source,
                    CASE
                        WHEN COALESCE(variant.template_model -> 'themeRef' ->> 'type', 'inherit') = 'override'
                            THEN variant.template_model -> 'themeRef' ->> 'themeKey'
                        WHEN template.theme_resource_id IS NOT NULL
                            THEN template_theme.id::text
                        ELSE catalog_theme.id::text
                    END AS effective_theme_key,
                    -- The theme's catalog by id (ADR 0034, section 9): an override names it by alias,
                    -- resolved through the template's catalog's dependencies, or, undeclared, the
                    -- tenant's one catalog with that key.
                    CASE
                        WHEN COALESCE(variant.template_model -> 'themeRef' ->> 'type', 'inherit') = 'override'
                            THEN CASE
                                WHEN variant.template_model -> 'themeRef' ->> 'catalogKey' IS NULL
                                    THEN template_theme.catalog_id
                                WHEN variant.template_model -> 'themeRef' ->> 'catalogKey' = template_catalog.catalog_key
                                    THEN template.catalog_id
                                ELSE COALESCE(
                                    (SELECT epistola_catalog_id(dep.tenant_key, dep.namespace, dep.dependency_key)
                                     FROM catalog_version_dependencies dep
                                     WHERE dep.tenant_key = template.tenant_key
                                       AND dep.version_id = template.version_id
                                       AND dep.alias = variant.template_model -> 'themeRef' ->> 'catalogKey'),
                                    (SELECT MIN(sole.catalog_id::text)::uuid
                                     FROM catalogs sole
                                     WHERE sole.tenant_key = template.tenant_key
                                       AND sole.catalog_key = variant.template_model -> 'themeRef' ->> 'catalogKey'
                                     HAVING COUNT(*) = 1)
                                )
                            END
                        WHEN template.theme_resource_id IS NOT NULL
                            THEN template_theme.catalog_id
                        ELSE catalog_theme.catalog_id
                    END AS effective_theme_catalog_id
                FROM version_template_variants variant
                JOIN version_templates template
                  ON template.tenant_key = variant.tenant_key
                 AND template.version_id = variant.version_id
                 AND template.resource_id = variant.template_resource_id
                JOIN catalogs template_catalog
                  ON template_catalog.tenant_key = template.tenant_key
                 AND template_catalog.catalog_id = template.catalog_id
                JOIN catalog_versions template_version
                  ON template_version.tenant_key = template.tenant_key
                 AND template_version.version_id = template.version_id
                LEFT JOIN version_themes template_theme
                  ON template_theme.tenant_key = template.tenant_key
                 AND template_theme.resource_id = template.theme_resource_id
                 AND ${inVersionOrNext("template_theme", "version")}
                LEFT JOIN version_themes catalog_theme
                  ON catalog_theme.tenant_key = template_version.tenant_key
                 AND catalog_theme.resource_id = template_version.default_theme_resource_id
                 AND ${inVersionOrNext("catalog_theme", "version")}
                WHERE variant.tenant_key = :tenantKey AND ${inVersionOrNext("variant", "version")}
            ),
            matching_usage AS (
                SELECT usage.*, using_theme.through_theme
                FROM resolved_usage usage
                JOIN using_theme ON usage.effective_theme_key = using_theme.theme_key
                  AND (
                      usage.effective_theme_catalog_id = using_theme.catalog_id
                      OR (
                          usage.effective_theme_catalog_id IS NULL
                          AND using_theme.through_theme IS NULL
                          AND (
                              SELECT COUNT(*)
                              FROM version_themes candidate
                              WHERE candidate.tenant_key = :tenantKey
                                AND candidate.id = :themeKey
                                AND ${inVersionOrNext("candidate", "version")}
                               
                          ) = 1
                      )
                  )
            )
            SELECT matching_usage.*, COUNT(*) OVER()::int AS total_count
            FROM matching_usage
            ORDER BY template_name, template_catalog_key, template_key,
                     variant_title, variant_key
            LIMIT :limit OFFSET :offset
            """,
        )
            .bind("tenantKey", query.themeId.tenantKey)
            .bind("themeKey", query.themeId.key)
            .bindCatalog("themeCatalog", query.themeId.catalogId)
            .bindVersion("version", version)
            .bind("limit", limit)
            .bind("offset", offset)
            .map { rs, _ ->
                ThemeUsageRow(
                    usage = ThemeUsage(
                        templateKey = TemplateKey.of(rs.getString("template_key")),
                        templateCatalogKey = CatalogKey.of(rs.getString("template_catalog_key")),
                        templateCatalogNamespace = rs.getString("template_catalog_namespace"),
                        templateName = rs.getString("template_name"),
                        variantKey = VariantKey.of(rs.getString("variant_key")),
                        variantTitle = rs.getString("variant_title"),
                        source = ThemeUsageSource.valueOf(rs.getString("usage_source")),
                        throughTheme = rs.getString("through_theme"),
                    ),
                    total = rs.getInt("total_count"),
                )
            }
            .list()

        val inheritedBy = handle.createQuery(
            """
            ${usingTheme()}
            SELECT DISTINCT ON (heir.through_theme, heir.catalog_id, heir.theme_key)
                   heir.theme_key, heir.through_theme, catalog.namespace, catalog.catalog_key
            FROM using_theme heir
            JOIN catalogs catalog ON catalog.tenant_key = :tenantKey AND catalog.catalog_id = heir.catalog_id
            WHERE heir.through_theme IS NOT NULL
            ORDER BY heir.through_theme, heir.catalog_id, heir.theme_key
            """,
        )
            .bind("tenantKey", query.themeId.tenantKey)
            .bind("themeKey", query.themeId.key)
            .bindCatalog("themeCatalog", query.themeId.catalogId)
            .bindVersion("version", version)
            .map { rs, _ ->
                InheritingTheme(
                    key = ThemeKey.of(rs.getString("theme_key")),
                    name = rs.getString("through_theme"),
                    catalogAddress = "${rs.getString("namespace")}/${rs.getString("catalog_key")}",
                )
            }
            .list()

        ThemeUsagePage(
            items = rows.map { it.usage },
            total = rows.firstOrNull()?.total ?: 0,
            inheritedBy = inheritedBy,
        )
    }

    /** `using_theme`: the theme itself, and every theme that inherits from it, directly or through others. */
    private fun usingTheme() = """
        WITH RECURSIVE using_theme AS (
            -- The theme itself, and every theme that inherits from it (contract ADR 0015). UNION, so that a
            -- cycle a draft may hold ends.
            SELECT CAST(:themeKey AS text) AS theme_key,
                   ${catalogAt("tenantKey", "themeCatalog")} AS catalog_id,
                   NULL::text AS through_theme
            UNION
            SELECT based.id::text, based.catalog_id, based.name::text
            FROM using_theme base
            JOIN version_themes based
              ON based.tenant_key = :tenantKey
             AND ${inVersionOrNext("based", "version")}
            CROSS JOIN LATERAL jsonb_array_elements(COALESCE(based.payload -> 'resource', based.payload) -> 'inheritsFrom') ref
            JOIN catalogs based_catalog
              ON based_catalog.tenant_key = based.tenant_key
             AND based_catalog.catalog_id = based.catalog_id
            WHERE ref ->> 'key' = base.theme_key
              AND base.catalog_id = CASE
                      WHEN COALESCE(ref ->> 'catalogKey', based_catalog.catalog_key) = based_catalog.catalog_key
                          THEN based.catalog_id
                      ELSE (SELECT epistola_catalog_id(dep.tenant_key, dep.namespace, dep.dependency_key)
                            FROM catalog_version_dependencies dep
                            WHERE dep.tenant_key = based.tenant_key
                              AND dep.version_id = based.version_id
                              AND dep.alias = ref ->> 'catalogKey')
                  END
              AND NOT (based.id = :themeKey AND based.catalog_id = ${catalogAt("tenantKey", "themeCatalog")})
        )
    """.trimIndent()

    private data class ThemeUsageRow(
        val usage: ThemeUsage,
        val total: Int,
    )
}

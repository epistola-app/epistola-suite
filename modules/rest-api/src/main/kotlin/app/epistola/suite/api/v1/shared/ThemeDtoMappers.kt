// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1.shared

import app.epistola.api.model.CatalogThemeReference
import app.epistola.api.model.ResolvedThemeDto
import app.epistola.api.model.ThemeChainEntryDto
import app.epistola.api.model.ThemeDto
import app.epistola.catalog.protocol.CatalogThemeRef
import app.epistola.suite.themes.BlockStylePresets
import app.epistola.suite.themes.InheritedTheme
import app.epistola.suite.themes.Theme
import app.epistola.template.model.BlockStylePreset

internal fun Theme.toDto() = ThemeDto(
    key = id.value,
    tenantKey = tenantKey.value,
    name = name,
    description = description,
    documentStyles = documentStyles,
    pageSettings = pageSettings,
    blockStylePresets = blockStylePresets,
    spacingUnit = spacingUnit?.toBigDecimal(),
    defaultBlockStyles = defaultBlockStyles?.let { BLOCK_STYLES_MAPPER.valueToTree<tools.jackson.databind.node.ObjectNode>(it) },
    createdAt = createdAt,
    lastModified = updatedAt,
    inheritsFrom = inheritsFrom.takeIf { it.isNotEmpty() }?.map { CatalogThemeReference(key = it.key, catalogKey = it.catalogKey?.takeUnless { key -> key == catalogKey.value }) },
)

internal fun CatalogThemeReference.toDomain() = CatalogThemeRef(key = key, catalogKey = catalogKey)

internal fun InheritedTheme.toDto() = ResolvedThemeDto(
    theme = theme.toDto(),
    chain = chain.map {
        ThemeChainEntryDto(
            registry = it.registry,
            namespace = it.catalog.namespace,
            catalogKey = it.catalog.key.value,
            version = it.version,
            themeKey = it.key.value,
            name = it.name,
        )
    },
    sources = sources,
)

/** Wraps portable presets only where Suite persistence requires its map wrapper. */
internal fun Map<String, BlockStylePreset>?.toDomainPresets(): BlockStylePresets? = this?.let(::BlockStylePresets)

/** The theme's baseline block margins, as the generated DTOs carry them (a JSON object). */
internal fun tools.jackson.databind.node.ObjectNode?.toBlockStyles(): Map<String, Any?>? = this?.takeIf { !it.isEmpty }?.let { BLOCK_STYLES_MAPPER.treeToValue(it, Map::class.java) }
    ?.let {
        @Suppress("UNCHECKED_CAST")
        it as Map<String, Any?>
    }

private val BLOCK_STYLES_MAPPER = tools.jackson.databind.json.JsonMapper.builder().build()

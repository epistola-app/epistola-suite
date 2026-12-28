// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.catalog.protocol.ThemeResource
import app.epistola.catalog.theme.ResolvedThemeBases
import app.epistola.generation.pdf.FontRefs
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.generation.ContentOrigin
import app.epistola.template.model.BlockStylePreset

/**
 * The fonts a theme sets, for rendering: each says which theme wrote it, the theme itself or one it
 * inherits from (contract ADR 0015 part 3), so it is read as that theme names it ([ContentOrigin]).
 */
object ThemeFonts {
    private const val FONT_FAMILY = "fontFamily"

    /** The resolved theme with each font naming the theme that set it. */
    fun forRendering(bases: ResolvedThemeBases, tenant: TenantId): ThemeResource {
        fun origin(pointer: String): ContentOrigin = bases.chain[bases.sources["$pointer/$FONT_FAMILY"] ?: 0].scope.catalog
            .let { ContentOrigin(CatalogId(requireNotNull(it.namespace), CatalogKey.of(it.key), tenant), it.version, alias = null) }
        val theme = bases.theme
        return theme.copy(
            documentStyles = theme.documentStyles?.let { marked(it, origin("/documentStyles")) },
            blockStylePresets = theme.blockStylePresets?.mapValues { (name, preset) ->
                marked(preset, origin("/blockStylePresets/${name.replace("~", "~0").replace("/", "~1")}/styles"))
            },
        )
    }

    /** [theme] itself, without its bases, read from [version] of its catalog, null for a draft. */
    fun forRendering(theme: Theme, version: String?): Theme {
        val origin = ContentOrigin(theme.catalogId, version, alias = null)
        return theme.copy(
            documentStyles = marked(theme.documentStyles, origin).filterNonNull(),
            blockStylePresets = theme.blockStylePresets?.let { presets -> BlockStylePresets(presets.mapValues { (_, preset) -> marked(preset, origin) }) },
        )
    }

    private fun marked(preset: BlockStylePreset, origin: ContentOrigin): BlockStylePreset = preset.copy(styles = marked(preset.styles, origin).filterNonNull())

    private fun marked(styles: Map<String, Any?>, origin: ContentOrigin): Map<String, Any?> {
        val font = FontRefs.parse(styles[FONT_FAMILY]) ?: return styles
        return styles + (FONT_FAMILY to mapOf("key" to font.key, "catalogKey" to origin.copy(alias = font.catalogKey).encoded()))
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.catalog.protocol.ThemeResource
import app.epistola.catalog.theme.ResolvedThemeBases
import app.epistola.catalog.theme.ThemeCatalog
import app.epistola.generation.pdf.FontRefs
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.template.model.BlockStylePreset

/**
 * The fonts a theme sets, for rendering. A `fontFamily` names its catalog by an alias of the content
 * it is written in (ADR 0034 section 9, contract ADR 0015 part 3), but the renderer gets the styles of
 * the theme and of the template merged, with one font resolver for both. So every font of a theme, its
 * own and what it inherits, gets an alias that says which theme wrote it, which only a font resolver of
 * this suite sees ([parse]); every other font is the template's.
 */
object ThemeFonts {
    private const val PREFIX = "theme:"
    private const val FONT_FAMILY = "fontFamily"

    /** A font a theme sets: [alias] as content of [catalogKey] in [namespace] at [version], null for a draft, names it. */
    data class Origin(val namespace: String, val catalogKey: CatalogKey, val version: String?, val alias: String?)

    /** The resolved theme with each font naming the theme that set it. */
    fun forRendering(bases: ResolvedThemeBases): ThemeResource {
        fun origin(pointer: String): ThemeCatalog = bases.chain[bases.sources["$pointer/$FONT_FAMILY"] ?: 0].scope.catalog
        val theme = bases.theme
        return theme.copy(
            documentStyles = theme.documentStyles?.let { marked(it, origin("/documentStyles")) },
            blockStylePresets = theme.blockStylePresets?.mapValues { (name, preset) ->
                marked(preset, origin("/blockStylePresets/${name.replace("~", "~0").replace("/", "~1")}/styles"))
            },
        )
    }

    /** [theme] itself, without its bases, with each font naming [catalog], which holds it. */
    fun forRendering(theme: Theme, catalog: ThemeCatalog): Theme = theme.copy(
        documentStyles = marked(theme.documentStyles, catalog).filterNonNull(),
        blockStylePresets = theme.blockStylePresets?.let { presets -> BlockStylePresets(presets.mapValues { (_, preset) -> marked(preset, catalog) }) },
    )

    private fun marked(preset: BlockStylePreset, catalog: ThemeCatalog): BlockStylePreset = preset.copy(styles = marked(preset.styles, catalog).filterNonNull())

    private fun marked(styles: Map<String, Any?>, catalog: ThemeCatalog): Map<String, Any?> {
        val font = FontRefs.parse(styles[FONT_FAMILY]) ?: return styles
        val alias = "$PREFIX${catalog.namespace}/${catalog.key}@${catalog.version.orEmpty()}|${font.catalogKey.orEmpty()}"
        return styles + (FONT_FAMILY to mapOf("key" to font.key, "catalogKey" to alias))
    }

    /** Where the font named by [alias] is read, or null when no theme set it. */
    fun parse(alias: String?): Origin? {
        if (alias == null || !alias.startsWith(PREFIX)) return null
        val (origin, own) = alias.removePrefix(PREFIX).split('|', limit = 2)
        val (address, version) = origin.split('@', limit = 2)
        return Origin(address.substringBeforeLast('/'), CatalogKey.of(address.substringAfterLast('/')), version.ifEmpty { null }, own.ifEmpty { null })
    }
}

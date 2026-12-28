// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.catalog.protocol.ThemeResource
import app.epistola.catalog.theme.ThemeCatalog
import app.epistola.generation.pdf.SpacingScale
import app.epistola.suite.catalog.ProtocolMapper
import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.dependencies.DraftDependencyView
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.time.EpistolaClock
import app.epistola.template.model.DocumentStyles
import app.epistola.template.model.PageSettings
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRefOverride
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.mapTo
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Resolved styling information combining theme and template settings.
 */
data class ResolvedStyles(
    val documentStyles: DocumentStyles,
    val pageSettings: PageSettings?,
    val blockStylePresets: BlockStylePresets,
    val spacingUnit: Float = SpacingScale.DEFAULT_BASE_UNIT,
    /** The theme's baseline block margins (`defaultBlockStyles`); empty when it names none. */
    val defaultBlockStyles: Map<String, Any> = emptyMap(),
)

/**
 * Resolves styles by merging theme and template settings according to the style cascade:
 *
 * 1. Theme document styles (lowest priority)
 * 2. Template document styles (override theme)
 * 3. Theme block preset (when block has stylePreset)
 * 4. Block inline styles (highest priority)
 *
 * Theme selection cascade:
 * 1. Variant-level theme (TemplateDocument.themeRef override) - highest priority
 * 2. Template-level default theme (DocumentTemplate.themeId) - fallback
 * 3. Tenant default theme (Tenant.defaultThemeId) - ultimate fallback
 */
@Service
class ThemeStyleResolver(
    private val jdbi: Jdbi,
    private val references: app.epistola.suite.catalog.CatalogReferences,
    private val objectMapper: tools.jackson.databind.ObjectMapper,
    private val inheritance: ThemeInheritance,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Resolves document-level styles with the theme cascade (contract ADR 0007): the variant's own
     * theme (the template model's `themeRef`), then the template's default theme, then the catalog's.
     * Each theme is of a catalog: the template's default theme of [templateThemeCatalog], the
     * catalog's of [catalogDefaultThemeCatalog], both the template's catalog when null; the variant's
     * names its catalog by alias, resolved from the template's catalog (ADR 0034, section 9). Template
     * styles override the theme's. [template] is the version of its catalog the template is read in.
     */
    fun resolveStyles(
        template: ContentVersion,
        templateDefaultThemeId: ThemeKey?,
        catalogDefaultThemeId: ThemeKey?,
        templateModel: TemplateDocument,
        templateThemeCatalog: CatalogId? = null,
        catalogDefaultThemeCatalog: CatalogId? = null,
        dependencies: DraftDependencyView? = null,
    ): ResolvedStyles {
        val theme = selectTheme(template, templateDefaultThemeId, catalogDefaultThemeId, templateModel, templateThemeCatalog, catalogDefaultThemeCatalog, dependencies)
            ?.let { inherited(it, template, dependencies, forRendering = true) }
        val templateDocumentStyles = templateModel.documentStylesOverride ?: emptyMap()

        return if (theme != null) {
            ResolvedStyles(
                documentStyles = mergeDocumentStyles(theme.documentStyles, templateDocumentStyles),
                pageSettings = theme.pageSettings, // Theme page settings as fallback
                blockStylePresets = theme.blockStylePresets ?: BlockStylePresets.EMPTY,
                spacingUnit = theme.spacingUnit ?: SpacingScale.DEFAULT_BASE_UNIT,
                defaultBlockStyles = theme.defaultBlockStyles.orEmpty().filterNonNull(),
            )
        } else {
            ResolvedStyles(
                documentStyles = templateDocumentStyles,
                pageSettings = null,
                blockStylePresets = BlockStylePresets.EMPTY,
            )
        }
    }

    /**
     * Returns the unmerged effective theme selected by the same cascade used
     * for generation. Callers that apply template overrides themselves (such
     * as the editor) must use this rather than [resolveStyles], otherwise an
     * override would be baked into the theme fallback and could not be cleared.
     *
     * With [dependencies], a theme of another catalog comes from where the draft's declarations say:
     * the release it pins, or the draft it names. What the theme inherits is filled in (contract ADR 0015).
     */
    fun resolveTheme(
        template: ContentVersion,
        templateDefaultThemeId: ThemeKey?,
        catalogDefaultThemeId: ThemeKey?,
        templateModel: TemplateDocument,
        templateThemeCatalog: CatalogId? = null,
        catalogDefaultThemeCatalog: CatalogId? = null,
        dependencies: DraftDependencyView? = null,
    ): Theme? = selectTheme(template, templateDefaultThemeId, catalogDefaultThemeId, templateModel, templateThemeCatalog, catalogDefaultThemeCatalog, dependencies)
        ?.let { inherited(it, template, dependencies, forRendering = false) }

    private fun selectTheme(
        template: ContentVersion,
        templateDefaultThemeId: ThemeKey?,
        catalogDefaultThemeId: ThemeKey?,
        templateModel: TemplateDocument,
        templateThemeCatalog: CatalogId?,
        catalogDefaultThemeCatalog: CatalogId?,
        dependencies: DraftDependencyView?,
    ): Theme? {
        val templateCatalog = template.catalog
        val ref = templateModel.themeRef
        val (themeId, catalog) = when {
            ref is ThemeRefOverride -> {
                // The variant's theme, by alias from the template's catalog.
                val catalog = dependencies?.resolve(templateCatalog, ref.catalogKey) ?: references.resolve(template, ref.catalogKey) ?: return null
                ThemeKey.of(ref.themeKey) to catalog
            }

            templateDefaultThemeId != null -> templateDefaultThemeId to (templateThemeCatalog ?: templateCatalog)

            catalogDefaultThemeId != null -> catalogDefaultThemeId to (catalogDefaultThemeCatalog ?: templateCatalog)

            else -> return null
        }
        return getTheme(catalog, themeId, template, dependencies)
    }

    /**
     * The theme [themeId] of [catalog] in the version the template's version [template] uses of it
     * ([ThemeInheritance.versionRead]). Read through `version_themes` ([ThemeReads]) whatever the
     * version, so a release and a draft give the same theme for the same content (ADR 0033).
     */
    private fun getTheme(catalog: CatalogId, themeId: ThemeKey, template: ContentVersion, dependencies: DraftDependencyView?): Theme? = jdbi.withHandle<Theme?, Exception> { handle ->
        ThemeReads.get(handle, objectMapper, ContentVersion(catalog, ThemeInheritance.versionRead(handle, catalog, template, dependencies)), themeId)
    }

    /**
     * [theme] with what it inherits (contract ADR 0015), its fonts naming the theme that set them
     * when it is [forRendering] ([ThemeFonts]). A draft whose theme cannot be resolved with its bases, which
     * no save makes and no release accepts, is shown with what the theme sets itself.
     */
    private fun inherited(theme: Theme, template: ContentVersion, dependencies: DraftDependencyView?, forRendering: Boolean): Theme {
        val view = dependencies ?: DraftDependencyView.live(template.catalog, references)
        fun alone(): Theme = if (forRendering) ThemeFonts.forRendering(theme, ThemeCatalog(null, theme.namespace, theme.catalogKey.value, view.releaseOf(theme.catalogId)?.version)) else theme
        if (theme.inheritsFrom.isEmpty()) return alone()
        val result = inheritance.resolve(theme, template, view)
        val resolved = result.theme ?: return alone().also { log.warn("Theme shown without its base catalog={} theme={} reasons=\"{}\"", theme.catalogKey.value, theme.id.value, result.findings.map { it.code }) }
        if (!forRendering) return resolved
        val fonts = ThemeFonts.forRendering(requireNotNull(result.bases))
        return resolved.copy(documentStyles = fonts.documentStyles.orEmpty().filterNonNull(), blockStylePresets = fonts.blockStylePresets?.let(::BlockStylePresets))
    }

    /**
     * Merges theme and template document styles.
     * Template styles override theme styles where both are defined.
     */
    private fun mergeDocumentStyles(themeStyles: DocumentStyles, templateStyles: DocumentStyles): DocumentStyles = themeStyles + templateStyles

    companion object {
        /**
         * Resolves block styles by merging preset styles with inline styles.
         * Inline styles override preset styles.
         *
         * This is a static utility that can be used by the generation module without
         * requiring database access.
         *
         * @param blockStylePresets The presets from the theme
         * @param presetName The name of the preset referenced by the block (may be null)
         * @param inlineStyles The block's inline styles (may be null)
         * @return Merged styles map with inline styles taking precedence
         */
        fun resolveBlockStyles(
            blockStylePresets: BlockStylePresets,
            presetName: String?,
            inlineStyles: Map<String, Any>?,
        ): Map<String, Any>? {
            val presetStyles = presetName?.let { blockStylePresets[it]?.styles }

            return when {
                presetStyles == null && inlineStyles == null -> null
                presetStyles == null -> inlineStyles
                inlineStyles == null -> presetStyles
                else -> presetStyles + inlineStyles // inline styles override preset
            }
        }
    }
}

/** [this] without its null values. */
internal fun Map<String, Any?>.filterNonNull(): Map<String, Any> = entries.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()

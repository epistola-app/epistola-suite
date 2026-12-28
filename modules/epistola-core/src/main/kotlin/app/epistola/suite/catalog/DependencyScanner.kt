// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog

import app.epistola.catalog.protocol.DependencyRef
import app.epistola.catalog.protocol.FontRef
import app.epistola.generation.pdf.FontRefs
import app.epistola.template.model.BlockStylePreset
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRefOverride

/**
 * Scans a TemplateDocument for references to themes, stencils, and image assets.
 * Used during catalog export to auto-include dependencies.
 */
object DependencyScanner {

    data class Dependencies(
        val themeRefs: Set<String> = emptySet(),
        val stencilRefs: Set<String> = emptySet(),
        val assetRefs: Set<String> = emptySet(),
        val attributeKeys: Set<String> = emptySet(),
        /**
         * Same-catalog code-list dependencies — slugs of code lists that an
         * attribute in this catalog binds to. Cross-catalog code-list
         * bindings are declared via `manifest.dependencies` instead and
         * checked at install-time, not auto-pulled here.
         */
        val codeListRefs: Set<String> = emptySet(),
        /**
         * Same-catalog font-family dependencies — slugs of font families that
         * a theme/template `fontFamily` style binds to within this catalog.
         * Cross-catalog font bindings are declared via `manifest.dependencies`
         * and checked at install-time, not auto-pulled here.
         */
        val fontRefs: Set<String> = emptySet(),
    )

    /**
     * Extracts the structured font reference from a style map's `fontFamily`
     * value, if any. Delegates to the single canonical wire-shape parser
     * ([FontRefs.parse]) so the catalog dependency scanner and the PDF
     * renderer never drift on what a `fontFamily` ref looks like.
     */
    fun fontRefIn(styles: Map<*, *>?): FontRef? = FontRefs.parse(styles?.get("fontFamily"))

    /** Font references carried by a theme's document styles and block-style presets. */
    fun themeFontRefs(documentStyles: Map<String, Any?>?, blockStylePresets: Map<String, BlockStylePreset>?): Set<FontRef> = buildSet {
        fontRefIn(documentStyles)?.let { add(it) }
        blockStylePresets?.values?.forEach { preset -> fontRefIn(preset.styles)?.let { add(it) } }
    }

    /** Font references carried by a template document's style override and inline node styles. */
    fun documentFontRefs(document: TemplateDocument): Set<FontRef> = buildSet {
        fontRefIn(document.documentStylesOverride)?.let { add(it) }
        for (node in document.nodes.values) fontRefIn(node.styles)?.let { add(it) }
    }

    /**
     * The references in [document] into a catalog other than [ownCatalog]: its fonts, a theme it
     * overrides with, its stencil instances and images. Only a reference that names its catalog is
     * one; [isOwn] (`type`, `key`) skips a resource the catalog holds itself under that key.
     */
    fun crossCatalogRefs(document: TemplateDocument, ownCatalog: String, isOwn: (String, String) -> Boolean = { _, _ -> false }): Set<DependencyRef> = buildSet {
        documentFontRefs(document).forEach { ref -> fontDependency(ref, ownCatalog, isOwn)?.let(::add) }
        val themeRef = document.themeRef
        if (themeRef is ThemeRefOverride) {
            val catalog = themeRef.catalogKey
            if (catalog != null && catalog != ownCatalog && !isOwn("theme", themeRef.themeKey)) add(DependencyRef.Theme(catalogKey = catalog, key = themeRef.themeKey))
        }
        for (node in document.nodes.values) {
            val catalog = node.props?.get("catalogKey") as? String ?: continue
            if (catalog == ownCatalog) continue
            when (node.type) {
                "stencil" -> (node.props?.get("stencilKey") as? String)
                    ?.takeUnless { isOwn("stencil", it) }?.let { add(DependencyRef.Stencil(catalogKey = catalog, key = it)) }

                "image" -> (node.props?.get("imageKey") as? String)
                    ?.takeUnless { isOwn("image", it) }?.let { add(DependencyRef.Image(catalogKey = catalog, key = it)) }
            }
        }
    }

    /** The font references of a theme into a catalog other than [ownCatalog]; [isOwn] as [crossCatalogRefs]. */
    fun themeCrossCatalogRefs(documentStyles: Map<String, Any?>?, blockStylePresets: Map<String, BlockStylePreset>?, ownCatalog: String, isOwn: (String, String) -> Boolean = { _, _ -> false }): Set<DependencyRef> = themeFontRefs(documentStyles, blockStylePresets).mapNotNull { fontDependency(it, ownCatalog, isOwn) }.toSet()

    private fun fontDependency(ref: FontRef, ownCatalog: String, isOwn: (String, String) -> Boolean): DependencyRef? {
        val target = ref.catalogKey ?: return null
        if (target == ownCatalog || isOwn("font", ref.key)) return null
        return DependencyRef.Font(catalogKey = target, key = ref.key)
    }

    fun scan(document: TemplateDocument, variantAttributes: Set<String> = emptySet()): Dependencies {
        val themeRefs = mutableSetOf<String>()
        val stencilRefs = mutableSetOf<String>()
        val assetRefs = mutableSetOf<String>()

        // Scan themeRef
        val themeRef = document.themeRef
        if (themeRef is ThemeRefOverride) {
            themeRefs.add(themeRef.themeKey)
        }

        // Scan all nodes for stencils and images
        for (node in document.nodes.values) {
            when (node.type) {
                "stencil" -> {
                    val stencilId = node.props?.get("stencilKey") as? String
                    if (stencilId != null) stencilRefs.add(stencilId)
                }

                "image" -> {
                    val assetId = node.props?.get("imageKey") as? String
                    val assetCatalogKey = node.props?.get("catalogKey") as? String
                    // Same-catalog image assets (no explicit catalogKey) are
                    // auto-pulled; cross-catalog ones are declared on
                    // manifest.dependencies and checked at install-time, the
                    // same rule applied to fonts and code lists.
                    if (assetId != null && assetCatalogKey == null) assetRefs.add(assetId)
                }
            }
        }

        // Same-catalog font refs (no explicit catalogKey) are auto-pulled like
        // code lists; cross-catalog ones are declared on manifest.dependencies.
        val fontRefs = documentFontRefs(document)
            .filter { it.catalogKey == null }
            .mapTo(mutableSetOf()) { it.key }

        return Dependencies(
            themeRefs = themeRefs,
            stencilRefs = stencilRefs,
            assetRefs = assetRefs,
            attributeKeys = variantAttributes,
            fontRefs = fontRefs,
        )
    }

    /**
     * Merges multiple dependency sets into one.
     */
    fun merge(vararg deps: Dependencies): Dependencies = Dependencies(
        themeRefs = deps.flatMapTo(mutableSetOf()) { it.themeRefs },
        stencilRefs = deps.flatMapTo(mutableSetOf()) { it.stencilRefs },
        assetRefs = deps.flatMapTo(mutableSetOf()) { it.assetRefs },
        attributeKeys = deps.flatMapTo(mutableSetOf()) { it.attributeKeys },
        codeListRefs = deps.flatMapTo(mutableSetOf()) { it.codeListRefs },
        fontRefs = deps.flatMapTo(mutableSetOf()) { it.fontRefs },
    )
}

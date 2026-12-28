// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.graph

import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode

private const val CATALOG_KEY = "catalogKey"
private const val NAMESPACE = "namespace"
private const val REGISTRY = "registry"

/**
 * The catalog-resource reference shapes that can appear inside template, stencil, theme and attribute JSON.
 *
 * This enum plus [ResourceReferenceSites] is the single authority for "what is a reference" in
 * embedded content. Every consumer that reads or rewrites embedded references — the resource
 * graph, catalog relocation, and catalog export — traverses through it, so they cannot disagree
 * about which nodes carry references or how an unqualified one resolves. A new embedded reference
 * shape is added here, never as another walker.
 */
enum class ReferenceSiteKind(
    val type: CatalogResourceType,
    /** Edge kind reported by the resource graph. */
    val wireKind: String,
    val semantics: ReferenceSemantics,
    /** Field on the holder object carrying the referenced resource key. */
    val keyField: String,
    /**
     * Whether an unqualified reference resolves against the catalog containing it. Assets are
     * looked up tenant-globally instead, so relocation never qualifies them with a catalog.
     */
    val relativeWhenUnqualified: Boolean,
    /** `type` a node must declare for a reference carried in its `props`, else null. */
    val nodeType: String? = null,
    /** Field holding the reference object, or a list of them, for references not carried in a node's `props`. */
    val containerField: String? = null,
    /** Whether the reference is a member of the resource itself, never of something inside it. */
    val onResourceOnly: Boolean = false,
) {
    STENCIL_INSERTION(CatalogResourceType.STENCIL, "stencil-insertion", ReferenceSemantics.PROVENANCE, "stencilKey", true, nodeType = "stencil"),
    IMAGE_ASSET(CatalogResourceType.IMAGE, "image-asset", ReferenceSemantics.RUNTIME, "imageKey", false, nodeType = "image"),
    THEME_OVERRIDE(CatalogResourceType.THEME, "theme-override", ReferenceSemantics.RUNTIME, "themeKey", true, containerField = "themeRef"),
    FONT_FAMILY(CatalogResourceType.FONT, "font-family", ReferenceSemantics.RUNTIME, "key", true, containerField = "fontFamily"),

    /** An attribute's code list (`AttributeResource.codeListBinding`, ADR 0033 step 3). */
    CODE_LIST_BINDING(CatalogResourceType.CODE_LIST, "code-list-binding", ReferenceSemantics.RUNTIME, "key", true, containerField = "codeListBinding"),

    /**
     * The themes a theme inherits from (`ThemeResource.inheritsFrom`, contract ADR 0015). Only on the resource
     * itself: the words are ordinary enough to appear in the data examples of a template.
     */
    THEME_BASE(CatalogResourceType.THEME, "theme-base", ReferenceSemantics.RUNTIME, "key", true, containerField = "inheritsFrom", onResourceOnly = true),
    ;

    internal fun locationIn(path: String) = if (nodeType != null) "$path.props.$keyField" else "$path.$containerField"
}

/**
 * One reference occurrence located in a JSON payload, keeping a handle on the object that carries
 * it so callers can rewrite the reference in place instead of re-walking the tree.
 */
class ReferenceSite internal constructor(
    val kind: ReferenceSiteKind,
    /** The object holding the reference fields: a node's `props`, or a `themeRef`/`fontFamily`. */
    private val holder: ObjectNode,
    /** Dotted path of the reference within the payload, e.g. `templateModel.props.stencilId`. */
    val location: String,
) {
    val key: String get() = holder.path(kind.keyField).stringValue()

    /**
     * The explicitly authored catalog, or null when the reference is unqualified. On the wire it is
     * the alias the catalog's dependency list declares (contract ADR 0003, ADR 0034); stored, it is
     * the tenant's catalog key, which this installation uses as every dependency's alias.
     */
    val catalogKey: String? get() = holder.path(CATALOG_KEY).textOrNull()

    /** The pinned version a stencil insertion carries, when it has one. */
    val pinnedVersion: Int? get() = holder.path("version").takeUnless { it.isMissingNode || it.isNull }?.asInt()

    fun setCatalogKey(value: String) {
        holder.put(CATALOG_KEY, value)
    }

    fun setKey(value: String) {
        holder.put(kind.keyField, value)
    }

    fun clearCatalogKey() {
        holder.remove(CATALOG_KEY)
    }

    /**
     * Drops the `namespace` and `registry` an earlier draft of wire v8 let a reference carry: a
     * reference names another catalog by alias, and the name is the declaration's (contract ADR 0003,
     * ADR 0034). @return true when it carried one.
     */
    fun dropNameQualifiers(): Boolean {
        val had = holder.has(NAMESPACE) || holder.has(REGISTRY)
        holder.remove(NAMESPACE)
        holder.remove(REGISTRY)
        return had
    }
}

/** Locates every [ReferenceSite] in a template, stencil, or theme JSON payload. */
object ResourceReferenceSites {
    /**
     * @param path prefix for reported [ReferenceSite.location]s, naming the column being scanned
     *   (`templateModel`, `content`, `documentStyles`, …).
     */
    fun scan(root: JsonNode, path: String = ""): List<ReferenceSite> = buildList { collect(root, path, this, onResource = true) }

    /**
     * Fills in [containingCatalogKey] on every unqualified relative reference, in place, and drops the
     * name qualifiers no reference carries any more ([ReferenceSite.dropNameQualifiers]).
     *
     * Applied when content is persisted, so a stored reference always names the catalog it
     * resolves against and keeps that meaning if its owner is later relocated. Assets are left
     * alone: they resolve tenant-globally, so qualifying one would change what it means rather
     * than pin it.
     *
     * @return true when anything was qualified or dropped.
     */
    fun qualifyRelative(root: JsonNode, containingCatalogKey: String): Boolean {
        var changed = false
        for (site in scan(root)) {
            if (site.dropNameQualifiers()) changed = true
            if (!site.kind.relativeWhenUnqualified || site.catalogKey != null) continue
            site.setCatalogKey(containingCatalogKey)
            changed = true
        }
        return changed
    }

    /**
     * Drops the name qualifiers of every reference in [root], in place
     * ([ReferenceSite.dropNameQualifiers]): content built from rows stored before references named
     * their catalog by alias, or from a release retained then, travels without them.
     *
     * @return true when any reference carried one.
     */
    fun dropNameQualifiers(root: JsonNode): Boolean = scan(root).fold(false) { changed, site -> site.dropNameQualifiers() || changed }

    /**
     * Drops [containingCatalogKey] from the image references that name it, in place. Stored, an image
     * keeps it, since an unqualified image is looked up tenant-wide here; in a release, wire v8 reads
     * an unqualified image as one of the catalog itself and refuses its own key (contract
     * `2.0.0-alpha.4`).
     */
    fun releaseOwnImages(root: JsonNode, containingCatalogKey: String) {
        for (site in scan(root)) {
            if (site.kind == ReferenceSiteKind.IMAGE_ASSET && site.catalogKey == containingCatalogKey) site.clearCatalogKey()
        }
    }

    /**
     * Drops [containingCatalogKey] from references that target it, the inverse of [qualifyRelative].
     *
     * Applied when building a catalog export so a same-catalog reference travels as a relative one.
     * That is what lets an exported catalog be installed under a different key: the importer
     * re-qualifies against the target catalog. References to other catalogs keep their explicit
     * key and remain declared dependencies.
     */
    fun relativizeOwnCatalog(root: JsonNode, containingCatalogKey: String) {
        for (site in scan(root)) {
            if (!site.kind.relativeWhenUnqualified || site.catalogKey != containingCatalogKey) continue
            site.clearCatalogKey()
        }
    }

    private fun collect(node: JsonNode, path: String, into: MutableList<ReferenceSite>, onResource: Boolean) {
        if (node is ObjectNode) {
            val nodeType = node.path("type").textOrNull()
            for (kind in ReferenceSiteKind.entries) {
                if (kind.onResourceOnly && !onResource) continue
                val carrier = when {
                    kind.nodeType != null -> node.path("props").takeIf { nodeType == kind.nodeType }
                    else -> node.path(kind.containerField!!)
                } ?: continue
                val location = kind.locationIn(path)
                val holders = if (carrier.isArray) carrier.mapIndexed { index, item -> item to "$location[$index]" } else listOf(carrier to location)
                for ((holder, at) in holders) {
                    if (holder !is ObjectNode || holder.path(kind.keyField).textOrNull() == null) continue
                    into += ReferenceSite(kind, holder, at)
                }
            }
            // Stored content holds the resource in an envelope, as its `resource`.
            node.properties().forEach { (key, child) -> collect(child, "$path.$key", into, onResource = onResource && key == "resource") }
        } else if (node.isArray) {
            node.forEachIndexed { index, child -> collect(child, "$path[$index]", into, onResource = false) }
        }
    }
}

internal fun JsonNode.textOrNull(): String? = takeUnless { isMissingNode || isNull || !isString }?.stringValue()?.takeIf { it.isNotBlank() }

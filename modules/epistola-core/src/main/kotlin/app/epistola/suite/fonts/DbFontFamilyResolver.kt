// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.fonts

import app.epistola.catalog.protocol.FontResource
import app.epistola.generation.pdf.FontFaceBytes
import app.epistola.generation.pdf.FontFamilyResolver
import app.epistola.suite.catalog.dependencies.DraftDependencyView
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.FontKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.fonts.queries.ResolveFontFace
import app.epistola.suite.fonts.queries.pickNearestFace
import app.epistola.suite.mediator.query
import app.epistola.suite.themes.ThemeFonts

/**
 * Builds a tenant + template-catalog scoped [FontFamilyResolver] for a single
 * render. Not a Spring bean — the resolver carries per-render scope, so it's
 * constructed inline at the render call sites exactly like `AssetResolver`.
 *
 * Resolution: the generation layer hands us the structured `fontFamily` ref
 * (`{ slug, catalogKey }`) plus the requested CSS face (numeric `weight` +
 * `italic`). We resolve `catalogKey` to the catalog of what names the font
 * (the theme that set it, [ThemeFonts], else the template) when absent (same
 * convention as code-list / asset bindings), validate the slug, and dispatch
 * [ResolveFontFace] — which owns the nearest-weight matching against the
 * family's actual faces. A null return means "not found" — `FontCache` then
 * falls back to the built-in font.
 *
 * The mediator must be bound (`MediatorContext`) on the calling thread; all
 * render call sites already are.
 */
fun fontFamilyResolver(
    /** The template's catalog: a font no theme set is written in it, and names other catalogs by alias from it (ADR 0034, section 9). */
    template: CatalogId,
    /** The catalog version the render reads, for a render outside the message that targets it. */
    catalogVersion: CatalogReleaseRef? = null,
    /** Where a draft reads other catalogs' fonts: the release it pins, or the draft it names. */
    dependencies: DraftDependencyView,
): FontFamilyResolver = FontFamilyResolver { alias, slug, weight, italic ->
    val fontKey = FontKey.validateOrNull(slug) ?: return@FontFamilyResolver null
    // A font a theme set is named as that theme names it (contract ADR 0015).
    val themed = ThemeFonts.parse(alias)
    val from = themed?.let { CatalogId(it.namespace, it.catalogKey, template.tenantId) } ?: template
    val named = if (themed != null) themed.alias else alias
    // Written in a release, it is of that release, or of one that release pins.
    val pinned = themed?.version?.let { dependencies.releaseNamedBy(DraftDependencyView.Source.Release(from, it), named) }
    val catalog = pinned?.catalog ?: dependencies.resolve(from, named) ?: return@FontFamilyResolver null
    val release = pinned ?: dependencies.releaseOf(catalog)
    if (release != null) {
        val family = dependencies.released(release, "font", fontKey.value) as? FontResource ?: return@FontFamilyResolver null
        val face = pickNearestFace(family.variants, { it.weight }, { it.italic }, weight, italic) ?: return@FontFamilyResolver null
        return@FontFamilyResolver dependencies.releasedBinary(face.contentHash)?.let { FontFaceBytes(it, face.contentHash) }
    }
    val namedDraft = dependencies.draftOf(catalog)?.let { CatalogReleaseRef(catalog, DraftRef.Id(it.key)) }
    // Which face applies is decided in the version being rendered, every time; only the bytes are
    // cached, by content hash ([ResolveFontFace]), so two versions never share a face by address.
    ResolveFontFace(
        catalog = catalog,
        slug = fontKey,
        weight = weight,
        italic = italic,
        catalogVersion = namedDraft ?: catalogVersion?.takeIf { it.catalog == catalog },
    ).query()?.let { face -> FontFaceBytes(face.content, face.contentHash) }
}

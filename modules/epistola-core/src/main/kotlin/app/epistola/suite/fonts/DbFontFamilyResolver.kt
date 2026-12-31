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
import app.epistola.suite.common.ids.FontKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.fonts.queries.ResolveFontFace
import app.epistola.suite.fonts.queries.pickNearestFace
import app.epistola.suite.generation.ContentOrigin
import app.epistola.suite.mediator.query

/**
 * Builds a tenant + template-catalog scoped [FontFamilyResolver] for a single
 * render. Not a Spring bean — the resolver carries per-render scope, so it's
 * constructed inline at the render call sites exactly like `AssetResolver`.
 *
 * Resolution: the generation layer hands us the structured `fontFamily` ref
 * (`{ slug, catalogKey }`) plus the requested CSS face (numeric `weight` +
 * `italic`). We resolve `catalogKey` to the catalog of what names the font
 * (the theme or stencil that set it, [ContentOrigin], else the template) when absent (same
 * convention as code-list / asset bindings), validate the slug, and dispatch
 * [ResolveFontFace] — which owns the nearest-weight matching against the
 * family's actual faces. A null return means "not found" — `FontCache` then
 * falls back to the built-in font.
 *
 * The mediator must be bound (`MediatorContext`) on the calling thread; all
 * render call sites already are.
 */
fun fontFamilyResolver(
    /** The template's catalog: a font no theme or stencil set is written in it, and names other catalogs by alias from it (ADR 0034, section 9). */
    template: CatalogId,
    /** The catalog version the render reads, for a render outside the message that targets it. */
    catalogVersion: CatalogReleaseRef? = null,
    /** Where a draft reads other catalogs' fonts: the release it pins, or the draft it names. */
    dependencies: DraftDependencyView,
): FontFamilyResolver = FontFamilyResolver { alias, slug, weight, italic ->
    val fontKey = FontKey.validateOrNull(slug) ?: return@FontFamilyResolver null
    // A font a theme or stencil set is named as that names it.
    val origin = ContentOrigin.parse(alias, template.tenantId) ?: ContentOrigin(template, version = null, alias)
    val named = dependencies.named(origin.catalog, origin.version, origin.alias) ?: return@FontFamilyResolver null
    val catalog = named.catalog
    named.release?.let { release ->
        val family = dependencies.released(release, "font", fontKey.value) as? FontResource ?: return@FontFamilyResolver null
        val face = pickNearestFace(family.variants, { it.weight }, { it.italic }, weight, italic) ?: return@FontFamilyResolver null
        return@FontFamilyResolver dependencies.releasedBinary(face.contentHash)?.let { FontFaceBytes(it, face.contentHash) }
    }
    val namedDraft = named.draft?.let { CatalogReleaseRef(catalog, DraftRef.Id(it.key)) }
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

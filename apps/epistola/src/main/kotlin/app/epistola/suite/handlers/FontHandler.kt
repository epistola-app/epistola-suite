// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.fonts

import app.epistola.suite.assets.AssetMediaType
import app.epistola.suite.assets.UnsupportedAssetTypeException
import app.epistola.suite.assets.commands.UploadAsset
import app.epistola.suite.catalog.Catalog
import app.epistola.suite.catalog.CatalogReadOnlyException
import app.epistola.suite.catalog.dependencies.Reach
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.FontId
import app.epistola.suite.common.ids.FontKey
import app.epistola.suite.common.ids.NewResourceKeys
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.fonts.commands.DeleteFont
import app.epistola.suite.fonts.commands.ImportFont
import app.epistola.suite.fonts.commands.ImportFontVariant
import app.epistola.suite.fonts.model.Font
import app.epistola.suite.fonts.model.FontInUseException
import app.epistola.suite.fonts.model.FontKind
import app.epistola.suite.fonts.queries.GetFontVariantContent
import app.epistola.suite.fonts.queries.GetFontVariants
import app.epistola.suite.fonts.queries.ListFonts
import app.epistola.suite.fonts.queries.ListVisibleFonts
import app.epistola.suite.handlers.CatalogDraftBar
import app.epistola.suite.handlers.CatalogPages
import app.epistola.suite.handlers.FromOtherCatalog
import app.epistola.suite.handlers.FromOtherCatalogs
import app.epistola.suite.handlers.TenantContentCaching
import app.epistola.suite.handlers.offersDeclaring
import app.epistola.suite.htmx.CatalogSegment
import app.epistola.suite.htmx.ModelBuilder
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalogParam
import app.epistola.suite.htmx.catalogSegment
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.isHtmx
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.i18n.Translator
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.tenants.queries.GetTenant
import jakarta.servlet.http.Part
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse

/**
 * UI handler for the backend-driven font picker (mirrors [AssetHandler]).
 *
 * Internal use only — these are NON-`/api` UI endpoints consumed by the
 * Lit editor/theme-editor. They MUST never be reached by external systems;
 * the REST API has its own (separate) surface.
 *
 * - `search`  → JSON list of the fonts visible to the editing context (the
 *   owning catalog + the always-present `system` catalog), each carrying the
 *   `@font-face` family name and one content URL per weight/italic face.
 * - `content` → streams a single font-face TTF with immutable cache headers.
 */
@Component
class FontHandler(
    private val assetTypeCatalog: app.epistola.suite.assets.AssetTypeCatalog,
    private val translator: Translator,
) {

    /**
     * Font management list page (mirrors `AssetHandler.list`). Lists font
     * families for the tenant (optionally filtered by catalog), each annotated
     * with its weight/italic faces; whether its catalog can be changed here
     * the template asks `catalogEditing`.
     */
    fun list(request: ServerRequest): ServerResponse = ServerResponse.ok().page("fonts/list") { fontPageModel(request) }

    /**
     * Upload dialog (mirrors `AssetHandler.newForm`). URL-addressable create
     * convention: an in-app trigger (hx-get) gets just the dialog fragment;
     * direct navigation / boost gets the host list page with the dialog embedded
     * and opened, uploading into the catalog it was opened on.
     */
    fun newForm(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        return request.htmx {
            fragment("fonts/new", "dialog") {
                "tenantId" to tenantKey.value
                // Opened from a list filtered to a draft, the dialog creates in that draft.
                // The catalog it was opened on, a draft or plain: a dialog opened from a catalog's page
                // creates there, rather than in whichever catalog sorts first.
                "draftSegment" to request.catalogParam()
            }
            onFullPage {
                page("fonts/list") {
                    fontPageModel(request)
                    "openDialog" to true
                }
            }
        }
    }

    /**
     * The catalog's fonts as the list page shows them: the page itself, and behind the create dialog
     * when `/new` is opened directly or a create is refused without HTMX. The segment may name a draft
     * (`letters@<draft>`); its rows are then the draft's.
     */
    private fun ModelBuilder.fontPageModel(request: ServerRequest) {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val tenantId = TenantId(tenantKey)
        // The filter may name a draft (`letters@2.0.0`); its families are then the draft's.
        val segment = request.catalogSegment()
        val version = segment.ref(tenantKey)
        val tenant = GetTenant(id = tenantKey).query()
        val catalogs = ListCatalogs(tenantKey).query()
        val fonts = ListFonts(tenantId = tenantId, catalog = segment.catalogIn(tenantId), catalogVersion = version).query()
        val bar = segment.let { s -> CatalogDraftBar.of(tenantKey, s) { "/tenants/${tenantKey.value}/catalogs/${it.value}/fonts" } }
        // What the catalogs this one depends on hold of this kind, listed read-only below its own.
        val fromOtherCatalogs = FromOtherCatalogs.of(bar, { c, v -> app.epistola.suite.fonts.queries.ListVisibleFonts(c, v).query().map { it.font } }, { it.catalogId }) { f, c, n -> FromOtherCatalog(f.name, "/tenants/${tenantKey.value}/catalogs/${c.address}/fonts", n) }
        "pageTitle" to translator.t("ep.app.fonts.fonts-epistola")
        "tenantId" to tenantKey.value
        "tenant" to tenant
        "catalogs" to catalogs
        "selectedCatalog" to segment.value
        "draftSegment" to segment
        "draftBar" to bar
        "fromOtherCatalogs" to fromOtherCatalogs
        "fonts" to fonts.map { toFontView(tenantId, it, version) }
        "activeNavSection" to "fonts"
    }

    /**
     * Upload handler: creates an `assets` row per provided face, then upserts
     * the family + variants via [ImportFont]. The form submits a repeating set
     * of faces — parallel `file` / `weight` / `italic` fields, one entry per
     * row. At least one face file is required. Only in a catalog that can be changed here.
     */
    fun upload(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val tenantId = TenantId(tenantKey)
        val multipartData = request.multipartData()

        fun field(name: String): String? = multipartData[name]?.firstOrNull()
            ?.let { String(it.inputStream.readAllBytes()).trim() }?.ifBlank { null }

        // Accumulate field → message (the OOB per-field error track) instead of
        // first-error-wins, so the dialog can surface every problem at once. The
        // repeating faces fold into ONE aggregate `faces` key (per-row errors are
        // out of scope), mirroring code-list's `errors.entries`.
        val errors = LinkedHashMap<String, UiText>()

        val slugStr = field("slug")
        val slug: FontKey? = when {
            slugStr == null -> {
                errors["slug"] = UiText("ep.app.font-handler.slug-is-required")
                null
            }

            else -> try {
                FontKey.of(slugStr).also {
                    // ImportFont also installs catalogs, so the rule for a new key is checked here.
                    NewResourceKeys.refusal("Font", it.value)?.let { refusal -> errors["slug"] = UiText.verbatim(refusal) }
                }
            } catch (e: IllegalArgumentException) {
                errors["slug"] = e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.font-handler.invalid-slug")
                null
            }
        }
        val name = field("name")
        if (name == null) errors["name"] = UiText("ep.app.font-handler.display-name-is-required")
        val kindStr = field("kind")
        val kind: FontKind? = when {
            kindStr == null -> {
                errors["kind"] = UiText("ep.app.font-handler.kind-is-required")
                null
            }

            else -> try {
                FontKind.fromWire(kindStr)
            } catch (e: IllegalArgumentException) {
                errors["kind"] = e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.font-handler.invalid-kind")
                null
            }
        }
        // The catalog the dialog was opened in, or one of its drafts (`letters@<draft>`), from the path.
        val catalogSegment = request.catalogSegment()
        val catalogKey = catalogSegment.key
        val catalog = catalogSegment.catalogIn(request.tenantId())
        val version = catalogSegment.ref(tenantKey)

        // Read each provided face ONCE (Part streams are one-shot), then validate
        // ALL of them before persisting anything — so a bad face reports an error
        // rather than leaving partially-created asset rows behind. Rows whose file
        // is empty are skipped (the form renders one row; extras may be blank).
        val fileParts: List<Part> = multipartData["file"].orEmpty()
        val weights: List<String> = multipartData["weight"].orEmpty()
            .map { String(it.inputStream.readAllBytes()).trim() }
        val italics: List<String> = multipartData["italic"].orEmpty()
            .map { String(it.inputStream.readAllBytes()).trim() }

        data class FaceRow(
            val weight: Int,
            val italic: Boolean,
            val filename: String,
            val mediaType: AssetMediaType,
            val bytes: ByteArray,
        )
        val rows = mutableListOf<FaceRow>()
        var faceError: UiText? = null
        for ((idx, part) in fileParts.withIndex()) {
            if ((part.submittedFileName ?: "").isBlank() || part.size <= 0L) continue
            val weight = weights.getOrNull(idx)?.toIntOrNull()
            if (weight == null) {
                faceError = UiText("ep.app.font-handler.each-face-needs-a-numeric-weight")
                break
            }
            if (weight !in 1..1000) {
                faceError = UiText("ep.app.font-handler.font-weight-must-be-between-1")
                break
            }
            val italic = italics.getOrNull(idx)?.equals("true", ignoreCase = true) == true
            val bytes = part.inputStream.use { it.readAllBytes() }
            val filename = part.submittedFileName
                ?: "${slug?.value ?: "font"}-$weight${if (italic) "i" else ""}"
            val mediaType = fontMediaType(filename)
            if (mediaType == null) {
                faceError = UiText("ep.app.font-handler.unsupported-font-file-use-a-ttf", filename)
                break
            }
            rows += FaceRow(
                weight = weight,
                italic = italic,
                filename = filename,
                mediaType = mediaType,
                bytes = bytes,
            )
        }
        if (faceError == null && rows.isEmpty()) {
            faceError = UiText("ep.app.font-handler.at-least-one-face-file-is")
        }
        if (faceError == null && rows.map { it.weight to it.italic }.toSet().size != rows.size) {
            faceError = UiText("ep.app.font-handler.each-weight-italic-face-must-be")
        }
        if (faceError == null) {
            for (row in rows) {
                try {
                    assetTypeCatalog.require(row.mediaType.mimeType)
                } catch (_: UnsupportedAssetTypeException) {
                    faceError = UiText("ep.app.font-handler.unsupported-font-format-use-a-ttf")
                    break
                }
                val reason = app.epistola.generation.pdf.FontBytesValidator.rejectionReason(row.bytes)
                if (reason != null) {
                    faceError = if (row.italic) UiText("ep.app.font-handler.face-italic-rejected", row.weight, reason) else UiText("ep.app.font-handler.face-rejected", row.weight, reason)
                    break
                }
            }
        }
        if (faceError != null) errors["faces"] = faceError

        // Persist only when everything validated. ImportFont can still
        // reject a catalog that cannot be changed here — fold that onto the catalog field.
        if (errors.isEmpty()) {
            try {
                // A face's file is the font's own binary (ADR 0033), not an asset.
                val importVariants = rows.map { row -> ImportFontVariant(row.weight, row.italic, row.mediaType.mimeType, row.bytes) }
                ImportFont(
                    catalog = catalog,
                    slug = slug!!.value,
                    name = name!!,
                    kind = kind!!.wire,
                    variants = importVariants,
                    catalogVersion = version,
                ).execute()
            } catch (e: CatalogReadOnlyException) {
                errors["catalog"] = e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.font-handler.catalog-is-read-only")
            }
        }

        if (errors.isNotEmpty()) {
            // Browser dialog (HTMX): OOB-swap the per-field spans only — never
            // re-render the form body (file inputs + added face rows would be lost).
            if (request.isHtmx) {
                return request.htmx {
                    dialogFieldErrorsOob("fonts/new", "field-errors", errors)
                    // Boosted full-page submit: re-render the host page with the
                    // dialog open and the messages shown (files can't survive a
                    // full navigation regardless).
                    onFullPage {
                        page(422, "fonts/list") {
                            fontPageModel(request)
                            "openDialog" to true
                            "errors" to errors
                        }
                    }
                }
            }
            // Editor / non-HTMX JSON contract (unchanged): first error message.
            return ServerResponse.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("error" to errors.values.first().resolve(translator, translator.currentLocale())))
        }

        // Success. Browser dialog: close + OOB-refresh the grid; boosted: redirect.
        if (request.isHtmx) {
            val draft = catalogSegment.takeIf { it.draft != null }
            val fonts = ListFonts(tenantId = tenantId, catalog = draft?.catalogIn(tenantId), catalogVersion = version).query().map { toFontView(tenantId, it, version) }
            return request.htmx {
                dialogSuccess("fonts/list", "font-grid-items", CatalogPages.list(request, tenantKey, "fonts")) {
                    "tenantId" to tenantKey.value
                    "tenant" to GetTenant(id = tenantKey).query()
                    "fonts" to fonts
                    "draftSegment" to draft
                }
                onFullPage { redirect(CatalogPages.list(request, tenantKey, "fonts")) }
            }
        }
        // Editor / non-HTMX JSON contract (unchanged).
        return ServerResponse.ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("slug" to slug!!.value, "catalogKey" to catalogKey.value))
    }

    /**
     * Delete a font family + its uploaded binaries (a catalog that can be changed here only). Surfaces
     * [FontInUseException] the same way `AssetHandler.delete` surfaces
     * `AssetInUseException` — a JSON 400 the confirm dialog renders inline.
     */
    fun delete(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val tenantId = TenantId(tenantKey)
        val segment = request.catalogSegment()
        val catalog = segment.catalogIn(request.tenantId())
        val version = segment.ref(tenantKey)
        val slug = FontKey.of(request.pathVariable("slug"))
        try {
            DeleteFont(
                fontId = FontId(slug, catalog),
                catalogVersion = version,
            ).execute()
        } catch (e: FontInUseException) {
            return ServerResponse.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("error" to e.message))
        } catch (e: CatalogReadOnlyException) {
            return ServerResponse.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("error" to e.message))
        }

        val tenant = GetTenant(id = tenantKey).query()
        val draft = segment.takeIf { it.draft != null }
        val fonts = ListFonts(tenantId = tenantId, catalog = draft?.catalogIn(tenantId), catalogVersion = version).query()
        return request.htmx {
            fragment("fonts/list", "font-grid-items") {
                "tenantId" to tenantKey.value
                "tenant" to tenant
                "fonts" to fonts.map { toFontView(tenantId, it, version) }
                "draftSegment" to draft
            }
            onFullPage { redirect(CatalogPages.list(request, tenantKey, "fonts")) }
        }
    }

    /** List-row view model: family metadata + its weight/italic faces. */
    private fun toFontView(tenantId: TenantId, font: Font, version: CatalogReleaseRef? = null): Map<String, Any?> {
        val faces = GetFontVariants(
            fontId = FontId(font.slug, font.catalogId),
            catalogVersion = version,
        ).query().map { row ->
            mapOf(
                "weight" to row.weight,
                "italic" to row.italic,
                "label" to faceLabel(row.weight, row.italic),
            )
        }
        return mapOf(
            "slug" to font.slug.value,
            "name" to font.name,
            "kind" to font.kind.wire,
            "catalogKey" to font.catalogKey.value,
            // Its catalog by address (ADR 0034, section 9), which its links name.
            "catalogId" to font.catalogId,
            "variants" to faces,
        )
    }

    /** Human-friendly chip label, e.g. `400`, `700 italic`. */
    private fun faceLabel(weight: Int, italic: Boolean): String = if (italic) "$weight italic" else "$weight"

    fun search(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val tenantId = TenantId(tenantKey)
        // The editor asks for its template's catalog segment: a draft's own families are the draft's.
        val segment = request.catalogParam()
        val catalogFilter = segment?.catalogIn(tenantId)
        val version = segment?.ref(tenantKey)

        // The fonts the editing context can use (ListVisibleFonts): its own catalog's and those of each
        // catalog it declares, each read at the release or draft its declaration names, which is what
        // renders. Without a catalog (an editor opened outside one), the system catalog's. Where
        // declaring can land, the other catalogs' fonts too, marked undeclared: the picker offers
        // them apart and declares the catalog before one is used.
        val editing = catalogFilter ?: app.epistola.suite.catalog.system.systemCatalog(tenantKey)
        val usable = ListVisibleFonts(catalog = editing, catalogVersion = version).query().map { it to true }
        val other = if (catalogFilter != null && offersDeclaring(editing, version)) {
            ListVisibleFonts(catalog = editing, catalogVersion = version, reach = Reach.UNDECLARED).query().map { it to false }
        } else {
            emptyList()
        }

        val fontInfoList = (usable + other).map { (visible, declared) ->
            val (font, rows, at) = visible
            val family = "epistola-${font.catalogKey.value}-${font.slug.value}"
            // Face bytes are served from the version the font was read at (and cached under its URL).
            val faceSegment = at?.let { CatalogSegment(it.catalogKey, it.draft.toString(), it.catalog.namespace).value } ?: font.catalogId.address
            mapOf(
                "slug" to font.slug.value,
                "name" to font.name,
                "kind" to font.kind.wire,
                "catalogKey" to font.catalogKey.value,
                "catalog" to font.catalogId.address,
                "declared" to declared,
                "variants" to rows.map { mapOf("weight" to it.weight, "italic" to it.italic) },
                "css" to mapOf(
                    "family" to family,
                    "faces" to rows.map { row ->
                        mapOf(
                            "weight" to row.weight,
                            "italic" to row.italic,
                            "url" to "/tenants/${tenantKey.value}/catalogs/$faceSegment/fonts/" +
                                "${font.slug.value}/${row.weight}/${row.italic}/content",
                        )
                    },
                ),
            )
        }

        return ServerResponse.ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(fontInfoList)
    }

    fun content(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val segment = request.catalogSegment()
        val catalog = segment.catalogIn(request.tenantId())
        val slug = FontKey.of(request.pathVariable("slug"))
        val weight = request.pathVariable("weight").toIntOrNull()
            ?.takeIf { it in 1..1000 }
            ?: return ServerResponse.notFound().build()
        val italic = request.pathVariable("italic").toBooleanStrictOrNull()
            ?: return ServerResponse.notFound().build()

        val bytes = GetFontVariantContent(
            catalog = catalog,
            slug = slug,
            weight = weight,
            italic = italic,
            catalogVersion = segment.ref(tenantKey),
        ).query() ?: return ServerResponse.notFound().build()

        val etag = TenantContentCaching.etagOf(bytes)
        TenantContentCaching.notModified(request, etag)?.let { return it }
        return ServerResponse.ok()
            .contentType(MediaType.parseMediaType("font/ttf"))
            .header(HttpHeaders.CACHE_CONTROL, TenantContentCaching.CACHE_CONTROL)
            .header(HttpHeaders.ETAG, etag)
            .body(bytes)
    }

    private companion object {
        /**
         * Browser-supplied multipart media types are advisory: Chromium can
         * source them from the host OS and enterprise-managed registries. Use
         * the accepted filename extension for the canonical stored media type;
         * [app.epistola.generation.pdf.FontBytesValidator] remains the content
         * authority before anything is persisted.
         */
        fun fontMediaType(filename: String): AssetMediaType? = when (
            filename.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        ) {
            "ttf" -> AssetMediaType.TTF
            "otf" -> AssetMediaType.OTF
            else -> null
        }
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.stencils

import app.epistola.suite.assets.AssetMediaType
import app.epistola.suite.assets.commands.DeleteAsset
import app.epistola.suite.assets.commands.UploadAsset
import app.epistola.suite.catalog.CatalogKey
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeclaredCatalogDependency
import app.epistola.suite.catalog.commands.UpdateCatalogDependencies
import app.epistola.suite.catalog.declareDependency
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CreateCatalogDraft
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.fonts.commands.ImportFont
import app.epistola.suite.fonts.commands.ImportFontVariant
import app.epistola.suite.fonts.model.FontKind
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.commands.CreateStencil
import app.epistola.suite.stencils.commands.UpdateStencil
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.invariants.SkipCatalogInvariants
import app.epistola.suite.testing.publishAndRelease
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.template.model.TemplateDocument
import com.itextpdf.io.font.FontProgramFactory
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.EventType
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData
import com.itextpdf.kernel.pdf.canvas.parser.data.ImageRenderInfo
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/**
 * What a stencil names is read as the stencil's own release names it (ADR 0034, section 9), wherever it
 * is used: its fonts, its images and the stencils in it. Here `parts` pins `type` 1.0.0, and `letters`
 * uses a stencil of `parts`, while `type` 2.0.0 is not what the stencil was made with.
 */
class StencilOriginTest : IntegrationTestBase() {

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    @Autowired
    private lateinit var jdbi: Jdbi

    /** What the template's own catalog says about `type`: nothing, or that it uses the newer release. */
    enum class TemplateCatalog { DOES_NOT_DECLARE_IT, PINS_NEWER }

    private val right = font("Regular")
    private val wrong = font("Bold")

    @ParameterizedTest
    @EnumSource(TemplateCatalog::class)
    fun `a stencil's font of another catalog is of the release the stencil was made with`(template: TemplateCatalog) {
        val c = catalogs("Stencil font")
        withMediator {
            importFont(c.type, right)
            mediator.releaseNext(c.type)
            declareDependency(c.tenant, c.parts.key, on = c.type.key)
            stencil(c.parts, "header", text(font = mapOf("key" to "corporate", "catalogKey" to "type")))
            releaseWith(c, template) { importFont(c.type, wrong) }
        }
        assertFonts(c.letters, right)
    }

    @ParameterizedTest
    @EnumSource(TemplateCatalog::class)
    fun `a stencil in a stencil is of the release the outer one was made with, and so is its font`(template: TemplateCatalog) {
        val c = catalogs("Nested stencil")
        withMediator {
            importFont(c.type, right)
            stencil(c.type, "inner", text(font = mapOf("key" to "corporate")))
            mediator.releaseNext(c.type)
            declareDependency(c.tenant, c.parts.key, on = c.type.key)
            stencil(
                c.parts,
                "header",
                stencilDocument {
                    stencil("in", "inner", catalogKey = "type")
                    build("in")
                },
            )
            releaseWith(c, template) { importFont(c.type, wrong) }
        }
        assertFonts(c.letters, right)
    }

    @ParameterizedTest
    @EnumSource(TemplateCatalog::class)
    fun `a stencil's image stays when a newer release no longer has it`(template: TemplateCatalog) {
        val c = catalogs("Stencil image")
        withMediator {
            val image = UploadAsset(c.type, "logo.png", AssetMediaType.PNG, png(), LOGO_SIZE, LOGO_SIZE, catalogVersion = null).execute()
            mediator.releaseNext(c.type)
            declareDependency(c.tenant, c.parts.key, on = c.type.key)
            stencil(
                c.parts,
                "header",
                stencilDocument {
                    node("logo", "image", mapOf("imageKey" to image.id.value, "catalogKey" to "type", "alt" to "Logo", "width" to "24pt", "height" to "24pt"))
                    build("logo")
                },
            )
            releaseWith(c, template) {
                // Its next version no longer uses the image, so it can go; the release still does.
                UpdateStencil(StencilId(StencilKey.of("header"), c.parts), content = text(font = null), catalogVersion = null).execute()
                DeleteAsset(c.tenant, image.id, catalogVersion = null).execute()
                importFont(c.type, wrong)
            }
        }
        assertThat(rendered(c.letters)).allSatisfy { how, pdf -> assertThat(logos(pdf)).`as`(how).isEqualTo(1) }
    }

    @Test
    fun `what a stencil of another catalog's draft uses is of the release that draft pins`() {
        val c = catalogs("Stencil draft")
        withMediator {
            importFont(c.type, right)
            stencil(c.type, "inner", text(font = mapOf("key" to "corporate")))
            val image = UploadAsset(c.type, "logo.png", AssetMediaType.PNG, png(), LOGO_SIZE, LOGO_SIZE, catalogVersion = null).execute()
            mediator.releaseNext(c.type)
            declareDependency(c.tenant, c.parts.key, on = c.type.key)
            stencil(
                c.parts,
                "header",
                stencilDocument {
                    stencil("in", "inner", catalogKey = "type")
                    node("logo", "image", mapOf("imageKey" to image.id.value, "catalogKey" to "type", "alt" to "Logo", "width" to "24pt", "height" to "24pt"))
                    build("in", "logo")
                },
            )
            // `parts` has no release, so this names its draft.
            declareDependency(c.tenant, c.letters.key, on = c.parts.key)
            importFont(c.type, wrong)
            letter(c.letters)
        }
        val preview = preview(c.letters, workingCopy = true)
        assertThat(fontsOf(preview)).containsExactly(nameOf(right))
        assertThat(logos(preview)).isEqualTo(1)
    }

    @Test
    fun `what a stencil of another catalog's draft uses is of the draft that one names, though the template pins a release`() {
        val c = catalogs("Stencil draft of a draft")
        withMediator {
            importFont(c.type, wrong)
            stencil(c.type, "inner", text(font = mapOf("key" to "corporate")))
            mediator.releaseNext(c.type)
            importFont(c.type, right)
            declareDependency(c.tenant, c.parts.key, on = c.type.key, draft = true)
            stencil(
                c.parts,
                "header",
                stencilDocument {
                    stencil("in", "inner", catalogKey = "type")
                    build("in")
                },
            )
            declareDependency(c.tenant, c.letters.key, on = c.parts.key)
            declareDependency(c.tenant, c.letters.key, on = c.type.key)
            letter(c.letters)
        }
        assertThat(fontsOf(preview(c.letters, workingCopy = true))).containsExactly(nameOf(right))
    }

    @Test
    fun `an image a stencil names without a catalog is of the draft that stencil is read from`() {
        val c = catalogs("Stencil image of a draft")
        withMediator {
            importFont(c.type, wrong)
            mediator.releaseNext(c.type)
            // Only these drafts hold the images: not their catalogs' next versions, nor any release.
            val typeDraft = draft(c.type)
            stencil(c.type, "inner", logo(upload(c.type, typeDraft)), typeDraft)
            val partsDraft = draft(c.parts)
            dependOn(c.parts, partsDraft, c.type, typeDraft)
            val header = stencilDocument {
                stencil("in", "inner", catalogKey = "type")
                node("logo", "image", mapOf("imageKey" to upload(c.parts, partsDraft), "alt" to "Logo", "width" to "24pt", "height" to "24pt"))
                build("in", "logo")
            }
            stencil(c.parts, "header", header, partsDraft)
            dependOn(c.letters, null, c.parts, partsDraft)
            declareDependency(c.tenant, c.letters.key, on = c.type.key)
            letter(c.letters)
        }
        assertThat(logos(preview(c.letters, workingCopy = true))).`as`("the image of parts' draft, and the one of the draft of type it names").isEqualTo(2)
    }

    @Test
    @SkipCatalogInvariants("takes the pins from a release, as one cut before 2.0 has none")
    fun `a stencil of a release that pins nothing reads the release the template's pins`() {
        val c = catalogs("Unpinned stencil")
        withMediator {
            importFont(c.type, right)
            mediator.releaseNext(c.type)
            declareDependency(c.tenant, c.parts.key, on = c.type.key)
            declareDependency(c.tenant, c.letters.key, on = c.type.key)
            stencil(c.parts, "header", text(font = mapOf("key" to "corporate", "catalogKey" to "type")))
            releaseWith(c, TemplateCatalog.DOES_NOT_DECLARE_IT) { importFont(c.type, wrong) }
        }
        // As a release cut before 2.0 is.
        jdbi.useHandle<Exception> { handle ->
            handle.execute("SET session_replication_role = replica")
            val removed = handle.createUpdate(
                """
                DELETE FROM catalog_version_dependencies d USING catalog_versions v, catalogs c
                WHERE v.tenant_key = d.tenant_key AND v.version_id = d.version_id AND v.state = 'released'
                  AND c.tenant_key = v.tenant_key AND c.catalog_id = v.catalog_id AND c.catalog_key = 'parts' AND d.tenant_key = :t
                """,
            ).bind("t", c.tenant).execute()
            handle.execute("SET session_replication_role = DEFAULT")
            assertThat(removed).isPositive()
        }
        assertFonts(c.letters, right)
    }

    /** Releases `parts` and a template of `letters` using its `header`, and [type] 2.0.0 with what [newer] does. */
    private fun releaseWith(c: Catalogs, template: TemplateCatalog, newer: () -> Unit) {
        mediator.releaseNext(c.parts)
        declareDependency(c.tenant, c.letters.key, on = c.parts.key)
        if (template == TemplateCatalog.DOES_NOT_DECLARE_IT) releaseLetter(c.letters)
        newer()
        mediator.releaseNext(c.type)
        if (template == TemplateCatalog.PINS_NEWER) {
            declareDependency(c.tenant, c.letters.key, on = c.type.key)
            releaseLetter(c.letters)
        }
    }

    private fun releaseLetter(letters: CatalogId) {
        mediator.publishAndRelease(letter(letters))
    }

    /** A template of [letters] using the `header` of `parts`. */
    private fun letter(letters: CatalogId): VariantId {
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("invoice"), letters))
        CreateDocumentTemplate(variant.templateId, "Invoice", catalogVersion = null).execute()
        val model = stencilDocument {
            stencil("header", "header", catalogKey = "parts")
            build("header")
        }
        UpdateVariantContent(variant, model, catalogVersion = null).execute()
        return variant
    }

    private fun text(font: Map<String, String>?): TemplateDocument {
        val document = stencilDocument {
            text("line", "HELLO")
            build("line")
        }
        if (font == null) return document
        return document.copy(nodes = document.nodes.mapValues { (id, node) -> if (id == "line") node.copy(styles = mapOf("fontFamily" to font)) else node })
    }

    private fun stencil(catalog: CatalogId, key: String, content: TemplateDocument, version: CatalogReleaseRef? = null) {
        CreateStencil(StencilId(StencilKey.of(key), catalog), key, content = content, catalogVersion = version).execute()
    }

    /** A draft of [catalog] beside its next version. */
    private fun draft(catalog: CatalogId) = CatalogReleaseRef(catalog, DraftRef.Id(CreateCatalogDraft(catalog, "Redesign").execute().versionId))

    private fun dependOn(catalog: CatalogId, version: CatalogReleaseRef?, other: CatalogId, draft: CatalogReleaseRef) {
        val key = (draft.draft as DraftRef.Id).key
        val target = GetCatalog(other).query()!!
        UpdateCatalogDependencies(catalog, listOf(DeclaredCatalogDependency(target.registry, target.namespace, other.key.value, null, key)), catalogVersion = version).execute()
    }

    private fun upload(catalog: CatalogId, version: CatalogReleaseRef): String = UploadAsset(catalog, "logo.png", AssetMediaType.PNG, png(), LOGO_SIZE, LOGO_SIZE, catalogVersion = version).execute().id.value

    private fun logo(imageKey: String) = stencilDocument {
        node("logo", "image", mapOf("imageKey" to imageKey, "alt" to "Logo", "width" to "24pt", "height" to "24pt"))
        build("logo")
    }

    private fun assertFonts(letters: CatalogId, expected: ByteArray) {
        assertThat(rendered(letters)).allSatisfy { how, pdf -> assertThat(fontsOf(pdf)).`as`(how).containsExactly(nameOf(expected)) }
    }

    /** The document as a preview of the working copy and as its release render it. */
    private fun rendered(letters: CatalogId): Map<String, ByteArray> = mapOf("preview" to true, "release" to false).mapValues { (_, workingCopy) -> preview(letters, workingCopy) }

    private fun preview(letters: CatalogId, workingCopy: Boolean): ByteArray = withMediator {
        PreviewDocument(catalog = letters, templateId = TemplateKey.of("invoice"), data = objectMapper.createObjectNode(), variantId = VariantKey.INITIAL, workingCopy = workingCopy, catalogVersion = null).query()
    }

    private data class Catalogs(val tenant: TenantKey, val letters: CatalogId, val parts: CatalogId, val type: CatalogId)

    private fun catalogs(name: String): Catalogs {
        val tenant = createTenant(name).id
        val (letters, parts, type) = catalogs(tenant, "letters", "parts", "type")
        return Catalogs(tenant, letters, parts, type)
    }

    private fun png(): ByteArray = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(LOGO_SIZE, LOGO_SIZE, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

    private fun logos(pdf: ByteArray): Int {
        var count = 0
        PdfDocument(PdfReader(pdf.inputStream())).use { document ->
            val listener = object : IEventListener {
                override fun eventOccurred(data: IEventData?, type: EventType?) {
                    if (data is ImageRenderInfo && data.image.width.toInt() == LOGO_SIZE) count++
                }

                override fun getSupportedEvents(): Set<EventType> = setOf(EventType.RENDER_IMAGE)
            }
            for (page in 1..document.numberOfPages) PdfCanvasProcessor(listener).processPageContent(document.getPage(page))
        }
        return count
    }

    private fun catalogs(tenant: TenantKey, vararg keys: String): List<CatalogId> = withMediator {
        keys.map { key -> testCatalog(tenant, CatalogKey.of(key)).also { CreateCatalog(tenant, it.key, key).execute() } }
    }

    private fun importFont(c: CatalogId, font: ByteArray) {
        ImportFont(c, slug = "corporate", name = "Corporate", kind = FontKind.SANS.wire, variants = listOf(ImportFontVariant(400, false, "font/ttf", font)), catalogVersion = null).execute()
    }

    private fun font(face: String): ByteArray = requireNotNull(javaClass.classLoader.getResourceAsStream("epistola/catalogs/system/binaries/fonts/inter/inter-$face.ttf")).use { it.readBytes() }

    private fun nameOf(font: ByteArray): String = FontProgramFactory.createFont(font).fontNames.fontName

    /** The fonts the document's own text is drawn in, the preview's watermark left out. */
    private fun fontsOf(pdf: ByteArray): Set<String> {
        val fonts = mutableSetOf<String>()
        PdfDocument(PdfReader(pdf.inputStream())).use { document ->
            val listener = object : IEventListener {
                override fun eventOccurred(data: IEventData?, type: EventType?) {
                    if (type != EventType.RENDER_TEXT) return
                    val info = data as TextRenderInfo
                    if (info.text.isNotBlank() && "HELLO".contains(info.text.trim())) fonts += info.font.fontProgram.fontNames.fontName.substringAfter('+')
                }

                override fun getSupportedEvents(): Set<EventType>? = null
            }
            for (page in 1..document.numberOfPages) PdfCanvasProcessor(listener).processPageContent(document.getPage(page))
        }
        return fonts
    }

    private companion object {
        /** Pixels, unlike anything else a preview draws. */
        const val LOGO_SIZE = 3
    }
}

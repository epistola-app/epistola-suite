// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.suite.catalog.CatalogKey
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.declareDependency
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.fonts.commands.ImportFont
import app.epistola.suite.fonts.commands.ImportFontVariant
import app.epistola.suite.fonts.model.FontKind
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.stencilDocument
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.UpdateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.publishAndRelease
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.themes.commands.CreateTheme
import app.epistola.template.model.ThemeRefOverride
import com.itextpdf.io.font.FontProgramFactory
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.EventType
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper

/**
 * A font is read from the catalog of the content that names it (ADR 0034, section 9): one a template
 * sets as the template's catalog names it, one a theme sets as the theme's does, in the release it is
 * in. Alike in a preview and a release, and whether the template or its variant chose the theme.
 *
 * Every catalog calls its font `corporate`, so that reading it from the wrong one shows.
 */
class FontOriginTest : IntegrationTestBase() {

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    /** What chooses the theme, which is the `brand` catalog's. */
    enum class ChosenBy { TEMPLATE, VARIANT }

    private val right = font("Regular")
    private val wrong = font("Bold")

    @ParameterizedTest
    @EnumSource(ChosenBy::class)
    fun `a template's own font is its catalog's, not the one of the theme's catalog`(chosenBy: ChosenBy) {
        val tenant = createTenant("Own font").id
        val (letters, brand) = catalogs(tenant, "letters", "brand")
        withMediator {
            importFont(brand, wrong)
            theme(brand, mapOf("key" to "corporate"))
            mediator.releaseNext(brand)
            importFont(letters, right)
            declareDependency(tenant, letters.key, on = brand.key)
        }
        assertDrawnInRightFont(letters, chosenBy, textFont = mapOf("key" to "corporate"))
    }

    @ParameterizedTest
    @EnumSource(ChosenBy::class)
    fun `a template's own font is found when the theme's catalog has none`(chosenBy: ChosenBy) {
        val tenant = createTenant("Only font").id
        val (letters, brand) = catalogs(tenant, "letters", "brand")
        withMediator {
            theme(brand, null)
            mediator.releaseNext(brand)
            importFont(letters, right)
            declareDependency(tenant, letters.key, on = brand.key)
        }
        assertDrawnInRightFont(letters, chosenBy, textFont = mapOf("key" to "corporate"))
    }

    @ParameterizedTest
    @EnumSource(ChosenBy::class)
    fun `a font a template takes from another catalog is the one of the release the template's catalog pins`(chosenBy: ChosenBy) {
        val tenant = createTenant("Pinned font").id
        val (letters, brand, type) = catalogs(tenant, "letters", "brand", "type")
        withMediator {
            importFont(type, right)
            mediator.releaseNext(type)
            theme(brand, null)
            mediator.releaseNext(brand)
            declareDependency(tenant, letters.key, on = brand.key)
            declareDependency(tenant, letters.key, on = type.key)
            importFont(type, wrong)
            mediator.releaseNext(type)
        }
        assertDrawnInRightFont(letters, chosenBy, textFont = mapOf("key" to "corporate", "catalogKey" to "type"))
    }

    @ParameterizedTest
    @EnumSource(ChosenBy::class)
    fun `a font a theme takes from another catalog is the one of the release the theme's catalog pins`(chosenBy: ChosenBy) {
        val tenant = createTenant("Theme pin").id
        val (letters, brand, type) = catalogs(tenant, "letters", "brand", "type")
        withMediator {
            importFont(type, right)
            mediator.releaseNext(type)
            declareDependency(tenant, brand.key, on = type.key)
            theme(brand, mapOf("key" to "corporate", "catalogKey" to "type"))
            mediator.releaseNext(brand)
            importFont(type, wrong)
            mediator.releaseNext(type)
            declareDependency(tenant, letters.key, on = brand.key)
            declareDependency(tenant, letters.key, on = type.key)
        }
        assertDrawnInRightFont(letters, chosenBy, textFont = null)
    }

    private fun catalogs(tenant: TenantKey, vararg keys: String): List<CatalogId> = withMediator {
        keys.map { key -> testCatalog(tenant, CatalogKey.of(key)).also { CreateCatalog(tenant, it.key, key).execute() } }
    }

    /** Renders a text of [letters], in [textFont] or in the theme's font, as a preview and as a release. */
    private fun assertDrawnInRightFont(letters: CatalogId, chosenBy: ChosenBy, textFont: Map<String, String>?) {
        val template = TemplateId(TemplateKey.of("invoice"), letters)
        val variant = VariantId(VariantKey.INITIAL, template)
        withMediator {
            CreateDocumentTemplate(template, "Invoice", catalogVersion = null).execute()
            if (chosenBy == ChosenBy.TEMPLATE) UpdateDocumentTemplate(template, themeId = ThemeKey.of("house"), themeCatalog = testCatalog(letters.tenantKey, CatalogKey.of("brand")), catalogVersion = null).execute()
            val plain = stencilDocument {
                text("line", "HELLO")
                build("line")
            }
            val content = plain.copy(
                nodes = plain.nodes.mapValues { (id, node) -> if (id == "line" && textFont != null) node.copy(styles = mapOf("fontFamily" to textFont)) else node },
                themeRef = if (chosenBy == ChosenBy.VARIANT) ThemeRefOverride(themeKey = "house", catalogKey = "brand") else plain.themeRef,
            )
            UpdateVariantContent(variant, content, catalogVersion = null).execute()
            mediator.publishAndRelease(variant)
        }
        val expected = FontProgramFactory.createFont(right, false).fontNames.fontName
        for (workingCopy in listOf(true, false)) {
            val pdf = withMediator {
                PreviewDocument(catalog = letters, templateId = template.key, data = objectMapper.createObjectNode(), variantId = variant.key, workingCopy = workingCopy, catalogVersion = null).query()
            }
            assertThat(fontsOf(pdf)).`as`(if (workingCopy) "the preview" else "the release").containsExactly(expected)
        }
    }

    private fun importFont(c: CatalogId, font: ByteArray) {
        ImportFont(c, slug = "corporate", name = "Corporate", kind = FontKind.SANS.wire, variants = listOf(ImportFontVariant(400, false, "font/ttf", font)), catalogVersion = null).execute()
    }

    private fun theme(c: CatalogId, font: Map<String, String>?) {
        CreateTheme(ThemeId(ThemeKey.of("house"), c), "House", documentStyles = if (font == null) mapOf("color" to "#111111") else mapOf("fontFamily" to font), catalogVersion = null).execute()
    }

    private fun font(face: String): ByteArray = requireNotNull(javaClass.classLoader.getResourceAsStream("epistola/catalogs/system/binaries/fonts/inter/inter-$face.ttf")).use { it.readBytes() }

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
}

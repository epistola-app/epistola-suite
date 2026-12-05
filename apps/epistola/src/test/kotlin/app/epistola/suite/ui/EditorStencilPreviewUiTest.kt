// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.stencils.commands.CreateStencil
import app.epistola.suite.stencils.commands.UpdateStencil
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.testCatalog
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRef
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import com.microsoft.playwright.Response
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.assertj.core.api.Assertions
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayInputStream

/**
 * A stencil inserted in the editor shows in the preview straight away, without toggling the preview
 * (#1544). The server renders a stencil from its stored content, not from what the editor shows, so
 * each case checks the PDF the preview fetched right after the insert: into an empty template and
 * after other content, from the template's own catalog, from a catalog it does not declare yet, from
 * a released catalog in which the stencil changed since, and a page header bound to a parameter or
 * left to its default.
 */
class EditorStencilPreviewUiTest : BasePlaywrightTest() {

    private val letters = CatalogKey.of("letters")
    private val shared = CatalogKey.of("shared")

    @Test
    fun `a stencil inserted into an empty template shows in the preview`() {
        val tenant = setUp("Stencil Preview Empty")
        withMediator { createStencil(tenant, letters, content(text("Kop uit de stencil"))) }

        openEditorWithPreview(tenant)
        val preview = previewAfter { insertStencil() }

        Assertions.assertThat(pdfText(preview)).contains("Kop uit de stencil")
    }

    @Test
    fun `a stencil inserted after existing content shows in the preview`() {
        val tenant = setUp("Stencil Preview Existing")
        withMediator {
            createStencil(tenant, letters, content(text("Kop uit de stencil")))
            UpdateVariantContent(variantId = variant(tenant), templateModel = content(text("Bestaande tekst")), catalogVersion = null).execute()
        }

        openEditorWithPreview(tenant)
        val preview = previewAfter { insertStencil() }

        Assertions.assertThat(pdfText(preview)).contains("Bestaande tekst", "Kop uit de stencil")
    }

    @Test
    fun `a stencil of a catalog not declared yet shows in the preview once inserted`() {
        val tenant = setUp("Stencil Preview Undeclared")
        withMediator { createStencil(tenant, shared, content(text("Kop uit shared"))) }
        // The editor asks with the browser's own confirm whether to add the dependency.
        page.onDialog { it.accept() }

        openEditorWithPreview(tenant)
        val preview = previewAfter { insertStencil() }

        Assertions.assertThat(pdfText(preview)).contains("Kop uit shared")
    }

    @Test
    fun `a stencil changed since its catalog's release shows as the editor shows it`() {
        val tenant = setUp("Stencil Preview Released")
        withMediator {
            val kop = createStencil(tenant, shared, content(text("Kop in de release")))
            MarkCatalogReady(testCatalog(tenant, shared), catalogVersion = null).execute()
            ReleaseCatalogDraft(testCatalog(tenant, shared), version = "1.0.0", catalogVersion = null).execute()
            UpdateStencil(id = kop, content = content(text("Kop na de release")), catalogVersion = null).execute()
        }
        page.onDialog { it.accept() }

        openEditorWithPreview(tenant)
        val preview = previewAfter { insertStencil() }

        assertThat(page.getByText("Kop na de release").first()).isVisible()
        Assertions.assertThat(pdfText(preview)).contains("Kop na de release")
    }

    @Test
    fun `a page header stencil bound to a parameter shows in the preview`() {
        val tenant = setUp("Stencil Preview Header")
        val schema = ObjectMapper().readTree("""{"type":"object","properties":{"naam":{"type":"string"}},"required":["naam"]}""")
        withMediator {
            CreateStencil(
                id = StencilId(StencilKey.of("kop"), testCatalog(tenant, letters)),
                name = "Kop",
                content = headerWithExpression(),
                parameterSchema = schema,
                catalogVersion = null,
            ).execute()
        }

        openEditorWithPreview(tenant)
        val preview = previewAfter {
            insertStencil {
                page.locator(".binding-row-input").first().fill("'Jan'")
                page.locator(".binding-row-input").first().press("Tab")
                page.getByTestId("stencil-picker-insert").click()
            }
        }

        Assertions.assertThat(pdfText(preview)).contains("Kop voor Jan")
    }

    /**
     * A required parameter with a default needs no binding (#1545): the stencil inserts without one,
     * and the preview renders the default instead of refusing with "requires parameter 'naam', but it
     * has no binding or default".
     */
    @Test
    fun `a required parameter with a default needs no binding for the preview`() {
        val tenant = setUp("Stencil Preview Default")
        val schema = ObjectMapper().readTree("""{"type":"object","properties":{"naam":{"type":"string","default":"Jan"}},"required":["naam"]}""")
        withMediator {
            CreateStencil(
                id = StencilId(StencilKey.of("kop"), testCatalog(tenant, letters)),
                name = "Kop",
                content = headerWithExpression(),
                parameterSchema = schema,
                catalogVersion = null,
            ).execute()
        }

        openEditorWithPreview(tenant)
        val preview = previewAfter {
            insertStencil {
                // The binding step offers the parameter, and Insert works with it left blank.
                assertThat(page.locator(".binding-row-input").first()).hasValue("")
                page.getByTestId("stencil-picker-insert").click()
            }
        }

        Assertions.assertThat(pdfText(preview)).contains("Kop voor Jan")
    }

    /**
     * A stencil in a stencil (#1546): "brief type 1" uses "header", whose text shows `params.naam`.
     * Bound through brief's own parameter, the editor shows the name the preview renders. Before, the
     * editor showed `<naam>` here while the preview had the name.
     */
    @Test
    fun `a stencil in a stencil bound through the outer stencil's parameter shows the name in editor and preview`() {
        val tenant = setUpNested("Nested Passed", briefDeclares = true, headerBinding = "params.naam", briefBindings = mapOf("naam" to "naam"))

        val preview = openEditorWithPreview(tenant) { assertThat(page.locator("epistola-canvas")).containsText("Piet") }

        Assertions.assertThat(pdfText(preview)).contains("Kop voor Piet")
    }

    /**
     * Bound straight to the template's data inside "brief type 1", which a stencil does not see, the
     * preview leaves the name empty; the editor now shows the parameter unbound instead of the name
     * it showed before, which made a binding that cannot work look as if it did (#1546).
     */
    @Test
    fun `a stencil in a stencil bound to data the outer stencil does not see shows unbound, as the preview renders it`() {
        val tenant = setUpNested("Nested Direct", briefDeclares = false, headerBinding = "naam", briefBindings = emptyMap())

        val preview = openEditorWithPreview(tenant) { assertThat(page.locator("epistola-canvas")).containsText("<naam>") }

        Assertions.assertThat(pdfText(preview)).doesNotContain("Piet")
        assertThat(page.locator("epistola-canvas")).not().containsText("Piet")
    }

    /**
     * The steps of #1544: a new stencil made from the picker, a text typed into it, **Save Stencil**.
     * The preview renders a stencil from what is stored, and saving the stencil changes nothing in the
     * template, so the preview kept the empty stencil until it was toggled or the page reloaded.
     */
    @Test
    fun `a new stencil shows in the preview once saved`() {
        val tenant = setUp("Stencil Preview New")
        openEditorWithPreview(tenant)

        page.getByTestId("palette-item-stencil").click()
        page.locator(".stencil-picker-btn.create-new").click()
        page.locator("#create-stencil-name").fill("Kop")
        page.locator(".stencil-picker-btn.create-confirm").click()
        assertThat(page.getByTestId("stencil-save")).isVisible()

        // A text in the new stencil, as dropping one from the palette into it does.
        page.evaluate(
            """() => {
                const engine = document.querySelector('epistola-editor').engine;
                const instance = Object.values(engine.doc.nodes).find((n) => n.type === 'stencil');
                const { node, slots } = engine.registry.createNode('text', {
                    content: { type: 'doc', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'Tekst in de nieuwe stencil' }] }] },
                });
                const result = engine.dispatch({ type: 'InsertNode', node, slots, targetSlotId: instance.slots[0], index: -1 });
                if (!result.ok) throw new Error(result.error);
            }""",
        )
        assertThat(page.locator("epistola-canvas")).containsText("Tekst in de nieuwe stencil")
        // Let the preview of the edit go by: it still renders the stencil as stored, empty.
        page.waitForResponse({ it.request().method() == "POST" && it.url().endsWith("/preview") }) {}

        val preview = previewAfter { page.getByTestId("stencil-save").click() }

        Assertions.assertThat(pdfText(preview)).contains("Tekst in de nieuwe stencil")
    }

    /**
     * The steps of #1545: a stencil whose parameter `naam` is required, saved without a default, so
     * the preview refuses it ("requires parameter 'naam', but it has no binding or default"). A
     * default added while editing the stencil in place lifts the refusal at once, since the check
     * reads the parameters as the editor has them; but the preview renders the stencil as stored, so
     * the default shows only once the stencil is saved. Before #1544 the preview did not fetch again
     * on that save, and kept showing the stencil without its default until it was reloaded.
     */
    @Test
    fun `a default given to a required parameter takes the preview's refusal away`() {
        val tenant = setUp("Stencil Preview Required")
        val schema = ObjectMapper().readTree("""{"type":"object","properties":{"naam":{"type":"string"}},"required":["naam"]}""")
        withMediator {
            CreateStencil(id = StencilId(StencilKey.of("kop"), testCatalog(tenant, letters)), name = "Kop", content = headerWithExpression(), parameterSchema = schema, catalogVersion = null).execute()
            UpdateVariantContent(variantId = variant(tenant), templateModel = content(instance("k", "kop", emptyMap())), catalogVersion = null).execute()
        }
        gotoAndReady("/tenants/${tenant.value}/catalogs/${testCatalog(tenant, letters).address}/templates/brief/variants/initial/editor")
        page.waitForSelector("epistola-editor")

        val refused = page.waitForResponse({ it.request().method() == "POST" && it.url().endsWith("/preview") }) {
            page.locator("epistola-toolbar").getByTitle("Show preview").click()
        }
        Assertions.assertThat(refused.status()).isNotEqualTo(200)
        Assertions.assertThat(refused.text()).contains("naam")
        assertThat(page.locator(".preview-error-message")).containsText("naam")

        page.locator(".canvas-block-header").first().click()
        page.getByTestId("stencil-start-editing").click()
        page.getByTestId("stencil-define-parameters").click()
        val panel = page.locator("stencil-parameter-definitions-panel")
        val default = panel.getByText("Default", com.microsoft.playwright.Locator.GetByTextOptions().setExact(true)).locator("xpath=..").locator("input[type=text]")
        default.fill("Jan")
        // No longer refused: the check reads the default from the editor. Rendered from the stored
        // stencil, which has no default yet.
        val defaulted = previewAfter { page.locator(".stencil-picker-btn.save").click() }
        Assertions.assertThat(pdfText(defaulted)).doesNotContain("Kop voor Jan")

        val preview = previewAfter { page.getByTestId("stencil-save").click() }

        Assertions.assertThat(pdfText(preview)).contains("Kop voor Jan")
        assertThat(page.locator(".preview-error-message")).hasCount(0)
    }

    // ── Helpers ──

    private fun setUp(name: String): TenantKey {
        val tenant = TenantKey.of(createTenant(name).id.value)
        withMediator {
            CreateCatalog(tenant, letters, "Letters").execute()
            CreateCatalog(tenant, shared, "Shared").execute()
            CreateDocumentTemplate(TemplateId(TemplateKey.of("brief"), testCatalog(tenant, letters)), "Brief", catalogVersion = null).execute()
        }
        return tenant
    }

    private fun variant(tenant: TenantKey) = VariantId(VariantKey.of("initial"), TemplateId(TemplateKey.of("brief"), testCatalog(TenantId(tenant), letters)))

    private fun createStencil(tenant: TenantKey, catalog: CatalogKey, content: TemplateDocument): StencilId {
        val id = StencilId(StencilKey.of("kop"), testCatalog(tenant, catalog))
        CreateStencil(id = id, name = "Kop", content = content, catalogVersion = null).execute()
        return id
    }

    /** Opens the editor with the preview shown, and returns its first preview; [initial] checks the editor meanwhile. */
    private fun openEditorWithPreview(tenant: TenantKey, initial: (() -> Unit)? = null): Response {
        gotoAndReady("/tenants/${tenant.value}/catalogs/${testCatalog(tenant, letters).address}/templates/brief/variants/initial/editor")
        page.waitForSelector("epistola-editor")
        initial?.invoke()
        return previewAfter { page.locator("epistola-toolbar").getByTitle("Show preview").click() }
    }

    /** A template using stencil `brief-type-1`, which uses `header` showing `params.naam`; the example's `naam` is Piet. */
    private fun setUpNested(name: String, briefDeclares: Boolean, headerBinding: String, briefBindings: Map<String, String>): TenantKey {
        val tenant = setUp(name)
        val naam = ObjectMapper().readTree("""{"type":"object","properties":{"naam":{"type":"string"}},"required":["naam"]}""")
        val template = TemplateId(TemplateKey.of("brief"), testCatalog(tenant, letters))
        withMediator {
            UpdateDataContract(
                templateId = template,
                dataModel = ObjectMapper().readValue("""{"type":"object","properties":{"naam":{"type":"string"}}}""", ObjectNode::class.java),
                dataExamples = listOf(DataExample(id = "voorbeeld", name = "Voorbeeld", data = ObjectMapper().readValue("""{"naam":"Piet"}""", ObjectNode::class.java))),
                catalogVersion = null,
            ).execute()
            CreateStencil(id = StencilId(StencilKey.of("header"), testCatalog(tenant, letters)), name = "Header", content = headerText(), parameterSchema = naam, catalogVersion = null).execute()
            CreateStencil(
                id = StencilId(StencilKey.of("brief-type-1"), testCatalog(tenant, letters)),
                name = "Brief type 1",
                content = content(instance("h", "header", mapOf("naam" to headerBinding))),
                parameterSchema = if (briefDeclares) naam else null,
                catalogVersion = null,
            ).execute()
            UpdateVariantContent(variantId = variant(tenant), templateModel = content(instance("b", "brief-type-1", briefBindings)), catalogVersion = null).execute()
        }
        return tenant
    }

    private fun instance(id: String, stencilKey: String, bindings: Map<String, String>) = Node(id = id, type = "stencil", slots = emptyList(), props = mapOf("stencilKey" to stencilKey, "parameterBindings" to bindings))

    private fun headerText() = content(
        Node(
            id = "t",
            type = "text",
            slots = emptyList(),
            props = mapOf("content" to pmDoc(mapOf("type" to "text", "text" to "Kop voor "), mapOf("type" to "expression", "attrs" to mapOf("expression" to "params.naam", "isNew" to false)))),
        ),
    )

    /** The preview the editor fetches after [action]: the debounce makes it one, after the last change. */
    private fun previewAfter(action: () -> Unit): Response {
        val response = page.waitForResponse({ it.request().method() == "POST" && it.url().endsWith("/preview") }, action)
        Assertions.assertThat(response.status()).isEqualTo(200)
        return response
    }

    /** Inserts the stencil `kop` from the palette's picker; [bind] fills its parameters when it has any. */
    private fun insertStencil(bind: (() -> Unit)? = null) {
        page.getByTestId("palette-item-stencil").click()
        page.locator("[data-testid='stencil-picker-card'][data-stencil-key='kop']").click()
        page.getByTestId("stencil-picker-insert").click()
        bind?.invoke()
        assertThat(page.getByTestId("stencil-picker")).isHidden()
    }

    private fun pdfText(response: Response): String = PdfDocument(PdfReader(ByteArrayInputStream(response.body()))).use { document ->
        (1..document.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(document.getPage(it)) }
    }

    private fun pmDoc(vararg inline: Map<String, Any>): Map<String, Any> = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to inline.toList())))

    private fun text(value: String) = Node(id = "t", type = "text", slots = emptyList(), props = mapOf("content" to pmDoc(mapOf("type" to "text", "text" to value))))

    private fun content(node: Node) = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf("root" to Node(id = "root", type = "root", slots = listOf("root-slot")), node.id to node),
        slots = mapOf("root-slot" to Slot("root-slot", "root", "children", listOf(node.id))),
        themeRef = ThemeRef.Inherit,
    )

    private fun headerWithExpression() = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf(
            "root" to Node(id = "root", type = "root", slots = listOf("root-slot")),
            "header" to Node(id = "header", type = "pageheader", slots = listOf("header-slot")),
            "t" to Node(
                id = "t",
                type = "text",
                slots = emptyList(),
                props = mapOf(
                    "content" to pmDoc(
                        mapOf("type" to "text", "text" to "Kop voor "),
                        mapOf("type" to "expression", "attrs" to mapOf("expression" to "params.naam", "isNew" to false)),
                    ),
                ),
            ),
        ),
        slots = mapOf(
            "root-slot" to Slot("root-slot", "root", "children", listOf("header")),
            "header-slot" to Slot("header-slot", "header", "children", listOf("t")),
        ),
        themeRef = ThemeRef.Inherit,
    )
}

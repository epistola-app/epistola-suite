// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.commands.CreateStencil
import app.epistola.suite.stencils.commands.UpdateStencil
import app.epistola.suite.stencils.queries.GetStencil
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariant
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.queries.variants.GetVariant
import app.epistola.suite.templates.queries.variants.GetVariantContent
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.default
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRef
import com.microsoft.playwright.Dialog
import com.microsoft.playwright.Page
import com.microsoft.playwright.Response
import com.microsoft.playwright.assertions.PlaywrightAssertions
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The editor saves against the variant's revision it opened at. When someone else saved the
 * variant since, the save is refused (412) and the editor asks: replace their version with this
 * one, or reload to see theirs.
 */
class EditorConflictUiTest : BasePlaywrightTest() {

    private fun openEditorThenChangeElsewhere(): VariantId {
        val tenantKey = TenantKey.of("test-editor-conflict-${System.nanoTime()}")
        val template = TemplateId(TemplateKey.of("invoice"), CatalogId.default(TenantId(tenantKey)))
        val variant = VariantId(VariantKey.INITIAL, template)
        withMediator {
            TestNamespaces.createTenant(tenantKey, "Editor Conflict").execute()
            CreateDocumentTemplate(template, "Invoice", catalogVersion = null).execute()
        }
        gotoAndReady("/tenants/$tenantKey/catalogs/default/templates/invoice/variants/${variant.key}/editor")
        page.waitForSelector("epistola-editor")
        // Someone else saves the variant while it is open here: its revision moves on.
        withMediator { UpdateVariant(variantId = variant, title = "Renamed elsewhere", attributes = emptyMap(), catalogVersion = null).execute() }
        return variant
    }

    private fun containers(variant: VariantId) = withMediator { GetVariantContent(variant, catalogVersion = null).query()!! }.nodes.values.count { it.type == "container" }

    /** What the editor asked; read once the request that follows the answer arrived. */
    private var asked = ""

    /** Adds a block, which saves; the save is refused and the editor asks, answered with [accept]. */
    private fun editAndAnswer(variant: VariantId, accept: Boolean) {
        page.onceDialog { dialog: Dialog ->
            asked = dialog.message()
            if (accept) dialog.accept() else dialog.dismiss()
        }
        page.waitForResponse({ it.request().method() == "PUT" && it.url().endsWith("/variants/${variant.key}/content") && it.status() == 412 }) {
            page.getByTestId("palette-item-container").click()
        }
    }

    @Test
    fun `keeping this version replaces theirs`() {
        val variant = openEditorThenChangeElsewhere()

        val overwrite: Response = page.waitForResponse({ it.request().method() == "PUT" && it.url().endsWith("/content") && it.status() == 200 }) {
            editAndAnswer(variant, accept = true)
        }

        assertThat(asked).contains("Someone else saved this variant")
        assertThat(overwrite.status()).isEqualTo(200)
        assertThat(containers(variant)).isEqualTo(1)
    }

    @Test
    fun `reloading keeps theirs and loses the edit here`() {
        val variant = openEditorThenChangeElsewhere()

        // Cancel reloads the page: the editor is fetched again.
        page.waitForResponse({ it.request().method() == "GET" && it.url().endsWith("/variants/${variant.key}/editor") }) {
            editAndAnswer(variant, accept = false)
        }
        assertThat(asked).contains("Someone else saved this variant")
        page.waitForSelector("epistola-editor")

        assertThat(containers(variant)).isZero()
        assertThat(withMediator { GetVariant(variant, catalogVersion = null).query() }!!.title).isEqualTo("Renamed elsewhere")
    }

    /**
     * A stencil edited in place is saved against the revision editing started from. Reading it again,
     * as the inspector of another instance does, is no reason to forget that (#1642): the colleague's
     * version was replaced without a question.
     */
    @Test
    fun `a stencil saved elsewhere while it is edited here asks, also after it was read again`() {
        val tenantKey = TenantKey.of("test-stencil-conflict-${System.nanoTime()}")
        val catalog = CatalogId.default(TenantId(tenantKey))
        val template = TemplateId(TemplateKey.of("invoice"), catalog)
        val stencil = StencilId(StencilKey.of("kop"), catalog)
        withMediator {
            TestNamespaces.createTenant(tenantKey, "Stencil Conflict").execute()
            CreateStencil(id = stencil, name = "Kop", content = document(container("c")), catalogVersion = null).execute()
            CreateDocumentTemplate(template, "Invoice", catalogVersion = null).execute()
            UpdateVariantContent(VariantId(VariantKey.INITIAL, template), document(instanceOfKop("a"), instanceOfKop("b")), catalogVersion = null).execute()
        }
        gotoAndReady("/tenants/$tenantKey/catalogs/default/templates/invoice/variants/${VariantKey.INITIAL}/editor")
        val instances = page.locator(".canvas-block-header", Page.LocatorOptions().setHasText("kop"))
        instances.nth(0).click()
        page.getByTestId("stencil-start-editing").click()
        PlaywrightAssertions.assertThat(page.getByTestId("stencil-save")).isVisible()

        val theirs = document(container("c"), container("d"))
        withMediator { UpdateStencil(id = stencil, content = theirs, catalogVersion = null).execute() }
        page.waitForResponse({ it.request().method() == "GET" && it.url().endsWith("/stencils/kop/content") }) {
            instances.nth(1).click()
        }
        instances.nth(0).click()
        page.onDialog { dialog: Dialog ->
            asked = dialog.message()
            dialog.dismiss()
        }
        val save = page.waitForResponse({ it.request().method() == "PUT" && it.url().endsWith("/stencils/kop/content") }) {
            page.getByTestId("stencil-save").click()
        }

        assertThat(save.status()).isEqualTo(412)
        PlaywrightAssertions.assertThat(page.getByTestId("stencil-message")).containsText("someone else saved this stencil")
        assertThat(asked).contains("Someone else saved this stencil")
        assertThat(withMediator { GetStencil(stencil, catalogVersion = null).query() }!!.content.nodes.values.count { it.type == "container" }).isEqualTo(2)
    }

    private fun container(id: String) = Node(id = id, type = "container", slots = listOf("$id-slot"))

    private fun instanceOfKop(id: String) = Node(id = id, type = "stencil", slots = emptyList(), props = mapOf("stencilKey" to "kop"))

    private fun document(vararg nodes: Node) = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf("root" to Node(id = "root", type = "root", slots = listOf("root-slot"))) + nodes.associateBy { it.id },
        slots = mapOf("root-slot" to Slot("root-slot", "root", "children", nodes.map { it.id })) +
            nodes.flatMap { node -> node.slots.map { it to Slot(it, node.id, "children", emptyList()) } },
        themeRef = ThemeRef.Inherit,
    )
}

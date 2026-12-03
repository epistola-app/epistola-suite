// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.CreateVariant
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.default
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRef
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test
import org.assertj.core.api.Assertions.assertThat as assertThatValue
import org.assertj.core.api.Assertions.within as withinValue

/**
 * The editor puts a list where the PDF does (#1509, rendering defaults V9): its text 44pt in, and in
 * centred text the markers inside the line, moving with it. Centred, the markers stayed at the left
 * while the text was centred.
 */
class EditorListMarkersUiTest : BasePlaywrightTest() {

    @Test
    fun `a left-aligned list starts its text 44pt in`() {
        gotoAndReady(setUpTemplate(textAlign = null))
        val item = page.locator(".canvas-block[data-node-id='txt'] .ProseMirror li").first()
        assertThat(item).isVisible()

        val indentPt = item.evaluate(
            """li => (li.getBoundingClientRect().left - li.closest('.ProseMirror').getBoundingClientRect().left) * 0.75""",
        ) as Number
        assertThatValue(indentPt.toDouble()).isCloseTo(44.0, withinValue(0.5))
    }

    @Test
    fun `in centred text a list's marker stays with its text`() {
        gotoAndReady(setUpTemplate(textAlign = "center"))
        val item = page.locator(".canvas-block[data-node-id='txt'] .ProseMirror li").first()
        assertThat(item).isVisible()

        val gap = item.evaluate(
            """li => {
                const text = li.querySelector('p').getBoundingClientRect();
                const editor = li.closest('.ProseMirror').getBoundingClientRect();
                const lines = li.getBoundingClientRect().height / text.height;
                return { textLeft: text.left - editor.left, markerInside: getComputedStyle(li).listStylePosition, lines };
            }""",
        ) as Map<*, *>
        assertThatValue(gap["markerInside"]).isEqualTo("inside")
        assertThatValue((gap["lines"] as Number).toDouble()).describedAs("the marker on the text's line, not one of its own").isLessThan(1.5)
        assertThatValue((gap["textLeft"] as Number).toDouble()).describedAs("the text is centred, away from the left edge").isGreaterThan(100.0)
    }

    private fun setUpTemplate(textAlign: String?): String = withMediator {
        val tenant = TestNamespaces.createTenant(TenantKey.of("ui-list-markers-${System.nanoTime()}"), "List Markers UI Test").execute()
        val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(TenantId(tenant.id)))
        val template = CreateDocumentTemplate(id = templateId, name = "Letter", catalogVersion = null).execute()
        val variantId = VariantId(TestIdHelpers.nextVariantId(), templateId)
        val variant = CreateVariant(id = variantId, title = "Default", description = null, attributes = emptyMap(), catalogVersion = null).execute()!!
        val item = { text: String -> mapOf("type" to "list_item", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to text))))) }
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(mapOf("type" to "bullet_list", "attrs" to mapOf("listStyle" to "disc"), "content" to listOf(item("First point"), item("Second point")))),
        )
        val body = TemplateDocument(
            modelVersion = 1,
            root = "root",
            nodes = mapOf(
                "root" to Node(id = "root", type = "root", slots = listOf("root-slot")),
                "txt" to Node(id = "txt", type = "text", slots = emptyList(), styles = textAlign?.let { mapOf("textAlign" to it) }, props = mapOf("content" to content)),
            ),
            slots = mapOf("root-slot" to Slot("root-slot", "root", "children", listOf("txt"))),
            themeRef = ThemeRef.Inherit,
        )
        UpdateVariantContent(variantId = variantId, templateModel = body, catalogVersion = null).execute()
        "/tenants/${tenant.id}/catalogs/default/templates/${template.id}/variants/${variant.id}/editor"
    }
}

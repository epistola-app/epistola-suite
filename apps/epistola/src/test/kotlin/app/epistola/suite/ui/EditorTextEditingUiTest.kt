// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.default
import app.epistola.suite.testing.withRequiredDataExample
import com.microsoft.playwright.Locator
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Editing text in a text block works as in any text editor: undo while typing, double and triple
 * click to select a word or a paragraph, and a list made from several selected lines.
 */
class EditorTextEditingUiTest : BasePlaywrightTest() {

    /** A fresh template open in the editor, with one text block whose text has focus. */
    private fun editorWithTextBlock(name: String): Locator {
        val tenantKey = TenantKey.of("test-editor-text-$name-${System.nanoTime()}")
        val template = withMediator {
            TestNamespaces.createTenant(tenantKey, "Text Editing Tenant").execute()
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(TenantId(tenantKey)))
            CreateDocumentTemplate(id = templateId, name = "Text Editing", catalogVersion = null).execute().withRequiredDataExample()
        }
        gotoAndReady("/tenants/$tenantKey/catalogs/default/templates/${template.id}/variants/initial/editor")
        page.waitForSelector("epistola-editor")
        page.getByTestId("palette-item-text").click()
        val text = page.locator(".ProseMirror").first()
        text.click()
        return text
    }

    /** Ctrl+Z did nothing while typing; it only worked after leaving the block, and then per block (#1508). */
    @Test
    fun `Ctrl+Z undoes typing without leaving the text block`() {
        val text = editorWithTextBlock("undo")
        page.keyboard().type("Dear customer")
        assertThat(text).hasText("Dear customer")

        page.keyboard().press("ControlOrMeta+z")

        assertThat(text).not().containsText("Dear customer")
        // The text was undone, not the block: it is still there, still being typed in.
        assertThat(page.getByTestId("canvas-block")).hasCount(1)
        assertThat(page.locator(".ProseMirror:focus")).hasCount(1)

        page.keyboard().press("ControlOrMeta+Shift+z")
        assertThat(text).hasText("Dear customer")
    }
}

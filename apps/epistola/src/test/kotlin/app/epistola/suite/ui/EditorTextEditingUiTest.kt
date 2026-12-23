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
import com.microsoft.playwright.options.KeyboardModifier
import org.junit.jupiter.api.Test
import org.assertj.core.api.Assertions.assertThat as assertThatValue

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

    /** The selection once the canvas has handled the click: it acted a frame later, so read after two. */
    private fun settledSelection(): String = page.evaluate(
        "() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(() => done(window.getSelection()?.toString() ?? ''))))",
    ) as String

    /** A click into the text collapsed the selection a frame later, undoing the browser's word and paragraph selection (#1507). */
    @Test
    fun `a double click selects a word and a triple click the paragraph`() {
        val text = editorWithTextBlock("select")
        page.keyboard().type("Dear valued customer")
        val paragraph = text.locator("p").first()

        // On the first word, away from the click that focused the text: ProseMirror counts clicks
        // close together in place and time as one series, which would make this a triple click.
        paragraph.dblclick(Locator.DblclickOptions().setPosition(4.0, 6.0))
        assertThatValue(settledSelection().trim()).isEqualTo("Dear")

        paragraph.click(Locator.ClickOptions().setClickCount(3))
        assertThatValue(settledSelection().trim()).isEqualTo("Dear valued customer")
    }

    /** A Shift+click to extend a selection was collapsed the same way. */
    @Test
    fun `a Shift+click extends the selection`() {
        val text = editorWithTextBlock("extend")
        page.keyboard().type("Dear valued customer")
        page.keyboard().press("Home")

        text.locator("p").first().click(Locator.ClickOptions().setModifiers(listOf(KeyboardModifier.SHIFT)))

        assertThatValue(settledSelection()).isNotEmpty()
    }

    /** Lines ended with Shift+Enter (or pasted from Word) are one paragraph, and became one bullet (#1522). */
    @Test
    fun `selected lines become one list item each`() {
        val text = editorWithTextBlock("list")
        page.keyboard().type("First line")
        page.keyboard().press("Shift+Enter")
        page.keyboard().type("Second line")
        page.keyboard().press("Shift+Enter")
        page.keyboard().type("Third line")
        page.keyboard().press("ControlOrMeta+a")

        page.locator(".pm-bubble-menu button[title='Bullet List']").click()

        assertThat(text.locator("ul > li")).hasCount(3)
        assertThat(text.locator("ul > li").nth(1)).hasText("Second line")
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.testCatalog
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test
import org.assertj.core.api.Assertions.assertThat as assertThatValue

/**
 * The bar's menus open above the page. A page's own sticky bar sat on the same layer as the shell's
 * bar, and coming later in the page it was drawn over the menus hanging from it: on a new template's
 * Data contract tab the account menu went under the contract's status bar (#1521).
 */
class ShellMenuLayerUiTest : BasePlaywrightTest() {

    private val letters = CatalogKey.of("letters")

    @Test
    fun `the account menu opens above the data contract's status bar`() {
        val tenantKey = TenantKey.of("test-shell-menu-layer-${System.nanoTime()}")
        withMediator {
            TestNamespaces.createTenant(tenantKey, "Shell Menu Layer Tenant").execute()
            CreateCatalog(tenantKey = tenantKey, id = letters, name = "Letters").execute()
            CreateDocumentTemplate(TemplateId(TemplateKey.of("invoice"), testCatalog(TenantId(tenantKey), letters)), "Invoice", catalogVersion = null).execute()
        }
        // Short enough that the page scrolls and the status bar sticks right under the shell's bar.
        page.setViewportSize(1280, 520)
        gotoAndReady("/tenants/$tenantKey/catalogs/letters/templates/invoice/data-contract")
        assertThat(page.locator("#contract-status-bar")).isVisible()

        page.evaluate("() => window.scrollTo(0, document.documentElement.scrollHeight)")
        page.getByTestId("ws-account").click()
        val items = page.locator(".ws-account [role='menuitem']")
        assertThat(items.first()).isVisible()

        // Each item is what the reader sees at its own centre, not the status bar drawn over it.
        val covered = items.evaluateAll(
            """items => items.flatMap(item => {
                const box = item.getBoundingClientRect();
                const top = document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2);
                return item.contains(top) ? [] : [item.textContent.trim() + ' under ' + (top?.closest('[id]')?.id ?? top?.tagName)];
            })""",
        ) as List<*>
        assertThatValue(covered).isEmpty()
    }
}

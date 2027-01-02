// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.catalog.CatalogKey
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.commands.CreateStencil
import app.epistola.suite.stencils.queries.ListStencils
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.testing.TEST_TENANT_ROLES_HEADER
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.themes.commands.CreateTheme
import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import org.junit.jupiter.api.Test
import java.util.regex.Pattern
import org.assertj.core.api.Assertions.assertThat as assertThatValue

/**
 * Reorganising catalogs in a real browser: the organise page and the single-resource dialog, their
 * script loading under the strict CSP, and what a move leaves on screen. The server's answers are
 * covered by the handler tests; this is what the reader actually sees.
 */
class CatalogOrganiseUiTest : BasePlaywrightTest() {

    private val letters = CatalogKey.of("letters")
    private val shared = CatalogKey.of("shared")

    private fun tenant(name: String): TenantKey {
        val tenant = createTenant(name).id
        withMediator {
            SaveFeatureToggle(tenant, KnownFeatures.RESOURCE_RELOCATION, enabled = true).execute()
            CreateCatalog(tenant, letters, "Letters").execute()
            CreateCatalog(tenant, shared, "Shared").execute()
        }
        return tenant
    }

    private fun stencil(tenant: TenantKey, catalog: CatalogKey, key: String, name: String) = withMediator {
        CreateStencil(StencilId(StencilKey.of(key), testCatalog(TenantId(tenant), catalog)), name, catalogVersion = null).execute()
    }

    @Test
    fun `a selection moves to the shared destination and the page says where it went`() {
        val tenant = tenant("Organise in browser")
        stencil(tenant, letters, "header", "Header")

        gotoAndReady("/tenants/$tenant/catalogs/organise")
        page.getByLabel("Select Header").check()
        page.getByTestId("organise-shared-destination").selectOption(testCatalog(TenantId(tenant), shared).address)
        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Preview")).click()
        assertThat(page.getByText("Ready to move")).isVisible()
        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Move 1 resource(s)")).click()

        assertThat(page.getByTestId("organise-applied")).containsText("Moved 1 resource to Shared")
        fun stencilKeysIn(catalog: CatalogKey) = withMediator { ListStencils(TenantId(tenant), catalog = testCatalog(TenantId(tenant), catalog), catalogVersion = null).query() }.map { it.id.value }
        assertThatValue(stencilKeysIn(shared)).containsExactly("header")
        assertThatValue(stencilKeysIn(letters)).isEmpty()
    }

    @Test
    fun `the page works after Back to it from one that was loaded anew`() {
        organiseAfterBack()
    }

    /** The page Back shows is the one the browser kept, which names the module of the version that rendered it. */
    @Test
    fun `the page works after Back to it from one that was loaded anew after an upgrade`() {
        organiseAfterBack("e.dataset.editorModuleUrl = e.dataset.editorModuleUrl.replace(/-[0-9a-f]{32}/, '-' + '0'.repeat(32))")
    }

    @Test
    fun `the page works after Back to it from one that was loaded anew after the upgrade from 2_2`() {
        organiseAfterBack("delete e.dataset.editorModuleUrl")
    }

    /** [olderVersion] makes the element `e` what an older version rendered. */
    private fun organiseAfterBack(olderVersion: String? = null) {
        val tenant = tenant("Organise after Back")
        stencil(tenant, letters, "header", "Header")
        gotoAndReady("/tenants/$tenant/catalogs/organise")
        assertThat(page.getByLabel("Select Header")).isVisible()
        olderVersion?.let { page.evaluate("() => { const e = document.querySelector('ep-catalog-organise'); $it; }") }

        val left = page.url()
        page.evaluate("() => { window.sameDocument = true; }")
        page.locator("a[href^='/tenants/$tenant']").filter(Locator.FilterOptions().setVisible(true)).first().click()
        page.waitForURL { it != left }
        page.htmxSettle()
        // A swap, not a load: only then does the browser keep the page for Back.
        assertThatValue(page.evaluate("() => window.sameDocument === true")).isEqualTo(true)
        page.reload()
        page.htmxSettle()
        page.goBack()
        page.htmxSettle()

        page.getByLabel("Select Header").check()
        page.getByTestId("organise-shared-destination").selectOption(testCatalog(TenantId(tenant), shared).address)
        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Preview")).click()
        assertThat(page.getByText("Ready to move")).isVisible()
    }

    @Test
    fun `a blocked preview says why on the row it concerns, and offers no Move`() {
        val tenant = tenant("Organise blocked in browser")
        stencil(tenant, letters, "header", "Header")
        stencil(tenant, shared, "header", "Header in shared")

        gotoAndReady("/tenants/$tenant/catalogs/organise")
        page.getByLabel("Select Header", Page.GetByLabelOptions().setExact(true)).check()
        page.getByTestId("organise-shared-destination").selectOption(testCatalog(TenantId(tenant), shared).address)
        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Preview")).click()

        assertThat(page.getByText("Blocked — nothing will be moved")).isVisible()
        assertThat(page.locator("tbody tr", Page.LocatorOptions().setHasText("Header")).first()).containsText("already a resource")
        assertThat(page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(Pattern.compile("^Move ")))).hasCount(0)
    }

    @Test
    fun `moving a template from its settings lands on the settings at its new address`() {
        val tenant = tenant("Organise template dialog")
        withMediator { CreateDocumentTemplate(TemplateId(TemplateKey.of("invoice"), testCatalog(TenantId(tenant), letters)), "Invoice", catalogVersion = null).execute() }

        gotoAndReady("/tenants/$tenant/catalogs/letters/templates/invoice/settings")
        val dialog = page.openDialogByTrigger(page.getByTestId("resource-move"), "#move-resource-dialog")
        dialog.getByTestId("organise-single-destination").selectOption(testCatalog(TenantId(tenant), shared).address)
        dialog.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Preview")).click()
        dialog.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Move").setExact(true)).click()

        assertThat(page).hasURL(Pattern.compile(".*/tenants/$tenant/catalogs/[^/]+/shared/templates/invoice/settings$"))
    }

    @Test
    fun `renaming a theme from its page asks only for the new key and lands on it`() {
        val tenant = tenant("Rename theme in browser")
        withMediator { CreateTheme(ThemeId(ThemeKey.of("house"), testCatalog(TenantId(tenant), letters)), "House", catalogVersion = null).execute() }

        gotoAndReady("/tenants/$tenant/catalogs/letters/themes/house")
        val dialog = page.openDialogByTrigger(page.getByTestId("resource-rename"), "#move-resource-dialog")
        assertThat(dialog.getByTestId("organise-single-destination")).hasCount(0)
        dialog.getByTestId("organise-single-key").fill("brand")
        dialog.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Preview")).click()
        assertThat(dialog.getByTestId("organise-everything-updated")).isVisible()
        dialog.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Rename").setExact(true)).click()

        assertThat(page).hasURL(Pattern.compile(".*/tenants/$tenant/catalogs/[^/]+/letters/themes/brand$"))
    }

    @Test
    fun `a shared catalog is created from the catalogs list and the selection moves into it`() {
        val tenant = tenant("Shared catalog in browser")
        stencil(tenant, letters, "header", "Header")

        gotoAndReady("/tenants/$tenant/catalogs")
        page.getByTestId("catalog-more-open").click()
        page.getByTestId("catalog-organise-open").click()
        page.getByTestId("organise-new-shared-name").fill("Brand")
        page.getByTestId("organise-new-shared-key").fill("brand")
        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Create").setExact(true)).click()
        page.getByLabel("Select Header").check()
        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Preview")).click()
        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Move 1 resource(s)")).click()

        assertThat(page.getByTestId("organise-applied")).containsText("Moved 1 resource to Brand")
        val brand = withMediator { ListStencils(TenantId(tenant), catalog = testCatalog(TenantId(tenant), CatalogKey.of("brand")), catalogVersion = null).query() }.map { it.id.value }
        assertThatValue(brand).containsExactly("header")
    }

    @Test
    fun `a catalog viewer can preview a move and is told who can apply it`() {
        val tenant = tenant("Organise viewer in browser")
        stencil(tenant, letters, "header", "Header")
        page.setExtraHTTPHeaders(mapOf(TEST_TENANT_ROLES_HEADER to "CONTENT_VIEWER"))

        gotoAndReady("/tenants/$tenant/catalogs/organise")
        page.getByLabel("Select Header").check()
        page.getByTestId("organise-shared-destination").selectOption(testCatalog(TenantId(tenant), shared).address)
        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Preview")).click()

        assertThat(page.getByTestId("organise-cannot-apply")).containsText("catalog management")
        assertThat(page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(Pattern.compile("^Move ")))).hasCount(0)
    }
}

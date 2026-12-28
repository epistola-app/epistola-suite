// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.catalog.protocol.CatalogThemeRef
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.themes.commands.CreateTheme
import app.epistola.suite.themes.queries.GetTheme
import app.epistola.suite.ui.BasePlaywrightTest
import app.epistola.suite.ui.htmxSettle
import app.epistola.template.model.BlockStylePreset
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test
import org.assertj.core.api.Assertions.assertThat as assertValue

class ThemeInheritanceUiTest : BasePlaywrightTest() {

    @Test
    fun `a theme is given themes to inherit from in the editor, and shows what it inherits`() {
        val tenant = createTenant("Theme Inheritance Test")
        val catalog = testCatalog(TenantId(tenant.id), CatalogKey.DEFAULT)
        val parks = ThemeId(ThemeKey.of("parks"), catalog)
        withMediator {
            CreateTheme(
                ThemeId(ThemeKey.of("house"), catalog),
                "House style",
                documentStyles = mapOf("color" to "#111111", "fontSize" to "10pt"),
                blockStylePresets = BlockStylePresets(mapOf("muted" to BlockStylePreset("Muted", mapOf("color" to "#666666")))),
                catalogVersion = null,
            ).execute()
            CreateTheme(ThemeId(ThemeKey.of("forms"), catalog), "Form styles", documentStyles = mapOf("fontSize" to "9pt"), catalogVersion = null).execute()
            CreateTheme(parks, "Parks", documentStyles = mapOf("color" to "#1f5130"), catalogVersion = null).execute()
            CreateTheme(ThemeId(ThemeKey.of("trees"), catalog), "Trees", inheritsFrom = listOf(CatalogThemeRef("parks")), catalogVersion = null).execute()
        }

        gotoAndReady("/tenants/${tenant.id}/catalogs/default/themes/parks")
        page.htmxSettle()

        val base = page.locator("[data-testid='theme-add-base']")
        // A theme that inherits from this one would come back to it, so it is not offered.
        assertThat(base.locator("option[value='/house']")).hasCount(1)
        assertThat(base.locator("option[value='/trees']")).hasCount(0)
        assertThat(base.locator("option[value='/parks']")).hasCount(0)
        assertThat(page.locator(".theme-inherited-hint")).hasCount(0)

        base.selectOption("/forms")
        base.selectOption("/house")
        val chosen = page.locator(".theme-base-name")
        assertThat(chosen).hasText(arrayOf("Form styles", "House style"))
        // What is chosen is not offered again.
        assertThat(base.locator("option[value='/house']")).hasCount(0)
        page.locator(".theme-save-btn").click()

        // The save answers with what is inherited now: the size, not the color it sets itself.
        val document = page.locator(".theme-section-document")
        assertThat(document.locator(".theme-inherited-hint")).hasText("Inherited from House style: 10pt")
        // The order decides which one wins.
        page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON, com.microsoft.playwright.Page.GetByRoleOptions().setName("Move House style up")).click()
        assertThat(chosen).hasText(arrayOf("House style", "Form styles"))
        page.locator(".theme-save-btn").click()
        assertThat(document.locator(".theme-inherited-hint")).hasText("Inherited from Form styles: 9pt")
        val muted = page.locator("[data-inherited-preset='muted']")
        assertThat(muted).containsText("House style")

        muted.locator("button").click()
        assertThat(page.locator(".theme-preset-card[data-preset-key='muted'][open]")).isVisible()
        assertThat(muted).hasCount(0)

        val stored = withMediator { GetTheme(parks, catalogVersion = null).query() }!!
        assertValue(stored.inheritsFrom.map { it.key }).containsExactly("house", "forms")
        assertValue(stored.documentStyles).isEqualTo(mapOf("color" to "#1f5130"))
    }
}

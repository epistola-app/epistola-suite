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
    fun `a theme is put on a base in the editor, and shows what it inherits`() {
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
            CreateTheme(parks, "Parks", documentStyles = mapOf("color" to "#1f5130"), catalogVersion = null).execute()
            CreateTheme(ThemeId(ThemeKey.of("trees"), catalog), "Trees", basedOn = CatalogThemeRef("parks"), catalogVersion = null).execute()
        }

        gotoAndReady("/tenants/${tenant.id}/catalogs/default/themes/parks")
        page.htmxSettle()

        val base = page.locator("[data-testid='theme-based-on']")
        // A theme based on this one would come back to it, so it is not offered.
        assertThat(base.locator("option[value='/house']")).hasCount(1)
        assertThat(base.locator("option[value='/trees']")).hasCount(0)
        assertThat(base.locator("option[value='/parks']")).hasCount(0)
        assertThat(page.locator(".theme-inherited-hint")).hasCount(0)

        base.selectOption("/house")
        page.locator(".theme-save-btn").click()

        // The save answers with what is inherited now: the size, not the color it sets itself.
        val document = page.locator(".theme-section-document")
        assertThat(document.locator(".theme-inherited-hint")).hasText("Inherited from House style: 10pt")
        val muted = page.locator("[data-inherited-preset='muted']")
        assertThat(muted).containsText("House style")

        muted.locator("button").click()
        assertThat(page.locator(".theme-preset-card[data-preset-key='muted'][open]")).isVisible()
        assertThat(muted).hasCount(0)

        val stored = withMediator { GetTheme(parks, catalogVersion = null).query() }!!
        assertValue(stored.basedOn?.key).isEqualTo("house")
        assertValue(stored.documentStyles).isEqualTo(mapOf("color" to "#1f5130"))
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.suite.tenants.Tenant
import app.epistola.suite.ui.BasePlaywrightTest
import app.epistola.suite.ui.htmxSettle
import app.epistola.suite.ui.openDialogByTrigger
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test
import java.util.regex.Pattern

class ThemeDialogUiTest : BasePlaywrightTest() {

    // A fresh tenant already owns the auto-created authored "Default" catalog, so
    // the create dialog's catalog <select> is never empty.
    private fun createTestTenant(): Tenant = createTenant("Theme Dialog Test")

    @Test
    fun `dialog is not open on initial load of the themes list`() {
        val tenant = createTestTenant()

        gotoAndReady("/tenants/${tenant.id}/catalogs/default/themes")
        page.htmxSettle()

        // On the plain list route the mount is empty, so the create dialog must
        // not be attached (guards the th:if/th:replace precedence trap).
        assertThat(page.locator("#create-theme-dialog")).hasCount(0)

        // Defensive: no modal dialog anywhere should be open on initial load.
        assertThat(page.locator("dialog[open]")).hasCount(0)
    }

    @Test
    fun `clicking the New Theme trigger opens the create dialog and pushes the new-form URL`() {
        val tenant = createTestTenant()

        // Unlike templates/environments, a fresh tenant already has subscribed
        // system themes, so the unfiltered list is never empty. Filter to the
        // (empty) authored `default` catalog so the empty-state "New Theme" trigger
        // renders in the page body — clear of the sticky nav that would otherwise
        // intercept the pointer on the top-of-page header action. Both triggers
        // issue the same hx-get into #dialog-mount, so this exercises the identical
        // open path (and the pushed /…/new URL).
        gotoAndReady("/tenants/${tenant.id}/catalogs/default/themes")
        page.htmxSettle()

        // The always-present page-header action is the canonical trigger.
        assertThat(page.locator("[data-testid='theme-create-open-action']")).isVisible()

        page.openDialogByTrigger(
            page.locator("[data-testid='theme-create-open']"),
            "#create-theme-dialog",
        )

        assertThat(page.locator("dialog[open]#create-theme-dialog")).isVisible()
        // Opening the dialog pushes the shareable /…/new URL via hx-push-url, carrying the catalog
        // the list shows, so the theme is made there.
        assertThat(page).hasURL(Pattern.compile(".*/tenants/[^/]+/catalogs/[^/]+/default/themes/new$"))
    }

    @Test
    fun `submitting the create form soft-navigates to the new theme and boots the editor`() {
        val tenant = createTestTenant()

        gotoAndReady("/tenants/${tenant.id}/catalogs/default/themes")
        page.htmxSettle()

        page.openDialogByTrigger(
            page.locator("[data-testid='theme-create-open']"),
            "#create-theme-dialog",
        )
        assertThat(page.locator("dialog[open]#create-theme-dialog")).isVisible()

        page.locator("#create-theme-dialog #name").fill("Corporate Theme")
        page.locator("#create-theme-dialog #slug").fill("corporate")
        page.locator("[data-testid='create-form-submit']").click()
        page.htmxSettle()

        // Success emits HX-Location: HTMX performs a boosted body-swap to the new
        // theme's detail page — a SOFT navigation, not a full reload. The address
        // bar lands on the created theme…
        assertThat(page).hasURL(Pattern.compile(".*/tenants/[^/]+/catalogs/[^/]+/default/themes/corporate$"))
        // …the dialog is gone with the swapped-out body…
        assertThat(page.locator("#create-theme-dialog")).hasCount(0)
        // …and the theme editor booted on htmx:load after the swap (proving the
        // editor survives the boosted navigation the soft redirect performs).
        assertThat(page.locator("#theme-editor-container[data-editor-mounted='true']")).isVisible()
        // Configuration gets the full page width; usage is available on demand
        // and is not rendered until its action is pressed.
        assertThat(page.locator(".theme-settings-panel")).isVisible()
        assertThat(page.locator("[data-testid='theme-usage-open-action']")).isVisible()
        assertThat(page.locator("#theme-usage-dialog")).hasCount(0)
        assertThat(page.locator(".theme-editor-preview-placeholder")).hasCount(0)
        assertThat(page.locator("#theme-page-margin-top")).hasCSS("min-width", "80px")

        // A new preset is named, added to the catalog's list, and opens to be styled one property at a time.
        page.locator(".theme-preset-add-btn").click()
        assertThat(page.locator("#theme-preset-new-name")).isFocused()
        page.locator("#theme-preset-new-name").fill("Sub Heading!!")
        page.keyboard().press("Enter")
        val card = page.locator(".theme-preset-card[data-preset-key='sub-heading'][open]")
        assertThat(card).isVisible()
        assertThat(card.locator("[data-property]")).hasCount(0)
        card.locator(".theme-preset-add-property").selectOption("color")
        assertThat(card.locator("[data-property]")).hasCount(1)
        assertThat(card.locator("[data-property='color']")).isVisible()

        // Removing asks first, and leaves it in the catalog's list for this theme to style again.
        page.locator(".theme-preset-remove").click()
        assertThat(card).containsText("No block uses it.")
        page.locator(".theme-preset-remove-confirm").click()
        assertThat(page.locator(".theme-preset-card")).hasCount(0)
        assertThat(page.locator(".theme-preset-row[data-preset-key='sub-heading']")).containsText("Not styled yet")

        page.openDialogByTrigger(
            page.locator("[data-testid='theme-usage-open-action']"),
            "#theme-usage-dialog",
        )

        assertThat(page.locator("dialog[open]#theme-usage-dialog")).isVisible()
        assertThat(page.locator("#theme-usage-dialog")).containsText("This theme is not in use")
    }
}

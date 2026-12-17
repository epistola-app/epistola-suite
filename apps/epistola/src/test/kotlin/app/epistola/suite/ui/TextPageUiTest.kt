// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextFields
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.tenants.Tenant
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.default
import app.epistola.suite.texts.commands.CreateText
import app.epistola.suite.texts.queries.GetText
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.assertj.core.api.Assertions
import org.junit.jupiter.api.Test

/**
 * A standard text's page in a browser (ADR 0059, docs/standard-texts.md): what lives in the page's
 * script and the editor, which no handler test sees. The wording is written; a value of the data
 * type, a blank and an expression are put in it, each with an id, and the value given a format; a
 * language is added from the choice, and saving keeps the person on the page with what they wrote,
 * stored as they see it.
 */
class TextPageUiTest : BasePlaywrightTest() {

    private fun tenantWithText(): Tenant = withMediator {
        val tenant = TestNamespaces.createTenant(TenantKey.of("test-text-${System.nanoTime()}"), "Text page UI test").execute()
        val catalog = CatalogId.default(TenantId(tenant.id))
        SaveFeatureToggle(tenant.id, KnownFeatures.STANDARD_TEXTS, enabled = true).execute()
        CreateDataType(
            DataTypeId(DataTypeKey.of("case"), catalog),
            "Case",
            schema = mapOf("type" to "object", "properties" to mapOf("applicant" to mapOf("type" to "string", "title" to "Applicant"))),
            catalogVersion = null,
        ).execute()
        CreateDataType(
            DataTypeId(DataTypeKey.of("person"), catalog),
            "Person",
            schema = mapOf("type" to "object", "properties" to mapOf("name" to mapOf("type" to "string", "title" to "Name"))),
            catalogVersion = null,
        ).execute()
        CreateText(
            id = TextId(TextKey.of("granted"), catalog),
            name = "Granted",
            alternatives = listOf(TextAlternative("en", mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph"))))),
            catalogVersion = null,
        ).execute()
        tenant
    }

    @Test
    fun `writing a text with a value, a blank and an expression, adding a language and saving keeps it on the page and stores it`() {
        val tenant = tenantWithText()
        val path = "/tenants/${tenant.id}/catalogs/default/texts/granted"
        gotoAndReady(path)

        // The formatting sits in a toolbar above the text, with a tab named as a person names the language.
        assertThat(page.locator("[data-testid='rich-text-toolbar'] [data-format-buttons] button").first()).isVisible()
        assertThat(page.locator("[role='tab']")).hasText(arrayOf("English en"))

        val wording = page.locator("epistola-rich-text-input[data-language='en'] .ProseMirror")
        wording.click()
        page.keyboard().type("We agree with you, ")

        // Choose the data in settings; insertion controls stay closed until asked for.
        assertThat(page.locator("[data-text-panel]")).isHidden()
        assertThat(page.locator(".stdtext-chip")).hasCount(0)
        page.locator("#text-settings > summary").click()
        page.locator("#text-data-type").selectOption("epistola:dataType/case")
        page.locator("[data-testid='text-insert-menu'] > summary").click()
        page.locator(".stdtext-chip[data-path='applicant']").click()
        page.locator("[data-testid='text-insert-menu'] > summary").click()
        page.locator("input[data-blank-label]").fill("Reason")
        page.locator("[data-testid='text-insert-blank']").click()
        page.locator("[data-testid='text-insert-menu'] > summary").click()
        page.locator("[data-testid='text-insert-menu'] .stdtext-advanced > summary").click()
        page.locator("input[data-expression-label]").fill("Shouted")
        page.locator("input[data-expression-text]").fill("${'$'}uppercase(applicant)")
        page.locator("[data-testid='text-insert-expression']").click()
        assertThat(wording.locator(".ep-field-chip")).hasText(arrayOf("Applicant", "Reason", "Shouted"))

        // A value selected in the text takes a format.
        wording.locator(".ep-field-chip[data-field-id='applicant']").click()
        assertThat(page.locator("[data-selected-expression]")).isHidden()
        page.locator("select[data-placeholder-format]").selectOption("uppercase")

        page.locator("[data-testid='text-add-language']").selectOption("nl")
        assertThat(page.locator("[role='tab'][aria-selected='true']")).hasText("Dutch nl")
        val dutch = page.locator("epistola-rich-text-input[data-language='nl'] .ProseMirror")
        dutch.click()
        page.keyboard().type("Wij geven u gelijk.")

        page.locator("#text-tags").fill("decision")
        assertThat(page.locator("#text-save-status")).hasText("Not saved yet")
        page.locator("[data-testid='text-save']").click()

        // Saved in place: the page is not loaded again, and what was written is still there.
        assertThat(page.locator("#text-save-status")).hasText("Saved")
        Assertions.assertThat(page.url()).endsWith("/default/texts/granted")
        assertThat(dutch).hasText("Wij geven u gelijk.")

        val stored = withMediator { GetText(TextId(TextKey.of("granted"), CatalogId.default(TenantId(tenant.id))), catalogVersion = null).query()!! }
        Assertions.assertThat(stored.alternatives.map { it.language }).containsExactly("en", "nl")
        Assertions.assertThat(stored.dataType).isEqualTo("epistola:dataType/case")
        Assertions.assertThat(stored.resource.tags).containsExactly("decision")
        Assertions.assertThat(stored.alternatives[0].content.toString()).contains("We agree with you, ")
            .contains("{id=reason, label=Reason}")
            .contains("{id=shouted, label=Shouted, expression=${'$'}uppercase(applicant)}")

        val placeholder = TextFields.placeholdersIn(stored.alternatives[0].content).single { it.id == "applicant" }
        Assertions.assertThat(placeholder.expression).isEqualTo("applicant")
        Assertions.assertThat(placeholder.label).isEqualTo("Applicant")
        Assertions.assertThat(placeholder.optional).isTrue()
        Assertions.assertThat(placeholder.format).containsEntry("type", "uppercase")

        // Opened again, it shows what was stored.
        gotoAndReady(path)
        assertThat(page.locator("[role='tab']")).hasText(arrayOf("English en", "Dutch nl"))
        assertThat(page.locator("epistola-rich-text-input[data-language='en'] .ep-field-chip")).hasText(arrayOf("Applicant", "Reason", "Shouted"))
    }

    @Test
    fun `switching the data type preserves authored expression settings`() {
        val tenant = tenantWithText()
        gotoAndReady("/tenants/${tenant.id}/catalogs/default/texts/granted")
        page.locator("#text-settings > summary").click()
        page.locator("#text-data-type").selectOption("epistola:dataType/case")
        page.locator("[data-testid='text-insert-menu'] > summary").click()
        page.locator(".stdtext-chip[data-path='applicant']").click()
        page.locator("#text-data-type").selectOption("epistola:dataType/person")
        page.locator("[data-testid='text-save']").click()
        assertThat(page.locator("#text-save-status")).hasText("Saved")
        val stored = withMediator { GetText(TextId(TextKey.of("granted"), CatalogId.default(TenantId(tenant.id))), catalogVersion = null).query()!! }
        Assertions.assertThat(stored.alternatives[0].content.toString()).contains("expression=applicant", "label=Applicant", "optional=true").doesNotContain("path=")
    }

    @Test
    fun `inserting keeps the cursor, search and Escape work, and the inspector follows selection`() {
        val tenant = tenantWithText()
        gotoAndReady("/tenants/${tenant.id}/catalogs/default/texts/granted")
        page.locator("[data-testid='text-insert-menu'] > summary").click()
        page.getByText("Choose data in Text settings", com.microsoft.playwright.Page.GetByTextOptions().setExact(true)).click()
        assertThat(page.locator("#text-data-type")).isFocused()
        page.locator("#text-data-type").selectOption("epistola:dataType/case")
        page.locator("#text-settings > summary").click()
        val wording = page.locator(".ProseMirror")
        wording.click()
        page.keyboard().type("Dear , welcome.")
        repeat(", welcome.".length) { page.keyboard().press("ArrowLeft") }
        page.locator("[data-testid='text-insert-menu'] > summary").click()
        page.locator("[data-testid='text-field-search']").fill("unavailable")
        assertThat(page.locator(".stdtext-chip")).hasCount(0)
        page.locator("[data-testid='text-field-search']").fill("applicant")
        page.locator("[data-testid='text-field-search']").press("Enter")
        assertThat(wording).hasText("Dear Applicant, welcome.")
        assertThat(page.locator("[data-testid='text-insert-menu']")).not().hasAttribute("open", "")
        wording.locator(".ep-field-chip").click()
        assertThat(page.locator("[data-text-panel]")).isVisible()
        assertThat(page.locator("[data-selected-expression]")).isHidden()
        page.locator("[data-selected-label]").fill("Full name")
        page.locator("[data-selected-label]").press("Tab")
        assertThat(wording).hasText("Dear Full name, welcome.")
        page.screenshot(com.microsoft.playwright.Page.ScreenshotOptions().setPath(java.nio.file.Paths.get("build/reports/text-ux-editor.png")).setFullPage(true))
        page.setViewportSize(740, 900)
        assertThat(page.locator("[data-selected-label]")).isVisible()
        page.screenshot(com.microsoft.playwright.Page.ScreenshotOptions().setPath(java.nio.file.Paths.get("build/reports/text-ux-editor-narrow.png")).setFullPage(true))
        page.locator("[data-testid='text-close-placeholder']").click()
        assertThat(page.locator("[data-text-panel]")).isHidden()
        page.locator("[data-testid='text-insert-menu'] > summary").click()
        page.locator("[data-testid='text-field-search']").press("Escape")
        assertThat(page.locator("[data-testid='text-insert-menu']")).not().hasAttribute("open", "")
        page.setViewportSize(1280, 900)
        page.getByText("More actions", com.microsoft.playwright.Page.GetByTextOptions().setExact(true)).click()
        assertThat(page.locator("[data-testid='resource-rename']")).isVisible()
        page.keyboard().press("Escape")
        assertThat(page.locator("[data-testid='resource-rename']")).isHidden()
        gotoAndReady("/tenants/${tenant.id}/catalogs/default/texts")
        page.locator("[data-text-menu]").click()
        assertThat(page.locator("[data-testid='resource-row-refactor']")).isVisible()
        page.keyboard().press("Escape")
        assertThat(page.locator("[data-testid='resource-row-refactor']")).isHidden()
    }

    @Test
    fun `the page says whether the text is saved, and its closed settings say its data type and tags`() {
        val tenant = tenantWithText()
        gotoAndReady("/tenants/${tenant.id}/catalogs/default/texts/granted")
        val status = page.locator("#text-save-status")
        val save = page.locator("[data-testid='text-save']")
        val summary = page.locator("#text-settings [data-settings-summary]")

        // Nothing changed yet: nothing to save.
        assertThat(status).hasText("All changes saved")
        assertThat(save).isDisabled()
        assertThat(summary).hasText("No data type")

        // The settings, closed again, follow what was chosen in them.
        page.locator("#text-settings > summary").click()
        page.locator("#text-data-type").selectOption("epistola:dataType/case")
        page.locator("#text-tags").fill("decision, hearing")
        page.locator("#text-settings > summary").click()
        assertThat(summary).containsText("Written against Case")
        assertThat(summary).containsText("Tags: decision, hearing")
        assertThat(status).hasText("Not saved yet")
        assertThat(save).isEnabled()

        // The values to insert say which data type they come from.
        page.locator("[data-testid='text-insert-menu'] > summary").click()
        assertThat(page.getByText("Data value from Case")).isVisible()
        page.keyboard().press("Escape")

        save.click()
        assertThat(status).hasText("Saved")
        assertThat(save).isDisabled()
    }
}

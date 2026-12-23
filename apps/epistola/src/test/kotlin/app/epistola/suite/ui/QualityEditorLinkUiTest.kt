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
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.quality.QualitySeverity
import app.epistola.suite.quality.QualitySourceId
import app.epistola.suite.quality.QualitySubject
import app.epistola.suite.quality.SubmittedFinding
import app.epistola.suite.quality.commands.SubmitQualityFindings
import app.epistola.suite.quality.queries.GetQualityInputKey
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.testCatalog
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The quality report leads straight to the editor. The editor is a page of its own, outside the
 * shell, so it must be entered by a full page load: a boosted swap kept the shell's head, and the
 * editor came up without its stylesheet and layout (#1513).
 */
class QualityEditorLinkUiTest : BasePlaywrightTest() {

    private val letters = CatalogKey.of("letters")

    private fun tenantWithFinding(): TenantKey {
        val tenantKey = TenantKey.of("test-quality-editor-${System.nanoTime()}")
        val variantId = VariantId(VariantKey.of("initial"), TemplateId(TemplateKey.of("invoice"), testCatalog(TenantId(tenantKey), letters)))
        withMediator {
            TestNamespaces.createTenant(tenantKey, "Quality Editor Tenant").execute()
            SaveFeatureToggle(tenantKey, KnownFeatures.QUALITY, enabled = true).execute()
            CreateCatalog(tenantKey = tenantKey, id = letters, name = "Letters").execute()
            CreateDocumentTemplate(variantId.templateId, "Invoice", catalogVersion = null).execute()
            val inputKey = requireNotNull(GetQualityInputKey(variantId, catalogVersion = null).query().inputKey)
            SubmitQualityFindings(
                QualitySourceId("example"),
                QualitySubject.of(variantId),
                inputKey,
                listOf(
                    SubmittedFinding(
                        ruleId = "example.empty-text",
                        severity = QualitySeverity.WARNING,
                        fingerprint = "fp-1",
                        message = "This text block is empty",
                        nodeIds = listOf("node-1"),
                    ),
                ),
                catalogVersion = null,
            ).execute()
        }
        return tenantKey
    }

    @Test
    fun `a finding's template opens the editor with its own styling`() {
        val tenantKey = tenantWithFinding()

        gotoAndReady("/tenants/$tenantKey/catalogs/letters/quality")
        page.getByTestId("quality-finding-template").click()

        assertEditorStyled()
    }

    @Test
    fun `a finding's Open in editor opens the editor with its own styling`() {
        val tenantKey = tenantWithFinding()

        gotoAndReady("/tenants/$tenantKey/catalogs/letters/quality")
        page.locator("[data-testid^='quality-row-'] a").first().click()
        page.getByTestId("quality-open-editor").click()

        assertEditorStyled()
    }

    /** The editor page's body class and its own stylesheet, which only a full page load brings. */
    private fun assertEditorStyled() {
        page.waitForSelector("epistola-editor")
        assertThat(page.locator("body")).hasClass("editor-page")
        assertThat(page.locator("link[rel='stylesheet'][href*='template-editor']")).hasCount(1)
        assertThat(page.locator(".editor-nav")).hasCSS("height", "48px")
    }
}

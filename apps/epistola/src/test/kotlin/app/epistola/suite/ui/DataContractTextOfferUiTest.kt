// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.default
import app.epistola.suite.texts.commands.CreateText
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import org.junit.jupiter.api.Test
import tools.jackson.databind.node.JsonNodeFactory
import org.assertj.core.api.Assertions.assertThat as assertThatValue

/**
 * The contract editor sets which standard texts a rich-text field offers as sources (ADR 0059, rule
 * 2), choosing each source's catalog from those the page hands it, and what it saves is the offer.
 */
class DataContractTextOfferUiTest : BasePlaywrightTest() {

    @Test
    fun `a field's source is chosen from the catalogs and tags at hand, and saved as the offer`() {
        val (tenant, templateId) = withMediator {
            val tenant = TestNamespaces.createTenant(TenantKey.of("contract-offer-ui-${System.nanoTime()}"), "Contract Offer UI Tenant").execute()
            val catalog = CatalogId.default(TenantId(tenant.id))
            SaveFeatureToggle(tenant.id, KnownFeatures.STANDARD_TEXTS, enabled = true).execute()
            CreateText(
                id = TextId(TextKey.of("granted"), catalog),
                name = "Granted",
                tags = listOf("decision"),
                alternatives = listOf(TextAlternative(mapOf("system.locale" to "nl"), mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph"))))),
                catalogVersion = null,
            ).execute()
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), catalog)
            CreateDocumentTemplate(id = templateId, name = "Contract Offer UI Template", catalogVersion = null).execute()
            UpdateDataContract(
                templateId = templateId,
                dataExamples = listOf(DataExample(id = "offer-example", name = "Example", data = JsonNodeFactory.instance.objectNode())),
                catalogVersion = null,
            ).execute()
            tenant to templateId
        }

        gotoAndReady("/tenants/${tenant.id}/catalogs/default/templates/${templateId.key}/data-contract?edit=true")
        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Add field to data contract")).click()
        page.locator("[data-testid=dc-field-type-select]").selectOption("richTextFields")
        page.locator("[data-testid=dc-offers-texts]").check()

        // The catalogs the page handed over: this one, and this one with every one it depends on.
        assertThat(page.locator("[data-testid=dc-offer-catalog] option[value='*']")).hasCount(1)
        assertThat(page.locator("[data-testid=dc-offer-every-text]")).isVisible()
        assertThat(page.locator("[data-testid=dc-offer-result] li[data-text=granted]")).isVisible()
        page.locator("[data-testid=dc-offer-add-tag]").selectOption("decision")
        assertThat(page.locator("[data-testid=dc-offered-tags] .dc-offer-chip")).containsText("decision")

        page.locator("#contract-save-controls .dc-save-btn").click()
        page.htmxSettle()
        assertThat(page.locator("#contract-status-bar .dc-status-success")).hasText("Saved")

        val saved = withMediator { GetDataContract(templateId, catalogVersion = null).query() }!!.dataModel!!
        val offer = saved.path("properties").properties().single().value.path("x-epistola-texts")
        assertThatValue(offer.toString()).isEqualTo("""{"sources":[{"tags":["decision"]}]}""")
    }
}

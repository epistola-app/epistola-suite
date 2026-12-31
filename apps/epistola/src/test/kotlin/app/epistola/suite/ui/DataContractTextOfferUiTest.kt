// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextDataType
import app.epistola.catalog.protocol.TextRole
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.datatypes.commands.CreateDataType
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
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.node.JsonNodeFactory
import org.assertj.core.api.Assertions.assertThat as assertThatValue

/**
 * The contract editor sets which standard texts a rich-text field offers as sources (ADR 0059, rule
 * 2), choosing each source's catalog from those the page hands it, binds the roles the texts read
 * to where they are in the data, and what it saves is the offer.
 */
class DataContractTextOfferUiTest : BasePlaywrightTest() {

    @Test
    fun `a field's source is chosen from the catalogs and tags at hand, its role bound as suggested, and saved as the offer`() {
        val (tenant, templateId) = withMediator {
            val tenant = TestNamespaces.createTenant(TenantKey.of("contract-offer-ui-${System.nanoTime()}"), "Contract Offer UI Tenant").execute()
            val catalog = CatalogId.default(TenantId(tenant.id))
            SaveFeatureToggle(tenant.id, KnownFeatures.STANDARD_TEXTS, enabled = true).execute()
            CreateDataType(
                DataTypeId(DataTypeKey.of("case"), catalog),
                "Case",
                schema = mapOf("type" to "object", "properties" to mapOf("name" to mapOf("type" to "string"))),
                catalogVersion = null,
            ).execute()
            CreateText(
                id = TextId(TextKey.of("granted"), catalog),
                name = "Granted",
                tags = listOf("decision"),
                roles = mapOf("case" to TextRole("The case", TextDataType("epistola:dataType/case"))),
                alternatives = listOf(TextAlternative(mapOf("system.locale" to "nl"), mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph"))))),
                catalogVersion = null,
            ).execute()
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), catalog)
            CreateDocumentTemplate(id = templateId, name = "Contract Offer UI Template", catalogVersion = null).execute()
            UpdateDataContract(
                templateId = templateId,
                dataModel = JsonNodeFactory.instance.objectNode().put("type", "object").also { root ->
                    root.putObject("properties").putObject("case").put("\$ref", "epistola:dataType/case")
                },
                dataExamples = listOf(DataExample(id = "offer-example", name = "Example", data = JsonNodeFactory.instance.objectNode())),
                catalogVersion = null,
            ).execute()
            tenant to templateId
        }

        gotoAndReady("/tenants/${tenant.id}/catalogs/default/templates/${templateId.key}/data-contract?edit=true")
        // The list's own button; a contract with fields also offers one beside the selected field.
        page.locator(".dc-add-field-btn").click()
        page.locator("[data-testid=dc-field-type-select]").selectOption("richTextFields")
        page.locator("[data-testid=dc-offers-texts]").check()

        // The catalogs the page handed over: this one, and this one with every one it depends on.
        assertThat(page.locator("[data-testid=dc-offer-catalog] option[value='*']")).hasCount(1)
        assertThat(page.locator("[data-testid=dc-offer-every-text]")).isVisible()
        assertThat(page.locator("[data-testid=dc-offer-result] li[data-text=granted]")).isVisible()
        page.locator("[data-testid=dc-offer-add-tag]").selectOption("decision")
        assertThat(page.locator("[data-testid=dc-offered-tags] .dc-offer-chip")).containsText("decision")

        // The text reads the case: the field binds it to the contract's case, as suggested.
        assertThat(page.locator("[data-testid=dc-offer-unfit]")).containsText("The case")
        page.locator("[data-testid=dc-offer-role-suggestion]").click()
        assertThat(page.locator("[data-testid=dc-offer-role][data-role=case]")).hasValue("case")
        assertThat(page.locator("[data-testid=dc-offer-unfit]")).hasCount(0)

        page.locator("#contract-save-controls .dc-save-btn").click()
        page.htmxSettle()
        assertThat(page.locator("#contract-status-bar .dc-status-success")).hasText("Saved")

        val saved = withMediator { GetDataContract(templateId, catalogVersion = null).query() }!!.dataModel!!
        val offer = saved.path("properties").properties().single { it.key != "case" }.value.path("x-epistola-texts")
        // Stored as JSON, whose members come back in its own order.
        assertThatValue(offer.propertyNames()).containsExactlyInAnyOrder("sources", "roles")
        assertThatValue(offer.path("sources").toString()).isEqualTo("""[{"tags":["decision"]}]""")
        assertThatValue(offer.path("roles").toString()).isEqualTo("""{"case":"case"}""")
    }
}

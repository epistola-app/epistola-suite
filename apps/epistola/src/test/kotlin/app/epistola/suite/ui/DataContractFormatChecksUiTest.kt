// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.default
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import org.assertj.core.api.Assertions.assertThat as assertThatValue

/** The contract editor's switch for whether formats are checked (contract ADR 0009 part 2). */
class DataContractFormatChecksUiTest : BasePlaywrightTest() {

    private val mapper = JsonMapper()

    @Test
    fun `the switch shows the stored setting, and turning it off is saved`() {
        // 2020-12 checks no formats on its own, so a switch that shows on was read from the template.
        val schema = mapper.readValue(
            """{"${'$'}schema": "https://json-schema.org/draft/2020-12/schema", "type": "object", "properties": {"email": {"type": "string", "format": "email"}}}""",
            ObjectNode::class.java,
        )
        val (tenant, templateId) = withMediator {
            val tenant = TestNamespaces.createTenant(TenantKey.of("contract-formats-ui-${System.nanoTime()}"), "Contract Formats UI Tenant").execute()
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(TenantId(tenant.id)))
            CreateDocumentTemplate(id = templateId, name = "Contract Formats UI Template", catalogVersion = null).execute()
            UpdateDataContract(
                templateId = templateId,
                dataModel = schema,
                dataExamples = listOf(DataExample("formats-example", "Example", mapper.valueToTree(mapOf("email" to "ada@example.nl")))),
                checkFormats = true,
                catalogVersion = null,
            ).execute()
            tenant to templateId
        }
        val editor = "/tenants/${tenant.id}/catalogs/default/templates/${templateId.key}/data-contract?edit=true"

        gotoAndReady(editor)
        val toggle = page.locator("[data-testid='check-formats']")
        assertThat(toggle).isChecked()

        page.locator(".dc-format-checks .ep-toggle").click()
        assertThat(toggle).not().isChecked()
        val saveButton = page.locator("#contract-save-controls .dc-save-btn")
        assertThat(saveButton).isEnabled()
        saveButton.click()
        page.htmxSettle()
        assertThat(page.locator("#contract-status-bar .dc-status-success")).hasText("Saved")

        assertThatValue(withMediator { GetDataContract(templateId, catalogVersion = null).query() }!!.checkFormats).isFalse()
        gotoAndReady(editor)
        assertThat(page.locator("[data-testid='check-formats']")).not().isChecked()
    }
}

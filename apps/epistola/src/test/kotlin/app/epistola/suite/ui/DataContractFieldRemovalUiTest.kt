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
import app.epistola.suite.testing.releaseNext
import com.microsoft.playwright.Locator
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import org.junit.jupiter.api.Test
import tools.jackson.databind.node.JsonNodeFactory
import org.assertj.core.api.Assertions.assertThat as assertThatValue

/**
 * A field removed from the data contract takes its example values with it. They stayed, out of
 * sight of the example editor, which shows only the contract's fields (#1519).
 */
class DataContractFieldRemovalUiTest : BasePlaywrightTest() {

    @Test
    fun `a removed field's example value is gone after saving`() {
        val nodes = JsonNodeFactory.instance
        val (tenantKey, templateId) = withMediator {
            val tenant = TestNamespaces.createTenant(TenantKey.of("contract-field-removal-${System.nanoTime()}"), "Contract Field Removal Tenant").execute()
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(TenantId(tenant.id)))
            CreateDocumentTemplate(id = templateId, name = "Letter", catalogVersion = null).execute()
            UpdateDataContract(
                templateId = templateId,
                dataModel = nodes.objectNode().put("type", "object").also { schema ->
                    schema.putObject("properties").apply {
                        putObject("name").put("type", "string")
                        putObject("note").put("type", "string")
                    }
                },
                dataExamples = listOf(
                    DataExample(id = "example-1", name = "Example", data = nodes.objectNode().put("name", "Jan").put("note", "Call first")),
                ),
                catalogVersion = null,
            ).execute()
            mediator.releaseNext(templateId.catalogId)
            tenant.id to templateId
        }

        gotoAndReady("/tenants/$tenantKey/catalogs/default/templates/${templateId.key}/data-contract?edit=true")
        page.locator("[data-field-id='field:note']").click()
        page.locator(".dc-detail-delete-btn").click()
        page.locator("#contract-save-controls .dc-save-btn").click()
        // Removing a field the release has is a breaking change, so the save asks to confirm it first.
        page.locator("dialog.dc-dialog").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Save Anyway")).click()
        assertThat(page.locator("#contract-status-bar .dc-status-success")).hasText("Saved")

        val saved = withMediator { GetDataContract(templateId, catalogVersion = null).query() }!!
        val example = saved.dataExamples.single().data
        assertThatValue(example.has("note")).describedAs("example still holds %s", example).isFalse()
        assertThatValue(example.get("name").asString()).isEqualTo("Jan")
    }
}

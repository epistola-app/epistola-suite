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
 * The contract editor warns about a breaking change by the server's rule, measured against the last
 * release as the release's number is: here a field that stops accepting null, which the editor knew
 * nothing about. Saved, the change still breaks what the release accepts, so the warning stays.
 */
class DataContractBreakingChangesUiTest : BasePlaywrightTest() {

    @Test
    fun `a field that no longer accepts null is a breaking change, named as the server names it`() {
        val nodes = JsonNodeFactory.instance
        val (tenantKey, templateId) = withMediator {
            val tenant = TestNamespaces.createTenant(TenantKey.of("contract-breaking-${System.nanoTime()}"), "Contract Breaking Tenant").execute()
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(TenantId(tenant.id)))
            CreateDocumentTemplate(id = templateId, name = "Letter", catalogVersion = null).execute()
            UpdateDataContract(
                templateId = templateId,
                dataModel = nodes.objectNode().put("type", "object").also { schema ->
                    schema.putObject("properties").putObject("note").putArray("type").add("string").add("null")
                },
                dataExamples = listOf(DataExample(id = "example-1", name = "Example", data = nodes.objectNode().put("note", "Call first"))),
                catalogVersion = null,
            ).execute()
            mediator.releaseNext(templateId.catalogId)
            tenant.id to templateId
        }

        gotoAndReady("/tenants/$tenantKey/catalogs/default/templates/${templateId.key}/data-contract?edit=true")
        page.locator("[data-field-id='field:note']").click()
        page.locator("[data-testid='dc-nullable-checkbox']").uncheck()

        val banner = page.locator(".dc-breaking-changes-banner")
        assertThat(banner).containsText("compared with release 1.0.0")
        assertThat(banner).containsText("\"note\" no longer accepts null")
        page.locator("#contract-save-controls .dc-save-btn").click()
        val dialog = page.locator("dialog.dc-dialog")
        assertThat(dialog.locator(".dc-breaking-change-constraint_narrowed")).containsText("\"note\" no longer accepts null")
        dialog.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Save Anyway")).click()
        assertThat(page.locator("#contract-status-bar .dc-status-success")).hasText("Saved")
        assertThat(banner).containsText("\"note\" no longer accepts null")

        val saved = withMediator { GetDataContract(templateId, catalogVersion = null).query() }!!
        assertThatValue(saved.dataModel!!["properties"]["note"]["type"].asString()).isEqualTo("string")
    }
}

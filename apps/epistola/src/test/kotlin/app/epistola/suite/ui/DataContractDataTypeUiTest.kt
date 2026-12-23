// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.default
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode

/**
 * The contract editor follows a data type the contract names (ADR 0061 section 5), with the contract
 * module's resolver in the page: the field shows the data type by name, its fields read-only with a
 * link, and an example is checked against them.
 */
class DataContractDataTypeUiTest : BasePlaywrightTest() {

    private val json = JsonMapper.builder().build()

    @Test
    fun `a field of a data type shows its fields and checks the examples against them`() {
        val (tenant, template) = withMediator {
            val tenant = TestNamespaces.createTenant(TenantKey.of("contract-data-type-ui-${System.nanoTime()}"), "Contract Data Type UI").execute()
            val catalog = CatalogId.default(TenantId(tenant.id))
            CreateDataType(
                DataTypeId(DataTypeKey.of("address"), catalog),
                "Address",
                schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string", "maxLength" to 10)), "required" to listOf("city")),
                catalogVersion = null,
            ).execute()
            val template = CreateDocumentTemplate(
                id = TemplateId(TestIdHelpers.nextTemplateId(), catalog),
                name = "Letter",
                catalogVersion = null,
                dataModel = json.readTree("""{"type":"object","properties":{"to":{"${'$'}ref":"epistola:dataType/address"}}}""") as ObjectNode,
                dataExamples = listOf(DataExample(id = "one", name = "One", data = json.readTree("""{"to":{"city":"Utrecht"}}""") as ObjectNode)),
            ).execute()
            tenant to template
        }

        gotoAndReady("/tenants/${tenant.id}/catalogs/default/templates/${template.id}/data-contract?edit=true")

        val row = page.locator("[data-field-id='field:to']")
        assertThat(row.locator(".dc-field-type-badge")).hasText("Address")
        row.click()
        val fields = page.getByTestId("dc-data-type-fields")
        assertThat(fields.locator("code")).hasText("city")
        assertThat(fields.locator("a")).hasAttribute("href", java.util.regex.Pattern.compile(".*/default/data-types/address$"))

        // The example's city, too long for the data type, is refused in the page.
        // The data type's fields are a group in the example form, opened to edit.
        page.locator(".dc-examples-section summary.dc-tree-group-header").first().click()
        val city = page.locator("#dc-field-to-city")
        assertThat(page.locator(".dc-examples-section")).not().containsText("at most 10 characters")
        city.fill("Utrecht centrum noord")
        city.press("Tab")
        assertThat(page.locator(".dc-examples-section")).containsText("at most 10 characters")
    }

    @Test
    fun `a value taken from a data type example is shown by name, detached and saved as the example's own`() {
        val (tenant, template) = withMediator {
            val tenant = TestNamespaces.createTenant(TenantKey.of("contract-data-type-example-ui-${System.nanoTime()}"), "Contract Data Type Example UI").execute()
            val catalog = CatalogId.default(TenantId(tenant.id))
            CreateDataType(
                DataTypeId(DataTypeKey.of("address"), catalog),
                "Address",
                schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string")), "required" to listOf("city")),
                dataExamples = listOf(app.epistola.catalog.protocol.DataTypeExampleEntry("utrecht", "Utrecht", mapOf("city" to "Utrecht"))),
                catalogVersion = null,
            ).execute()
            val template = CreateDocumentTemplate(
                id = TemplateId(TestIdHelpers.nextTemplateId(), catalog),
                name = "Letter",
                catalogVersion = null,
                dataModel = json.readTree("""{"type":"object","properties":{"to":{"${'$'}ref":"epistola:dataType/address"}}}""") as ObjectNode,
                dataExamples = listOf(DataExample(id = "one", name = "One", data = json.readTree("""{"to":{"${'$'}epistolaExample":"epistola:dataType/address#utrecht"}}""") as ObjectNode)),
            ).execute()
            tenant to template
        }

        gotoAndReady("/tenants/${tenant.id}/catalogs/default/templates/${template.id}/data-contract?edit=true")

        assertThat(page.getByTestId("dc-example-taken-select").locator("option:checked")).hasText("Utrecht · example of Address")
        page.getByTestId("dc-example-detach").click()
        val saveButton = page.locator("#contract-save-controls .dc-save-btn")
        assertThat(saveButton).isEnabled()
        saveButton.click()
        assertThat(page.locator("#contract-status-bar .dc-status-success")).hasText("Saved")

        val stored = withMediator { app.epistola.suite.templates.contracts.queries.GetDataContract(template.id.let { TemplateId(it, CatalogId.default(TenantId(tenant.id))) }, catalogVersion = null).query() }!!
        org.assertj.core.api.Assertions.assertThat(stored.dataExamples.single().data.toString()).isEqualTo("""{"to":{"city":"Utrecht"}}""")
    }

    @Test
    fun `a contract based on a data type is chosen, saved as an allOf beside its own fields, and takes a whole example`() {
        val (tenant, template) = withMediator {
            val tenant = TestNamespaces.createTenant(TenantKey.of("contract-based-on-ui-${System.nanoTime()}"), "Contract Based On UI").execute()
            val catalog = CatalogId.default(TenantId(tenant.id))
            CreateDataType(
                DataTypeId(DataTypeKey.of("address"), catalog),
                "Address",
                schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string")), "required" to listOf("city")),
                dataExamples = listOf(app.epistola.catalog.protocol.DataTypeExampleEntry("utrecht", "Utrecht", mapOf("city" to "Utrecht"))),
                catalogVersion = null,
            ).execute()
            val template = CreateDocumentTemplate(
                id = TemplateId(TestIdHelpers.nextTemplateId(), catalog),
                name = "Letter",
                catalogVersion = null,
                dataModel = json.readTree("""{"${'$'}schema":"http://json-schema.org/draft-07/schema#","type":"object","properties":{"reference":{"type":"string"}}}""") as ObjectNode,
                dataExamples = listOf(DataExample(id = "one", name = "One", data = json.readTree("""{"reference":"A-1"}""") as ObjectNode)),
            ).execute()
            tenant to template
        }

        gotoAndReady("/tenants/${tenant.id}/catalogs/default/templates/${template.id}/data-contract?edit=true")

        page.getByTestId("dc-based-on-select").selectOption("epistola:dataType/address")
        assertThat(page.getByTestId("dc-based-on").getByTestId("dc-data-type-fields").locator("code")).hasText("city")
        // The example has no city, which the data type requires.
        assertThat(page.locator(".dc-examples-section")).containsText("city")
        page.getByTestId("dc-example-take-select").selectOption("epistola:dataType/address#utrecht")
        assertThat(page.getByTestId("dc-example-taken-select").locator("option:checked")).hasText("Utrecht · example of Address")

        val saveButton = page.locator("#contract-save-controls .dc-save-btn")
        assertThat(saveButton).isEnabled()
        saveButton.click()
        assertThat(page.locator("#contract-status-bar .dc-status-success")).hasText("Saved")

        val stored = withMediator { app.epistola.suite.templates.contracts.queries.GetDataContract(TemplateId(template.id, CatalogId.default(TenantId(tenant.id))), catalogVersion = null).query() }!!
        org.assertj.core.api.Assertions.assertThat(stored.dataModel!!.path("allOf").toString()).isEqualTo("""[{"${'$'}ref":"epistola:dataType/address"}]""")
        // Based on a data type, the contract is written in 2020-12 (contract ADR 0009 part 2).
        org.assertj.core.api.Assertions.assertThat(stored.dataModel!!.path("${'$'}schema").asString()).isEqualTo("https://json-schema.org/draft/2020-12/schema")
        org.assertj.core.api.Assertions.assertThat(stored.dataExamples.single().data.toString()).isEqualTo("""{"${'$'}epistolaExample":"epistola:dataType/address#utrecht"}""")
    }
}

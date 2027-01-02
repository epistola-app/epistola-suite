// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.queries.GetDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.default
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A data type's page mounts the schema editor with a data type's rules (contract ADR 0009): it saves
 * the schema and examples through the page's own route, and lets the last example go, which a
 * template's data contract does not.
 */
class DataTypeSchemaEditorUiTest : BasePlaywrightTest() {

    @Test
    fun `the schema editor saves a data type's example and deletes its last one`() {
        val id = withMediator {
            val tenant = TestNamespaces.createTenant(TenantKey.of("data-type-editor-ui-${System.nanoTime()}"), "Data Type Editor UI").execute()
            val id = DataTypeId(DataTypeKey.of("address"), CatalogId.default(TenantId(tenant.id)))
            CreateDataType(
                id,
                "Address",
                schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string"))),
                dataExamples = listOf(DataTypeExampleEntry("utrecht", "Utrecht", mapOf("city" to "Utrecht"))),
                catalogVersion = null,
            ).execute()
            id
        }

        gotoAndReady("/tenants/${id.tenantKey.value}/catalogs/default/data-types/address")

        val saveButton = page.locator("#data-type-save-controls .dc-save-btn")
        assertThat(saveButton).isDisabled()
        val exampleName = page.locator("#example-name-input")
        exampleName.fill("Utrecht centre")
        exampleName.press("Tab")
        assertThat(saveButton).isEnabled()
        saveButton.click()
        assertThat(page.locator("#data-type-save-controls .dc-status-success")).hasText("Saved")
        org.assertj.core.api.Assertions.assertThat(withMediator { GetDataType(id, catalogVersion = null).query() }!!.dataExamples.map { it.key to it.name })
            .containsExactly("utrecht" to "Utrecht centre")

        // The last example: a data type needs none, so it can go, and the save that removes it keeps the schema.
        page.locator(".dc-example-delete-btn").click()
        assertThat(page.locator(".dc-empty-state")).containsText("No examples yet")
        val stored = withMediator { GetDataType(id, catalogVersion = null).query() }!!
        org.assertj.core.api.Assertions.assertThat(stored.dataExamples).isEmpty()
        org.assertj.core.api.Assertions.assertThat((stored.schema["properties"] as Map<*, *>).keys).containsExactly("city")
    }

    /**
     * A tab left open while the server is upgraded gets pages naming the module at its new address.
     * Running it there would define the same elements again, which the browser refuses, so the tab
     * goes on with the one it has.
     */
    @Test
    fun `a page that names the module at another address still mounts the editor in a tab that has it`() {
        val id = withMediator {
            val tenant = TestNamespaces.createTenant(TenantKey.of("data-type-upgrade-ui-${System.nanoTime()}"), "Data Type Upgrade UI").execute()
            val id = DataTypeId(DataTypeKey.of("address"), CatalogId.default(TenantId(tenant.id)))
            CreateDataType(id, "Address", schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string"))), catalogVersion = null).execute()
            id
        }
        gotoAndReady("/tenants/${id.tenantKey.value}/catalogs/default/data-types/address")
        assertThat(page.locator("#data-type-editor [data-field-id='field:city']")).isVisible()

        page.evaluate(
            """() => {
                const mounted = document.getElementById('data-type-editor');
                const swapped = mounted.cloneNode(false);
                delete swapped.dataset.editorMounted;
                swapped.dataset.editorModuleUrl = swapped.dataset.editorModuleUrl.replace(/-[0-9a-f]{32}/, '');
                mounted.replaceWith(swapped);
                htmx.trigger(swapped, 'htmx:load', { elt: swapped });
            }""",
        )

        assertThat(page.locator("#data-type-editor [data-field-id='field:city']")).isVisible()
    }

    @Test
    fun `the editor works after Back to its page`() {
        editorAfterBack(renderedByAnOlderVersion = false, loadedAnew = false)
    }

    @Test
    fun `the editor works after Back to its page from one that was loaded anew`() {
        editorAfterBack(renderedByAnOlderVersion = false)
    }

    /** The page Back shows is the one the browser kept, which names the module of the version that rendered it. */
    @Test
    fun `the editor works after Back to its page from one that was loaded anew after an upgrade`() {
        editorAfterBack(renderedByAnOlderVersion = true)
    }

    @Test
    fun `staying on a page with unsaved changes keeps its address, and leaving it goes to the page asked for`() {
        val address = dataType("address")
        withMediator { CreateDataType(DataTypeId(DataTypeKey.of("person"), address.catalogId), "Person", schema = SCHEMA, dataExamples = EXAMPLES, catalogVersion = null).execute() }
        gotoAndReady("/tenants/${address.tenantKey.value}/catalogs/default/data-types/address")
        val addressPage = page.url()
        page.locator("main a[href^='/tenants/${address.tenantKey.value}/']").filter(com.microsoft.playwright.Locator.FilterOptions().setVisible(true)).first().click()
        page.waitForURL { it != addressPage }
        page.htmxSettle()
        page.locator("a[href$='/data-types/person']").first().click()
        page.waitForURL("**/data-types/person")
        val personPage = page.url()
        page.locator("#example-name-input").fill("Someone")
        page.locator("#example-name-input").press("Tab")

        val answers = ArrayDeque(listOf(false, true))
        page.onDialog { if (answers.removeFirst()) it.accept() else it.dismiss() }
        page.evaluate("() => history.go(-2)")
        page.waitForCondition { answers.size == 1 }
        assertThat(page.locator("#example-name-input")).hasValue("Someone")
        assertThat(page).hasURL(personPage)

        page.evaluate("url => { location.href = url }", addressPage)
        assertThat(page).hasURL(addressPage)
        assertThat(page.locator("#example-name-input")).hasValue("Utrecht")
    }

    private fun dataType(key: String): DataTypeId = withMediator {
        val tenant = TestNamespaces.createTenant(TenantKey.of("data-type-back-ui-${System.nanoTime()}"), "Data Type Back UI").execute()
        val id = DataTypeId(DataTypeKey.of(key), CatalogId.default(TenantId(tenant.id)))
        CreateDataType(id, "Address", schema = SCHEMA, dataExamples = EXAMPLES, catalogVersion = null).execute()
        id
    }

    private fun editorAfterBack(renderedByAnOlderVersion: Boolean, loadedAnew: Boolean = true) {
        val id = dataType("address")
        gotoAndReady("/tenants/${id.tenantKey.value}/catalogs/default/data-types/address")
        assertThat(page.locator("#example-name-input")).isVisible()
        if (renderedByAnOlderVersion) {
            page.evaluate("() => { const e = document.getElementById('data-type-editor'); e.dataset.editorModuleUrl = e.dataset.editorModuleUrl.replace(/-[0-9a-f]{32}/, '-' + '0'.repeat(32)); }")
        }

        val left = page.url()
        page.locator("main a[href^='/tenants/${id.tenantKey.value}/']").filter(com.microsoft.playwright.Locator.FilterOptions().setVisible(true)).first().click()
        page.waitForURL { it != left }
        page.htmxSettle()
        if (loadedAnew) page.reload()
        page.htmxSettle()
        page.goBack()
        page.htmxSettle()

        val exampleName = page.locator("#example-name-input")
        exampleName.fill("Utrecht centre")
        exampleName.press("Tab")
        assertThat(page.locator("#data-type-save-controls .dc-save-btn")).isEnabled()
    }

    @Test
    fun `a data type whose root is a string is edited as its value and saved as a string schema`() {
        val id = withMediator {
            val tenant = TestNamespaces.createTenant(TenantKey.of("data-type-value-ui-${System.nanoTime()}"), "Data Type Value UI").execute()
            val id = DataTypeId(DataTypeKey.of("postcode"), CatalogId.default(TenantId(tenant.id)))
            CreateDataType(
                id,
                "Postcode",
                schema = mapOf("type" to "string"),
                dataExamples = listOf(DataTypeExampleEntry("utrecht", "Utrecht", "3511 AB")),
                catalogVersion = null,
            ).execute()
            id
        }

        gotoAndReady("/tenants/${id.tenantKey.value}/catalogs/default/data-types/postcode")

        assertThat(page.getByTestId("dc-root-type-select")).hasValue("string")
        assertThat(page.locator(".dc-add-field-btn")).hasCount(0)
        val pattern = page.getByTestId("dc-pattern-input")
        pattern.fill("^[1-9][0-9]{3} ?[A-Z]{2}$")
        pattern.press("Tab")
        page.locator("#data-type-save-controls .dc-save-btn").click()
        assertThat(page.locator("#data-type-save-controls .dc-status-success")).hasText("Saved")

        val stored = withMediator { GetDataType(id, catalogVersion = null).query() }!!
        org.assertj.core.api.Assertions.assertThat(stored.schema).isEqualTo(mapOf("type" to "string", "pattern" to "^[1-9][0-9]{3} ?[A-Z]{2}$"))
        org.assertj.core.api.Assertions.assertThat(stored.dataExamples.single().data).isEqualTo("3511 AB")
    }

    private companion object {
        val SCHEMA = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string")))
        val EXAMPLES = listOf(DataTypeExampleEntry("utrecht", "Utrecht", mapOf("city" to "Utrecht")))
    }
}

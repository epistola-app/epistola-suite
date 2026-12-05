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
}

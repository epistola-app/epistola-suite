// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.declares
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.texts.queries.ListTextDataTypes
import app.epistola.suite.texts.queries.TextDataType
import app.epistola.suite.texts.queries.TextPlaceholderField
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The data types a text may be written against (ADR 0059): the catalog's own and its declared
 * catalogs', each with the simple fields outside any list a placeholder may name.
 */
class ListTextDataTypesTest : IntegrationTestBase() {
    private val letters = CatalogKey.of("letters")
    private val shared = CatalogKey.of("shared")

    @Test
    fun `its own data types and its declared catalogs' are listed, with the fields a placeholder may name`() {
        withMediator { listed() }
    }

    private fun listed() {
        val tenant = createTenant("text-data-types").id
        CreateCatalog(tenant, letters, "Letters").execute()
        CreateCatalog(tenant, shared, "Shared").execute()
        CreateDataType(
            DataTypeId(DataTypeKey.of("person"), testCatalog(tenant, shared)),
            "Person",
            schema = mapOf("type" to "object", "properties" to mapOf("name" to mapOf("type" to "string", "title" to "Name"))),
            catalogVersion = null,
        ).execute()
        mediator.releaseNext(testCatalog(tenant, shared))
        declares(testCatalog(tenant, letters), testCatalog(tenant, shared))
        CreateDataType(
            DataTypeId(DataTypeKey.of("case"), testCatalog(tenant, letters)),
            "Case",
            schema = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "applicant" to mapOf("\$ref" to "epistola:dataType/shared/person"),
                    "reference" to mapOf("type" to "string"),
                    "earlier" to mapOf("type" to "array", "items" to mapOf("type" to "object", "properties" to mapOf("date" to mapOf("type" to "string")))),
                ),
            ),
            catalogVersion = null,
        ).execute()

        val listed = ListTextDataTypes(testCatalog(tenant, letters), catalogVersion = null).query().filter { it.alias == null || it.alias == "shared" }

        assertThat(listed).containsExactly(
            TextDataType("epistola:dataType/case", "Case", null, listOf(TextPlaceholderField("applicant.name", "Name", type = "string"), TextPlaceholderField("reference", "reference", type = "string"))),
            TextDataType("epistola:dataType/shared/person", "Person", "shared", listOf(TextPlaceholderField("name", "Name", type = "string"))),
        )
    }
}

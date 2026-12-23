// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.graph.CatalogResourceType
import app.epistola.suite.catalog.relocation.MoveCatalogResources
import app.epistola.suite.catalog.relocation.PreviewCatalogResourceMove
import app.epistola.suite.catalog.relocation.movedTo
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.queries.GetDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.testAddress
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Moving a data type (ADR 0042) re-points every reference to it: in schemas, in examples, and its own. */
class DataTypeRelocationTest : IntegrationTestBase() {
    private val letters = CatalogKey.of("letters")
    private val shared = CatalogKey.of("shared")

    @Test
    fun `a data type moved and renamed is named at its new address by what includes it, its examples' references too`() {
        val tenant = createTenant("datatype-relocation").id
        val address = DataTypeId(DataTypeKey.of("address"), testCatalog(tenant, letters))
        val party = DataTypeId(DataTypeKey.of("party"), testCatalog(tenant, letters))
        val schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string")), "required" to listOf("city"))
        withMediator {
            listOf(letters, shared).forEach { CreateCatalog(tenant, it, it.value).execute() }
            CreateDataType(
                address,
                "Address",
                schema = schema,
                dataExamples = listOf(
                    DataTypeExampleEntry("utrecht", "Utrecht", mapOf("city" to "Utrecht")),
                    DataTypeExampleEntry("again", "Again", mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht")),
                ),
                catalogVersion = null,
            ).execute()
            CreateDataType(
                party,
                "Party",
                schema = mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/address", "title" to "Where"))),
                dataExamples = listOf(DataTypeExampleEntry("someone", "Someone", mapOf("address" to mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht")))),
                catalogVersion = null,
            ).execute()
        }

        val relocation = testAddress(tenant, CatalogResourceType.DATA_TYPE, letters.value, "address").movedTo(shared, "postal-address")
        val preview = withMediator { PreviewCatalogResourceMove(tenant, listOf(relocation), catalogVersion = null).query() }
        assertThat(preview.blockers).isEmpty()
        withMediator { MoveCatalogResources(tenant, listOf(relocation), preview.planFingerprint, catalogVersion = null).execute() }

        withMediator {
            val includer = GetDataType(party, catalogVersion = null).query()!!
            assertThat(includer.schema).isEqualTo(mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/shared/postal-address", "title" to "Where"))))
            assertThat(includer.dataExamples.single().data).isEqualTo(mapOf("address" to mapOf("\$epistolaExample" to "epistola:dataType/shared/postal-address#utrecht")))

            val moved = GetDataType(DataTypeId(DataTypeKey.of("postal-address"), testCatalog(tenant, shared)), catalogVersion = null).query()!!
            assertThat(moved.schema).isEqualTo(schema)
            assertThat(moved.dataExamples.last().data).`as`("its own example, named in its new catalog").isEqualTo(mapOf("\$epistolaExample" to "epistola:dataType/postal-address#utrecht"))
            assertThat(GetDataType(address, catalogVersion = null).query()).isNull()
        }
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeclareCatalogDependency
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.queries.GetReachableDataTypes
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * What a catalog version reaches for the schema editor to resolve in (ADR 0061 section 5): its own
 * data types, and through each declaration the version it pins, transitively, with where each alias
 * leads.
 */
class DataTypeReachTest : IntegrationTestBase() {
    private val letters = CatalogKey.of("letters")
    private val shared = CatalogKey.of("shared")
    private val common = CatalogKey.of("common")

    @Test
    fun `a draft reaches its own data types and, through its declarations, theirs`() {
        val tenant = createTenant("datatype-reach").id
        withMediator {
            listOf(letters, shared, common).forEach { CreateCatalog(tenant, it, it.value).execute() }
            CreateDataType(DataTypeId(DataTypeKey.of("salutation"), testCatalog(tenant, letters)), "Salutation", schema = mapOf("type" to "string"), catalogVersion = null).execute()
            CreateDataType(DataTypeId(DataTypeKey.of("postcode"), testCatalog(tenant, common)), "Postcode", schema = mapOf("type" to "string"), catalogVersion = null).execute()
            DeclareCatalogDependency(testCatalog(tenant, shared), testCatalog(tenant, common), catalogVersion = null).execute()
            CreateDataType(DataTypeId(DataTypeKey.of("address"), testCatalog(tenant, shared)), "Address", schema = mapOf("type" to "object", "properties" to mapOf("postcode" to mapOf("\$ref" to "epistola:dataType/common/postcode"))), catalogVersion = null).execute()
            DeclareCatalogDependency(testCatalog(tenant, letters), testCatalog(tenant, shared), catalogVersion = null).execute()
        }

        val reach = withMediator { GetReachableDataTypes(testCatalog(tenant, letters), catalogVersion = null).query() }

        val root = reach.catalogs.getValue(reach.root)
        assertThat(root.identity.key).isEqualTo("letters")
        assertThat(root.dataTypes.map { it.key }).containsExactly("salutation")
        val sharedVersion = root.dependencies.getValue("shared")!!
        val sharedCatalog = reach.catalogs.getValue(sharedVersion)
        assertThat(sharedCatalog.catalogId).isEqualTo(testCatalog(tenant, shared))
        assertThat(sharedCatalog.dataTypes.map { it.key }).containsExactly("address")
        val commonCatalog = reach.catalogs.getValue(sharedCatalog.dependencies.getValue("common")!!)
        assertThat(commonCatalog.dataTypes.map { it.key }).containsExactly("postcode")
        // Each version is listed once, however many paths reach it.
        assertThat(reach.catalogs.values.map { it.catalogId }).doesNotHaveDuplicates()
    }
}

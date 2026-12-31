// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.dependencies.BorrowedResource
import app.epistola.suite.catalog.dependencies.UseCompatibility
import app.epistola.suite.catalog.releases.AssessDraftNumber
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withoutSystemCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * The number a draft is released as when a data type changed (contract ADR 0002, ADR 0061): judged on
 * the data type itself, as a template's contract is, since other catalogs include it and take values
 * from its examples. A narrowed schema or a removed example needs a major, a widened schema or an
 * added example a minor; an example's data is illustration, so changing it is a fix.
 */
class DataTypeReleaseNumberTest : IntegrationTestBase() {
    @Autowired private lateinit var compatibility: UseCompatibility

    private val shared = CatalogKey.of("shared")

    private val address = mapOf(
        "type" to "object",
        "properties" to mapOf("city" to mapOf("type" to "string"), "street" to mapOf("type" to "string")),
    )
    private val utrecht = DataTypeExampleEntry("utrecht", "Utrecht", mapOf("city" to "Utrecht"))

    private fun id(tenant: TenantKey) = DataTypeId(DataTypeKey.of("address"), testCatalog(tenant, shared))

    /** `shared` with data type `address` (optional city and street, example Utrecht), released as 1.0.0. */
    private fun released(name: String): TenantKey = withMediator {
        val tenant = createTenant(name).id
        CreateCatalog(tenant, shared, "Shared").execute()
        withoutSystemCatalog(testCatalog(tenant, shared))
        CreateDataType(id(tenant), "Address", schema = address, dataExamples = listOf(utrecht), catalogVersion = null).execute()
        mediator.releaseNext(testCatalog(tenant, shared))
        tenant
    }

    private fun change(tenant: TenantKey, schema: Map<String, Any?> = address, examples: List<DataTypeExampleEntry> = listOf(utrecht)) = withMediator {
        UpdateDataType(id(tenant), "Address", schema = schema, dataExamples = examples, catalogVersion = null).execute()
    }

    private fun assess(tenant: TenantKey) = withMediator { AssessDraftNumber(testCatalog(tenant, shared)).query()!! }

    @Test
    fun `a narrowed data type is breaking`() {
        val tenant = released("data-type-narrowed")
        change(tenant, schema = address + ("required" to listOf("city")))

        assertThat(assess(tenant).reasons).containsExactly("dataType 'address': schema: \"city\" is now required")
        assertThat(assess(tenant).suggested).isEqualTo("2.0.0")
    }

    @Test
    fun `a data type that accepts more is an addition`() {
        val tenant = released("data-type-widened")
        change(tenant, schema = address + ("properties" to mapOf("city" to mapOf("type" to listOf("string", "null")), "street" to mapOf("type" to "string"))))

        assertThat(assess(tenant).suggested).isEqualTo("1.1.0")
    }

    @Test
    fun `a removed example is breaking, an added one an addition`() {
        val removed = released("data-type-example-removed")
        change(removed, examples = emptyList())
        assertThat(assess(removed).reasons).containsExactly("dataType 'address': example 'utrecht' removed")
        assertThat(assess(removed).suggested).isEqualTo("2.0.0")

        val added = released("data-type-example-added")
        change(added, examples = listOf(utrecht, DataTypeExampleEntry("delft", "Delft", mapOf("city" to "Delft"))))
        assertThat(assess(added).suggested).isEqualTo("1.1.0")
    }

    @Test
    fun `an example whose data changed is a fix`() {
        val tenant = released("data-type-example-changed")
        change(tenant, examples = listOf(DataTypeExampleEntry("utrecht", "Utrecht", mapOf("street" to "Domplein"))))

        assertThat(assess(tenant).reasons).isEmpty()
        assertThat(assess(tenant).suggested).isEqualTo("1.0.1")
    }

    @Test
    fun `a data type changed only in its name is a fix`() {
        val tenant = released("data-type-renamed")
        withMediator { UpdateDataType(id(tenant), "Postal address", schema = address, dataExamples = listOf(utrecht), catalogVersion = null).execute() }

        assertThat(assess(tenant).suggested).isEqualTo("1.0.1")
    }

    private fun include(ref: String) = mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/$ref")))

    @Test
    fun `a data type whose included data type is narrowed is breaking too, for whoever uses only that one`() {
        val tenant = released("data-type-nested")
        withMediator {
            CreateDataType(DataTypeId(DataTypeKey.of("person"), testCatalog(tenant, shared)), "Person", schema = include("address"), catalogVersion = null).execute()
            assertThat(mediator.releaseNext(testCatalog(tenant, shared))).isEqualTo("1.1.0")
        }
        change(tenant, schema = address + ("required" to listOf("city")))

        val reasons = assess(tenant).reasons
        assertThat(reasons.map { it.substringBefore(':') }).containsExactlyInAnyOrder("dataType 'address'", "dataType 'person'")
        assertThat(reasons.single { "'person'" in it }).contains("is now required").contains("(through data type 'address')")

        withMediator { mediator.releaseNext(testCatalog(tenant, shared)) }
        val broken = withMediator { compatibility.breaks(testCatalog(tenant, shared), "1.1.0", "2.0.0", listOf(BorrowedResource("dataType", "person", null))) }
        assertThat(broken.map { it.key }).containsExactly("person")
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.releases.AssessDraftNumber
import app.epistola.suite.catalog.releases.ChangeKind
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.MarkVariantReady
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withoutSystemCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * A template's data contract that includes a data type is judged as it resolves (ADR 0061 section 7,
 * contract ADR 0009 part 6): a change to the data type reaches the template, named as the cause, and
 * writing the data type's fields out by hand changes nothing the template accepts.
 */
class ContractChangeJudgmentTest : IntegrationTestBase() {
    @Autowired private lateinit var mapper: ObjectMapper

    private val letters = CatalogKey.of("letters")

    private val address = mapOf(
        "type" to "object",
        "properties" to mapOf("city" to mapOf("type" to "string"), "street" to mapOf("type" to "string")),
    )

    private fun json(value: Any): ObjectNode = mapper.valueToTree(value)

    private fun contract(to: Map<String, Any?>) = json(mapOf("type" to "object", "properties" to mapOf("to" to to)))

    private class Released(val catalog: CatalogId, val template: TemplateId, val dataType: DataTypeId, val revision: Long)

    /** `letters` with data type `address` and template `letter`, whose contract's `to` is an address, released as 1.0.0. */
    private fun released(name: String): Released = withMediator {
        val tenant = createTenant(name).id
        CreateCatalog(tenant, letters, "Letters").execute()
        val catalog = testCatalog(tenant, letters)
        withoutSystemCatalog(catalog)
        val dataType = DataTypeId(DataTypeKey.of("address"), catalog)
        val created = CreateDataType(dataType, "Address", schema = address, catalogVersion = null).execute()
        val template = TemplateId(TemplateKey.of("letter"), catalog)
        CreateDocumentTemplate(
            template,
            "Letter",
            catalogVersion = null,
            dataModel = contract(mapOf("\$ref" to "epistola:dataType/address")),
            dataExamples = listOf(DataExample(id = "first", name = "First", data = json(mapOf("to" to mapOf("city" to "Utrecht", "street" to "Neude 1"))))),
        ).execute()
        MarkVariantReady(VariantId(VariantKey.INITIAL, template), catalogVersion = null).execute()
        mediator.releaseNext(catalog)
        Released(catalog, template, dataType, created.revision)
    }

    private fun changeDataType(released: Released, schema: Map<String, Any?>) = withMediator {
        UpdateDataType(released.dataType, "Address", schema = schema, catalogVersion = null, expectedRevision = released.revision).execute()
    }

    private fun assess(released: Released) = withMediator { AssessDraftNumber(released.catalog).query()!! }

    @Test
    fun `a narrowed data type breaks the template whose contract includes it, naming the data type`() {
        val released = released("contract-judged-narrowed")

        changeDataType(released, address + ("required" to listOf("street")))

        // Before, only the data type was judged: the template stored the same contract.
        assertThat(assess(released).reasons).anySatisfy {
            assertThat(it).startsWith("template 'letter'").contains("data contract").contains("(through data type 'address')")
        }
        assertThat(assess(released).needs).isEqualTo(ChangeKind.BREAKING)
    }

    @Test
    fun `a data type that accepts more makes the template including it accept more`() {
        val released = released("contract-judged-widened")

        changeDataType(released, address + ("properties" to (address["properties"] as Map<*, *>) + ("postcode" to mapOf("type" to "string"))))

        val assessment = assess(released)
        assertThat(assessment.reasons).contains("template 'letter': its data contract accepts more input (through data type 'address')")
        assertThat(assessment.needs).isEqualTo(ChangeKind.ADDITIVE)
    }

    @Test
    fun `writing a data type's fields out by hand changes nothing the template accepts`() {
        val released = released("contract-judged-written-out")

        withMediator { UpdateDataContract(released.template, dataModel = contract(address), catalogVersion = null).execute() }

        // Before, the stored contract changed from a reference to fields, which read as a new contract.
        assertThat(assess(released).reasons).noneSatisfy { assertThat(it).startsWith("template 'letter'") }
    }
}

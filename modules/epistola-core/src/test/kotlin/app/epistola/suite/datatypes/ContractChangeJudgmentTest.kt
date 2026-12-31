// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.releases.AssessDraftNumber
import app.epistola.suite.catalog.releases.ChangeKind
import app.epistola.suite.catalog.releases.ContentVersion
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
import app.epistola.suite.templates.contracts.queries.CheckDataContractChange
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withoutSystemCatalog
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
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

    @Autowired private lateinit var jdbi: Jdbi

    @Autowired private lateinit var contracts: DataContractResolver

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

    private val email = mapOf("type" to "string", "format" to "email")

    /** [released], its contract's `to` being [to] and released as such: 2.0.0, or what the change needs. */
    private fun releasedWith(name: String, to: Map<String, Any?>): Released {
        val released = released(name)
        withMediator {
            CreateDataType(DataTypeId(DataTypeKey.of("email"), released.catalog), "Email", schema = email, catalogVersion = null).execute()
            UpdateDataContract(released.template, dataModel = contract(to), dataExamples = listOf(DataExample(id = "first", name = "First", data = json(emptyMap<String, Any>()))), catalogVersion = null).execute()
            MarkVariantReady(VariantId(VariantKey.INITIAL, released.template), catalogVersion = null).execute()
            mediator.releaseNext(released.catalog)
        }
        return released
    }

    private fun templateReasons(released: Released) = assess(released).reasons.filter { it.startsWith("template 'letter'") }

    @Test
    fun `an unchecked format moved into a data type is checked from then on, which is breaking`() {
        val released = releasedWith("contract-judged-format-moved", email)

        withMediator { UpdateDataContract(released.template, dataModel = contract(mapOf("\$ref" to "epistola:dataType/email")), catalogVersion = null).execute() }

        assertThat(templateReasons(released)).containsExactly("template 'letter': its data contract's formats are checked now, which rejects values that do not match them")
        assertThat(assess(released).needs).isEqualTo(ChangeKind.BREAKING)
    }

    @Test
    fun `a format written out of a data type is no longer checked, which accepts more`() {
        val released = releasedWith("contract-judged-format-written-out", mapOf("\$ref" to "epistola:dataType/email"))

        withMediator { UpdateDataContract(released.template, dataModel = contract(email), catalogVersion = null).execute() }

        assertThat(templateReasons(released)).containsExactly("template 'letter': its data contract's formats are no longer checked, so values need not match them")
    }

    @Test
    fun `a new optional field with a format checks nothing a caller sent before`() {
        val released = releasedWith("contract-judged-format-new-field", mapOf("type" to "string"))

        withMediator {
            val fields = mapOf("to" to mapOf("type" to "string"), "email" to mapOf("\$ref" to "epistola:dataType/email"))
            UpdateDataContract(released.template, dataModel = json(mapOf("type" to "object", "properties" to fields)), catalogVersion = null).execute()
        }

        assertThat(templateReasons(released)).containsExactly("template 'letter': its data contract accepts more input")
    }

    private fun check(released: Released, contract: ObjectNode) = withMediator { CheckDataContractChange(released.template, contract).query() }

    @Test
    fun `the contract editor's check says what the release counts, data types resolved`() {
        val released = released("contract-check-resolved")

        // The data type's fields written out, and back: nothing changes for a caller.
        assertThat(check(released, contract(address)).breakingChanges).isEmpty()

        // The same contract, its data type narrowed: the release counts it, already there before a save.
        changeDataType(released, address + ("required" to listOf("street")))
        val narrowed = check(released, contract(mapOf("\$ref" to "epistola:dataType/address")))
        assertThat(narrowed.breakingChanges.map { it.description }).containsExactly("\"street\" is now required")
        assertThat(narrowed.added).isEmpty()
        assertThat(templateReasons(released)).singleElement().asString().contains("\"street\" is now required")
    }

    @Test
    fun `the contract editor's check says that a data type checks a format that was not`() {
        val released = releasedWith("contract-check-format-moved", email)

        assertThat(check(released, contract(mapOf("\$ref" to "epistola:dataType/email"))).breakingChanges.map { it.description })
            .containsExactly("its data contract's formats are checked now, which rejects values that do not match them")
    }

    @Test
    fun `a narrowed data type breaks the template that includes it as one of several options, or by the name of a field`() {
        val address = mapOf("\$ref" to "epistola:dataType/address")
        val uses = mapOf(
            "any-of" to mapOf("anyOf" to listOf(address, mapOf("type" to "null"))),
            "one-of" to mapOf("oneOf" to listOf(address, mapOf("type" to "null"))),
            "pattern" to mapOf("type" to "object", "patternProperties" to mapOf("^to-" to address)),
        )
        val unreported = uses.filter { (name, use) ->
            val released = releasedWith("contract-judged-in-$name", use)
            changeDataType(released, this.address + ("required" to listOf("street")))
            templateReasons(released).none { "data contract" in it }
        }

        assertThat(unreported.keys).isEmpty()
    }

    @Test
    fun `a contract that grows out of proportion is not built to be compared`() {
        val levels = 16
        fun twice(level: Int) = mapOf("type" to "object", "properties" to listOf("left", "right").associateWith { mapOf("\$ref" to "#/\$defs/level$level") })
        val doubling = mapOf(
            "type" to "object",
            "properties" to mapOf("root" to mapOf("\$ref" to "#/\$defs/level0")),
            "\$defs" to (0 until levels).associate { "level$it" to twice(it + 1) } + ("level$levels" to mapOf("\$ref" to "epistola:dataType/address")),
        )
        val released = released("contract-judged-doubling")

        val fields = jdbi.withHandle<Map<String, Any?>?, Exception> { contracts.fieldsOf(it, ContentVersion.next(it, released.catalog), doubling) }

        fun size(value: Any?): Int = 1 + when (value) {
            is Map<*, *> -> value.values.sumOf(::size)
            is List<*> -> value.sumOf(::size)
            else -> 0
        }
        assertThat(size(fields)).isLessThan(20_000)
    }
}

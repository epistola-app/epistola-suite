// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.queries.GetCatalogResourceChanges
import app.epistola.suite.common.PageRequest
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.MarkDataTypeReady
import app.epistola.suite.datatypes.queries.DataTypeUsage
import app.epistola.suite.datatypes.queries.GetDataTypeUsagePage
import app.epistola.suite.datatypes.queries.ListDataTypesPage
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.commands.CreateStencil
import app.epistola.suite.stencils.stencilDocument
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.contracts.queries.BundleDataContract
import app.epistola.suite.templates.contracts.queries.BundledDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * What the REST data type operations read and write (contract ADR 0009): the data types of a version
 * a page at a time, what includes one and whether that use narrows it, the ready mark, and a
 * template's contract bundled into one schema.
 */
class DataTypeApiQueriesTest : IntegrationTestBase() {
    @Autowired private lateinit var mapper: ObjectMapper

    private val letters = CatalogKey.of("letters")

    private val address = mapOf(
        "type" to "object",
        "properties" to mapOf("street" to mapOf("type" to "string"), "city" to mapOf("type" to "string")),
    )
    private val utrecht = DataTypeExampleEntry("utrecht", "Utrecht", mapOf("street" to "Neude 1", "city" to "Utrecht"))

    private fun tenant(name: String): TenantKey {
        val tenant = createTenant(name).id
        withMediator { CreateCatalog(tenant, letters, letters.value).execute() }
        return tenant
    }

    private fun json(value: Any): ObjectNode = mapper.valueToTree(value)

    private fun id(tenant: TenantKey, key: String) = DataTypeId(DataTypeKey.of(key), testCatalog(tenant, letters))

    private fun dataType(tenant: TenantKey, key: String, name: String, schema: Map<String, Any?> = address, tags: List<String> = emptyList(), description: String? = null) = withMediator {
        CreateDataType(id(tenant, key), name, description = description, tags = tags, schema = schema, dataExamples = listOf(utrecht).takeIf { schema == address }.orEmpty(), catalogVersion = null).execute()
    }

    private fun template(tenant: TenantKey, key: String, name: String, contract: Map<String, Any?>?, example: Map<String, Any?>? = null) = withMediator {
        CreateDocumentTemplate(
            TemplateId(TemplateKey.of(key), testCatalog(tenant, letters)),
            name,
            catalogVersion = null,
            dataModel = contract?.let(::json),
            dataExamples = example?.let { listOf(DataExample(id = "first", name = "First", data = json(it))) },
        ).execute()
    }

    private fun page(tenant: TenantKey, limit: Int, offset: Int, search: String? = null, tag: String? = null) = withMediator {
        ListDataTypesPage(testCatalog(tenant, letters), catalogVersion = null, searchTerm = search, tag = tag, page = PageRequest(limit, offset)).query()
    }

    private fun usage(tenant: TenantKey, key: String, limit: Int = 50, offset: Int = 0) = withMediator {
        GetDataTypeUsagePage(id(tenant, key), catalogVersion = null, page = PageRequest(limit, offset)).query()
    }

    @Test
    fun `the data types of a version are read a page at a time by name, searched and filtered by tag`() {
        val tenant = tenant("datatype-pages")
        dataType(tenant, "person", "Person", tags = listOf("party"))
        dataType(tenant, "address", "Address", tags = listOf("party"), description = "Where letters go")
        dataType(tenant, "money", "Money", schema = mapOf("type" to "number"))

        val first = page(tenant, limit = 2, offset = 0)
        assertThat(first.items.map { it.key.value }).containsExactly("address", "money")
        assertThat(first.total).isEqualTo(3)
        assertThat(page(tenant, limit = 2, offset = 2).items.map { it.key.value }).containsExactly("person")
        val past = page(tenant, limit = 2, offset = 10)
        assertThat(past.items).isEmpty()
        assertThat(past.total).isEqualTo(3)

        assertThat(page(tenant, 50, 0, search = "PERS").items.map { it.key.value }).containsExactly("person")
        assertThat(page(tenant, 50, 0, search = "letters go").items.map { it.key.value }).containsExactly("address")
        val party = page(tenant, 50, 0, tag = "party")
        assertThat(party.items.map { it.key.value }).containsExactly("address", "person")
        assertThat(party.total).isEqualTo(2)
    }

    @Test
    fun `usage lists what includes a data type by type and name, and says which use narrows it`() {
        val tenant = tenant("datatype-usage")
        dataType(tenant, "address", "Address")
        dataType(tenant, "person", "Person", schema = mapOf("type" to "object", "properties" to mapOf("home" to mapOf("\$ref" to "epistola:dataType/address"))))
        // A rule beside the reference narrows the data type there.
        template(
            tenant,
            "letter",
            "Letter",
            mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address", "required" to listOf("city")))),
            mapOf("to" to mapOf("street" to "Neude 1", "city" to "Utrecht")),
        )
        // A use through an example alone has no reference in a schema, and narrows nothing.
        template(
            tenant,
            "memo",
            "Memo",
            mapOf("type" to "object", "properties" to mapOf("to" to mapOf("type" to "object"))),
            mapOf("to" to mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht")),
        )
        // A stencil parameter declares its type, beside the reference: a sibling.
        dataType(tenant, "postcode", "Postcode", schema = mapOf("type" to "string", "pattern" to "^[0-9]{4} ?[A-Z]{2}$"))
        withMediator {
            CreateStencil(
                StencilId(StencilKey.of("stamp"), testCatalog(tenant, letters)),
                "Stamp",
                content = stencilDocument {
                    text("stamp-text", "Stamp")
                    build("stamp-text")
                },
                parameterSchema = json(mapOf("type" to "object", "properties" to mapOf("code" to mapOf("\$ref" to "epistola:dataType/postcode", "type" to "string")))),
                catalogVersion = null,
            ).execute()
        }

        val all = usage(tenant, "address")
        assertThat(all.items).containsExactly(
            DataTypeUsage("dataType", "person", "Person", narrowed = false),
            DataTypeUsage("template", "letter", "Letter", narrowed = true),
            DataTypeUsage("template", "memo", "Memo", narrowed = false),
        )
        assertThat(all.total).isEqualTo(3)
        val second = usage(tenant, "address", limit = 2, offset = 1)
        assertThat(second.items.map { it.resourceKey }).containsExactly("letter", "memo")
        assertThat(second.total).isEqualTo(3)
        assertThat(usage(tenant, "postcode").items).containsExactly(DataTypeUsage("stencil", "stamp", "Stamp", narrowed = true))
        assertThat(usage(tenant, "person").items).isEmpty()
    }

    @Test
    fun `marking a data type ready marks its change ready, and a data type that is not there is refused`() {
        val tenant = tenant("datatype-ready")
        dataType(tenant, "address", "Address")
        fun change() = withMediator { GetCatalogResourceChanges(testCatalog(tenant, letters), catalogVersion = null).query().resources.single { it.type == "dataType" && it.slug == "address" } }
        assertThat(change().ready).isFalse()

        withMediator { MarkDataTypeReady(id(tenant, "address"), catalogVersion = null).execute() }

        assertThat(change().ready).isTrue()
        assertThrows<DataTypeNotFoundException> { withMediator { MarkDataTypeReady(id(tenant, "missing"), catalogVersion = null).execute() } }
    }

    @Test
    fun `a template's contract is bundled with its data types in defs, one without a contract accepts anything`() {
        val tenant = tenant("datatype-bundle")
        dataType(tenant, "address", "Address")
        template(tenant, "letter", "Letter", mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address"))), mapOf("to" to mapOf("city" to "Utrecht")))
        template(tenant, "blank", "Blank", contract = null)
        fun bundle(key: String) = withMediator { BundleDataContract(TemplateId(TemplateKey.of(key), testCatalog(tenant, letters)), catalogVersion = null).query() }

        val letter = bundle("letter") as BundledDataContract.Bundled
        assertThat(letter.schema.at("/properties/to/\$ref").asString()).isEqualTo("#/\$defs/address")
        assertThat(mapper.convertValue(letter.schema.get("\$defs").get("address"), Map::class.java)).isEqualTo(address)
        assertThat(bundle("blank")).isEqualTo(BundledDataContract.Bundled(mapper.createObjectNode()))
        assertThat(bundle("missing")).isNull()
    }
}

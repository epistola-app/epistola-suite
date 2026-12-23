// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeclareCatalogDependency
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.generation.GenerationService
import app.epistola.suite.generation.release.ReleaseRef
import app.epistola.suite.generation.release.ReleaseRenderSource
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.commands.CreateStencil
import app.epistola.suite.stencils.stencilDocument
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.ImportTemplateInput
import app.epistola.suite.templates.commands.ImportTemplates
import app.epistola.suite.templates.commands.ImportVariantInput
import app.epistola.suite.templates.commands.variants.MarkVariantReady
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.contracts.queries.AnalyzeSchemaCompatibility
import app.epistola.suite.templates.contracts.queries.GetDataContractFields
import app.epistola.suite.templates.contracts.queries.ResolveDataContract
import app.epistola.suite.templates.contracts.queries.ResolveDataExamples
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.model.Node
import app.epistola.suite.templates.model.Slot
import app.epistola.suite.templates.model.TemplateDocument
import app.epistola.suite.templates.model.ThemeRef
import app.epistola.suite.templates.queries.GetEditorContext
import app.epistola.suite.templates.validation.DataModelValidationException
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * A template's data contract that includes data types (contract ADR 0009, ADR 0061): saved, its
 * examples and data judged, and its defaults filled, as the data types it resolves to say, in the
 * version that holds it.
 */
class DataTypeContractsTest : IntegrationTestBase() {
    @Autowired private lateinit var generation: GenerationService

    @Autowired private lateinit var validator: JsonSchemaValidator

    @Autowired private lateinit var renderSource: ReleaseRenderSource

    @Autowired private lateinit var mapper: ObjectMapper

    private val letters = CatalogKey.of("letters")
    private val shared = CatalogKey.of("shared")

    private val address = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "street" to mapOf("type" to "string"),
            "city" to mapOf("type" to "string"),
            "country" to mapOf("type" to "string", "default" to "NL"),
        ),
        "required" to listOf("city"),
    )

    private fun tenant(name: String): TenantKey {
        val tenant = createTenant(name).id
        withMediator { listOf(letters, shared).forEach { CreateCatalog(tenant, it, it.value).execute() } }
        return tenant
    }

    private fun json(value: Any): ObjectNode = mapper.valueToTree(value)

    private val utrecht = DataTypeExampleEntry("utrecht", "Utrecht", mapOf("street" to "Neude 1", "city" to "Utrecht"))

    private fun dataType(tenant: TenantKey, catalog: CatalogKey, schema: Map<String, Any?> = address) = withMediator {
        CreateDataType(DataTypeId(DataTypeKey.of("address"), testCatalog(tenant, catalog)), "Address", schema = schema, dataExamples = listOf(utrecht), catalogVersion = null).execute()
    }

    private fun template(catalog: CatalogId, contract: Map<String, Any?>, example: Map<String, Any?>) = withMediator {
        CreateDocumentTemplate(
            TemplateId(TemplateKey.of("letter"), catalog),
            "Letter",
            catalogVersion = null,
            dataModel = json(contract),
            dataExamples = listOf(DataExample(id = "first", name = "First", data = json(example))),
        ).execute()
    }

    private fun previewAccepts(catalog: CatalogId, data: Map<String, Any?>) = withMediator { generation.validatePreviewData(catalog, TemplateKey.of("letter"), data).valid }

    @Test
    fun `a contract based on a data type as the editor writes it judges the data type's fields and its own, formats too`() {
        val tenant = tenant("datatype-contract-based-on")
        val catalog = testCatalog(tenant, letters)
        dataType(tenant, letters, address + mapOf("properties" to (address["properties"] as Map<*, *>) + mapOf("email" to mapOf("type" to "string", "format" to "email"))))
        // 2020-12, the version the editor writes once a data type is involved, with formats checked there.
        val based = mapOf(
            "\$schema" to "https://json-schema.org/draft/2020-12/schema",
            "allOf" to listOf(mapOf("\$ref" to "epistola:dataType/address")),
            "type" to "object",
            "properties" to mapOf("reference" to mapOf("type" to "string"), "sent" to mapOf("type" to "string", "format" to "date")),
            "required" to listOf("reference"),
        )

        assertThrows<DataModelValidationException>("an example without the contract's own required field") {
            template(catalog, based, mapOf("city" to "Utrecht"))
        }
        assertThrows<DataModelValidationException>("an example without the data type's required field") {
            template(catalog, based, mapOf("reference" to "A-1"))
        }
        template(catalog, based, mapOf("city" to "Utrecht", "reference" to "A-1"))

        val good = mapOf("city" to "Utrecht", "reference" to "A-1")
        assertThat(previewAccepts(catalog, good)).isTrue()
        assertThat(previewAccepts(catalog, good + ("email" to "nope"))).`as`("a format in the data type").isFalse()
        assertThat(previewAccepts(catalog, good + ("sent" to "yesterday"))).`as`("a format of the contract's own").isFalse()
        val fields = withMediator { GetDataContractFields(TemplateId(TemplateKey.of("letter"), catalog), catalogVersion = null).query()!!.fields!! }
        assertThat(fields.node.get("properties").propertyNames()).contains("street", "city", "email", "reference", "sent")
    }

    @Test
    fun `fields beside a root data type reference are judged, since a contract including a data type is 2020-12`() {
        val tenant = tenant("datatype-contract-siblings")
        val catalog = testCatalog(tenant, letters)
        dataType(tenant, letters)
        val based = mapOf(
            "\$ref" to "epistola:dataType/address",
            "properties" to mapOf("reference" to mapOf("type" to "string")),
            "required" to listOf("reference"),
        )

        // In draft 7 the sibling keywords would be ignored, so that dialect is refused here.
        assertThrows<DataModelValidationException>("the contract's own required field is judged") {
            template(catalog, based, mapOf("city" to "Utrecht"))
        }
        template(catalog, based, mapOf("city" to "Utrecht", "reference" to "A-1"))
        assertThat(previewAccepts(catalog, mapOf("city" to "Utrecht"))).isFalse()
    }

    @Test
    fun `a contract that is one data type is saved, its examples and data judged and its defaults filled by the data type`() {
        val tenant = tenant("datatype-contract-root")
        val catalog = testCatalog(tenant, letters)
        dataType(tenant, letters)

        val refused = assertThrows<DataModelValidationException>("an example the data type refuses") {
            template(catalog, mapOf("\$ref" to "epistola:dataType/address"), mapOf("street" to "Neude 1"))
        }
        assertThat(refused.validationErrors.values.flatten()).isNotEmpty()

        // Before data types, a root of only a reference was refused as not requiring an object.
        template(catalog, mapOf("\$ref" to "epistola:dataType/address"), mapOf("city" to "Utrecht"))

        assertThat(previewAccepts(catalog, mapOf("city" to "Utrecht"))).isTrue()
        assertThat(previewAccepts(catalog, mapOf("street" to "Neude 1"))).`as`("the data type requires a city").isFalse()

        val unsaved = withMediator {
            AnalyzeSchemaCompatibility(
                TemplateId(TemplateKey.of("letter"), catalog),
                json(mapOf("\$ref" to "epistola:dataType/address")),
                listOf(DataExample(id = "bare", name = "Bare", data = json(mapOf("street" to "Neude 1")))),
                catalogVersion = null,
            ).query()
        }
        assertThat(unsaved.compatible).`as`("an unsaved contract is judged as it resolves").isFalse()

        val fields = withMediator { GetDataContractFields(TemplateId(TemplateKey.of("letter"), catalog), catalogVersion = null).query()!!.fields!! }
        assertThat(fields.node.get("properties").propertyNames()).`as`("the data type's fields are the contract's").contains("street", "city", "country")

        val contract = withMediator { ResolveDataContract(TemplateId(TemplateKey.of("letter"), catalog), catalogVersion = null).query()!!.contract!! }
        assertThat(validator.applyDefaults(contract.fields, json(mapOf("city" to "Utrecht"))).get("country").asString())
            .`as`("a default of the data type is filled in").isEqualTo("NL")
    }

    @Test
    fun `a template example takes a value from a data type's example, and one naming no example is refused`() {
        val tenant = tenant("datatype-contract-examples")
        val catalog = testCatalog(tenant, letters)
        dataType(tenant, letters)
        val contract = mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address")), "required" to listOf("to"))

        val refused = assertThrows<DataModelValidationException> {
            template(catalog, contract, mapOf("to" to mapOf("\$epistolaExample" to "epistola:dataType/address#nowhere")))
        }
        assertThat(refused.validationErrors.values.flatten().map { it.path }).contains("/to")

        // Before examples resolved, the reference itself was judged as data, and has no city.
        template(catalog, contract, mapOf("to" to mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht")))
        val examples = withMediator { ResolveDataContract(TemplateId(TemplateKey.of("letter"), catalog), catalogVersion = null).query()!!.dataExamples }
        assertThat(examples.single().data).isEqualTo(json(mapOf("to" to utrecht.data!!)))

        // The template editor previews with the resolved example and completes against the data type's fields.
        val editor = withMediator { GetEditorContext(VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), catalog)), catalogVersion = null).query()!! }
        assertThat(editor.dataExamples.single().data).isEqualTo(json(mapOf("to" to utrecht.data!!)))
        assertThat(editor.dataModel!!.at("/properties/to/properties").propertyNames()).contains("city")
    }

    @Test
    fun `a stencil binding is typed through the data type the contract includes`() {
        val tenant = tenant("datatype-contract-binding")
        val catalog = testCatalog(tenant, letters)
        dataType(tenant, letters)
        template(catalog, mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address"))), mapOf("to" to mapOf("city" to "Utrecht")))
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), catalog))
        withMediator {
            CreateStencil(
                StencilId(StencilKey.of("stamp"), catalog),
                "Stamp",
                content = stencilDocument {
                    text("stamp-text", "Stamp")
                    build("stamp-text")
                },
                parameterSchema = json(mapOf("type" to "object", "properties" to mapOf("code" to mapOf("type" to "number")))),
                catalogVersion = null,
            ).execute()
            UpdateVariantContent(
                variant,
                stencilDocument {
                    stencil("inst", "stamp", bindings = mapOf("code" to "to.city"))
                    build("inst")
                },
                catalogVersion = null,
            ).execute()
        }

        // Before, `to` was a reference the check could not follow, so the binding's type was not certain.
        val refused = assertThrows<ValidationException> { withMediator { MarkVariantReady(variant, catalogVersion = null).execute() } }
        assertThat(refused.message).contains("binds a string, declared a number")
    }

    @Test
    fun `a data type of a declared catalog is resolved through the declaration`() {
        val tenant = tenant("datatype-contract-alias")
        val catalog = testCatalog(tenant, letters)
        dataType(tenant, shared)
        withMediator { DeclareCatalogDependency(catalog, testCatalog(tenant, shared), catalogVersion = null).execute() }

        val contract = mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/shared/address")), "required" to listOf("to"))
        template(catalog, contract, mapOf("to" to mapOf("city" to "Utrecht")))

        assertThat(previewAccepts(catalog, mapOf("to" to mapOf("city" to "Utrecht")))).isTrue()
        assertThat(previewAccepts(catalog, mapOf("to" to mapOf("street" to "Neude 1")))).isFalse()
    }

    @Test
    fun `a contract naming a data type that is not there is refused`() {
        val tenant = tenant("datatype-contract-missing")
        val refused = assertThrows<ValidationException> {
            template(testCatalog(tenant, letters), mapOf("\$ref" to "epistola:dataType/nothing"), mapOf("city" to "Utrecht"))
        }
        assertThat(refused.code).isEqualTo(ValidationCode.DATA_TYPE_MISSING)

        // While the author edits it, the check reports it rather than failing: the editor shows why.
        val catalog = testCatalog(tenant, letters)
        template(catalog, mapOf("type" to "object"), emptyMap())
        val checked = withMediator {
            AnalyzeSchemaCompatibility(TemplateId(TemplateKey.of("letter"), catalog), json(mapOf("\$ref" to "epistola:dataType/nothing")), emptyList(), catalogVersion = null).query()
        }
        assertThat(checked.compatible).isFalse()
        assertThat(checked.errors.single().message).startsWith("The data contract cannot be resolved")
    }

    @Test
    fun `saving a contract refuses a schema on the web and the example keyword, as the contract module does`() {
        val catalog = testCatalog(tenant("datatype-contract-refusals"), letters)
        val external = assertThrows<ValidationException> {
            template(catalog, mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "https://schemas.example.org/address.json"))), mapOf("to" to emptyMap<String, Any>()))
        }
        assertThat(external.code).isEqualTo(ValidationCode.SCHEMA_REFERENCE_EXTERNAL)
        assertThat(external.field).isEqualTo("dataModel/properties/to/\$ref")

        val reserved = assertThrows<ValidationException> {
            template(catalog, mapOf("type" to "object", "default" to mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht")), emptyMap())
        }
        assertThat(reserved.code).isEqualTo(ValidationCode.SCHEMA_PROPERTY_RESERVED)
    }

    @Test
    fun `a contract including a data type is 2020-12 and its formats are checked, one without keeps its dialect`() {
        val tenant = tenant("datatype-contract-dialect")
        val catalog = testCatalog(tenant, letters)
        dataType(tenant, letters)

        val draft7 = assertThrows<ValidationException> {
            template(catalog, mapOf("\$schema" to "http://json-schema.org/draft-07/schema#", "type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address"))), mapOf("to" to mapOf("city" to "Utrecht")))
        }
        assertThat(draft7.code).isEqualTo(ValidationCode.SCHEMA_DIALECT_UNSUPPORTED)
        assertThat(draft7.field).isEqualTo("dataModel/\$schema")

        val dated = mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address"), "on" to mapOf("type" to "string", "format" to "date")))
        val badExample = assertThrows<DataModelValidationException> { template(catalog, dated, mapOf("to" to mapOf("city" to "Utrecht"), "on" to "31-02-2026")) }
        assertThat(badExample.validationErrors.values.flatten().map { it.path }).containsExactly("/on")
        template(catalog, dated, mapOf("to" to mapOf("city" to "Utrecht"), "on" to "2026-02-28"))
        assertThat(previewAccepts(catalog, mapOf("to" to mapOf("city" to "Utrecht"), "on" to "2026-02-28"))).isTrue()
        assertThat(previewAccepts(catalog, mapOf("to" to mapOf("city" to "Utrecht"), "on" to "31-02-2026"))).`as`("a date that is none").isFalse()

        // Without a data type a contract is judged as before: 2020-12 leaves a format a note.
        val plainCatalog = testCatalog(tenant, shared)
        template(plainCatalog, mapOf("type" to "object", "properties" to mapOf("on" to mapOf("type" to "string", "format" to "date"))), mapOf("on" to "31-02-2026"))
        assertThat(previewAccepts(plainCatalog, mapOf("on" to "31-02-2026"))).isTrue()
    }

    @Test
    fun `a release validates with the data type as it released it, while the draft moves on`() {
        val tenant = tenant("datatype-contract-release")
        val catalog = testCatalog(tenant, letters)
        val created = dataType(tenant, letters)
        template(catalog, mapOf("\$ref" to "epistola:dataType/address"), mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht"))
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), catalog))
        withMediator {
            UpdateVariantContent(variant, model(), catalogVersion = null).execute()
            MarkVariantReady(variant, catalogVersion = null).execute()
            MarkCatalogReady(catalog, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()

            UpdateDataType(created.id, "Address", schema = address + ("required" to listOf("street", "city")), dataExamples = listOf(utrecht), catalogVersion = null, expectedRevision = created.revision).execute()
        }

        val onlyCity = json(mapOf("city" to "Utrecht"))
        val tenantRow = withMediator { GetTenant(tenant).query()!! }
        val inputs = renderSource.resolve(tenantRow, ReleaseRef(catalog, "1.0.0"), "letter", VariantKey.INITIAL.value)
        assertThat(inputs.firstDataExample).`as`("a preview without data renders the example it takes").isEqualTo(json(utrecht.data!!))
        val released = inputs.dataModel!!
        assertThat(validator.validate(released.schema, validator.applyDefaults(released.fields, onlyCity))).`as`("the release's address needs no street").isEmpty()
        assertThat(previewAccepts(catalog, mapOf("city" to "Utrecht"))).`as`("the draft's address does").isFalse()
    }

    private fun model(): TemplateDocument = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf("root" to Node(id = "root", type = "root", slots = listOf("children")), "text" to Node(id = "text", type = "text")),
        slots = mapOf("children" to Slot(id = "children", nodeId = "root", name = "children", children = listOf("text"))),
        themeRef = ThemeRef.Inherit,
    )

    @Test
    fun `an imported contract naming a data type that is not there is refused`() {
        val tenant = tenant("datatype-import-unresolved")
        val contract = json(mapOf("type" to "object", "properties" to mapOf("bad name" to mapOf("\$ref" to "epistola:dataType/missing"))))
        val refusal = assertThrows<ValidationException> {
            withMediator {
                ImportTemplates(
                    catalog = testCatalog(tenant, letters),
                    templates = listOf(
                        ImportTemplateInput(
                            slug = "letter",
                            name = "Letter",
                            version = "1.0.0",
                            dataModel = contract,
                            dataExamples = emptyList(),
                            templateModel = TestTemplateBuilder.buildMinimal(),
                            variants = listOf(ImportVariantInput(id = "letter-default", title = "Default", attributes = emptyMap(), templateModel = null, isDefault = true)),
                        ),
                    ),
                    catalogVersion = null,
                ).execute()
            }
        }
        assertThat(refusal.code).isEqualTo(ValidationCode.CATALOG_REFERENCE_UNRESOLVED)
    }

    @Test
    fun `an example reference that does not resolve inside a list is located as the validator locates it`() {
        val tenant = tenant("datatype-example-path")
        val catalog = testCatalog(tenant, letters)
        dataType(tenant, letters)
        template(catalog, mapOf("type" to "object"), emptyMap())
        val contract = json(mapOf("type" to "object", "properties" to mapOf("lines" to mapOf("type" to "array", "items" to mapOf("\$ref" to "epistola:dataType/address")))))
        val unresolved = json(mapOf("lines" to listOf(mapOf("\$epistolaExample" to "epistola:dataType/address#missing"))))
        val noCity = json(mapOf("lines" to listOf(mapOf("street" to "Neude 1"))))

        val checked = withMediator {
            AnalyzeSchemaCompatibility(
                TemplateId(TemplateKey.of("letter"), catalog),
                contract,
                listOf(DataExample(id = "x", name = "X", data = unresolved), DataExample(id = "y", name = "Y", data = noCity)),
                catalogVersion = null,
            ).query()
        }
        // The validator writes a JSON Pointer (Y's migration); a reference that does not resolve (X) is located alike.
        assertThat(checked.migrations.map { it.exampleId to it.path }).containsExactly("y" to "/lines/0")
        assertThat(checked.errors.map { it.path }).containsExactly("/lines/0")
    }

    @Test
    fun `a template's examples are read as they are sent, a data type's example taken in`() {
        val tenant = tenant("datatype-examples-resolved")
        val catalog = testCatalog(tenant, letters)
        dataType(tenant, letters)
        template(catalog, mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address"))), mapOf("to" to mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht")))

        val examples = withMediator { ResolveDataExamples(TemplateId(TemplateKey.of("letter"), catalog), catalogVersion = null).query()!!.examples }

        assertThat(examples.single().data).isEqualTo(json(mapOf("to" to utrecht.data)))
        assertThat(withMediator { ResolveDataExamples(TemplateId(TemplateKey.of("none"), catalog), catalogVersion = null).query() }).isNull()
    }
}

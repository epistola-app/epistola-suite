// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.stencils

import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeclaredCatalogDependency
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.commands.UpdateCatalogDependencies
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.releases.AssessDraftNumber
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
import app.epistola.suite.generation.release.ReleaseRef
import app.epistola.suite.generation.release.ReleaseRenderSource
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.commands.CreateStencil
import app.epistola.suite.stencils.commands.MarkStencilReady
import app.epistola.suite.stencils.commands.UpdateStencil
import app.epistola.suite.stencils.queries.GetStencil
import app.epistola.suite.stencils.queries.GetStencilParameters
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.MarkVariantReady
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.testing.IntegrationTestBase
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
 * A stencil's parameters taken from a data type (ADR 0062, contract ADR 0009 part 7): its parameter
 * schema names a data type at its root, or as one parameter's type, and is judged on what it resolves
 * to in the stencil's own catalog version.
 */
class StencilParametersFromDataTypeTest : IntegrationTestBase() {
    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var renderSource: ReleaseRenderSource

    private val letters = CatalogKey.of("letters")

    private val address = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "street" to mapOf("type" to "string"),
            "city" to mapOf("type" to "string"),
            "email" to mapOf("type" to listOf("string", "null"), "format" to "email"),
        ),
        "required" to listOf("city"),
    )

    private fun json(value: Any): ObjectNode = mapper.valueToTree(value)

    private fun catalog(name: String): CatalogId {
        val tenant: TenantKey = createTenant(name).id
        withMediator { CreateCatalog(tenant, letters, letters.value).execute() }
        return testCatalog(tenant, letters)
    }

    private fun dataType(catalog: CatalogId, key: String, schema: Map<String, Any?>) = withMediator {
        CreateDataType(DataTypeId(DataTypeKey.of(key), catalog), key, schema = schema, catalogVersion = null).execute()
    }

    private fun stencil(catalog: CatalogId, parameterSchema: Map<String, Any?>) = withMediator {
        CreateStencil(
            StencilId(StencilKey.of("address-block"), catalog),
            "Address block",
            content = stencilDocument {
                text("line", "Address")
                build("line")
            },
            parameterSchema = json(parameterSchema),
            catalogVersion = null,
        ).execute()
    }

    private fun stored(catalog: CatalogId) = withMediator { GetStencil(StencilId(StencilKey.of("address-block"), catalog), catalogVersion = null).query() }?.parameterSchema

    @Test
    fun `a stencil whose parameters are a data type is saved as it is written`() {
        val catalog = catalog("stencil-params-root")
        dataType(catalog, "address", address)
        val schema = mapOf("\$ref" to "epistola:dataType/address")

        stencil(catalog, schema)

        // Before, the root reference was refused for not being an object, and, had it been
        // accepted, was dropped as declaring no parameters.
        assertThat(stored(catalog)).isEqualTo(json(schema))
    }

    @Test
    fun `a stencil adds parameters of its own beside a data type, and they are judged as before`() {
        val catalog = catalog("stencil-params-siblings")
        dataType(catalog, "address", address)
        val schema = mapOf("\$ref" to "epistola:dataType/address", "properties" to mapOf("attention" to mapOf("type" to "string")))
        stencil(catalog, schema)
        assertThat(stored(catalog)).isEqualTo(json(schema))

        val refused = assertThrows<ValidationException> {
            withMediator {
                UpdateStencil(
                    StencilId(StencilKey.of("address-block"), catalog),
                    parameterSchema = json(mapOf("\$ref" to "epistola:dataType/address", "properties" to mapOf("item" to mapOf("type" to "string")))),
                    catalogVersion = null,
                ).execute()
            }
        }
        assertThat(refused.code).isEqualTo(ValidationCode.PARAMETER_NAME_RESERVED)
    }

    @Test
    fun `one parameter may have a primitive data type as its type, not an object one`() {
        val catalog = catalog("stencil-params-primitive")
        dataType(catalog, "amount", mapOf("type" to "number", "minimum" to 0))
        dataType(catalog, "address", address)

        stencil(catalog, mapOf("type" to "object", "properties" to mapOf("total" to mapOf("\$ref" to "epistola:dataType/amount"))))

        val refused = assertThrows<ValidationException> {
            withMediator {
                UpdateStencil(
                    StencilId(StencilKey.of("address-block"), catalog),
                    parameterSchema = json(mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address")))),
                    catalogVersion = null,
                ).execute()
            }
        }
        assertThat(refused.code).isEqualTo(ValidationCode.PARAMETER_TYPE_UNSUPPORTED)
        assertThat(refused.field).isEqualTo("parameterSchema.properties.to.type")
    }

    @Test
    fun `a data type whose property breaks the parameter name rule is refused, naming the data type and the property`() {
        val catalog = catalog("stencil-params-name-rule")
        dataType(catalog, "postal", mapOf("type" to "object", "properties" to mapOf("post-code" to mapOf("type" to "string"))))

        val refused = assertThrows<ValidationException> { stencil(catalog, mapOf("\$ref" to "epistola:dataType/postal")) }

        assertThat(refused.code).isEqualTo(ValidationCode.PARAMETER_NAME_INVALID)
        assertThat(refused.message).contains("post-code").contains("data type 'postal'")
    }

    @Test
    fun `a parameter schema is refused for what a contract is refused for`() {
        val catalog = catalog("stencil-params-refusals")

        val missing = assertThrows<ValidationException> { stencil(catalog, mapOf("\$ref" to "epistola:dataType/nothing")) }
        assertThat(missing.code).isEqualTo(ValidationCode.DATA_TYPE_MISSING)
        assertThat(missing.field).isEqualTo("parameterSchema/\$ref")

        val external = assertThrows<ValidationException> {
            stencil(catalog, mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "https://schemas.example.org/address.json"))))
        }
        assertThat(external.code).isEqualTo(ValidationCode.SCHEMA_REFERENCE_EXTERNAL)
    }

    /** A letter whose contract has an address, and whose variant holds one address block binding [bindings]. */
    private fun letter(catalog: CatalogId, bindings: Map<String, Any?>): VariantId {
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), catalog))
        withMediator {
            CreateDocumentTemplate(
                variant.templateId,
                "Letter",
                catalogVersion = null,
                dataModel = json(mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address")))),
                dataExamples = listOf(DataExample(id = "first", name = "First", data = json(mapOf("to" to mapOf("street" to "Neude 1", "city" to "Utrecht"))))),
            ).execute()
            UpdateVariantContent(
                variant,
                stencilDocument {
                    stencil("block", "address-block", bindings = bindings)
                    build("block")
                },
                catalogVersion = null,
            ).execute()
        }
        return variant
    }

    @Test
    fun `a parameter the data type requires must be bound before the variant is ready`() {
        val catalog = catalog("stencil-params-ready")
        dataType(catalog, "address", address)
        stencil(catalog, mapOf("\$ref" to "epistola:dataType/address"))
        val variant = letter(catalog, mapOf("street" to "to.street"))

        // Before, the instance carried the reference as its parameters, which named none to bind.
        val refused = assertThrows<ValidationException> { withMediator { MarkVariantReady(variant, catalogVersion = null).execute() } }
        assertThat(refused.message).contains("city")
    }

    @Test
    fun `a data type change that makes a parameter required blocks releasing a template that does not bind it`() {
        val catalog = catalog("stencil-params-release")
        val created = dataType(catalog, "address", address)
        stencil(catalog, mapOf("\$ref" to "epistola:dataType/address"))
        val variant = letter(catalog, mapOf("city" to "to.city"))
        withMediator {
            MarkVariantReady(variant, catalogVersion = null).execute()
            UpdateDataType(created.id, "address", schema = address + ("required" to listOf("street", "city")), catalogVersion = null, expectedRevision = created.revision).execute()
        }

        val refused = assertThrows<ValidationException> {
            withMediator {
                MarkStencilReady(StencilId(StencilKey.of("address-block"), catalog), catalogVersion = null).execute()
                MarkCatalogReady(catalog, catalogVersion = null).execute()
                ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()
            }
        }
        assertThat(refused.message).contains("street")
    }

    @Test
    fun `a release renders the stencil with the parameters its data type had when it was released`() {
        val catalog = catalog("stencil-params-render")
        val created = dataType(catalog, "address", address)
        stencil(catalog, mapOf("\$ref" to "epistola:dataType/address"))
        val variant = letter(catalog, mapOf("city" to "to.city"))
        withMediator {
            MarkVariantReady(variant, catalogVersion = null).execute()
            MarkCatalogReady(catalog, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()
            UpdateDataType(created.id, "address", schema = mapOf("type" to "object", "properties" to mapOf("postcode" to mapOf("type" to "string"))), catalogVersion = null, expectedRevision = created.revision).execute()
        }

        val tenant = withMediator { GetTenant(catalog.tenantKey).query()!! }
        val inputs = renderSource.resolve(tenant, ReleaseRef(catalog, "1.0.0"), "letter", VariantKey.INITIAL.value)
        val snapshot = inputs.templateModel.nodes.values.single { it.type == StencilNodeKeys.NODE_TYPE }.props?.get(StencilNodeKeys.PROP_PARAMETER_SCHEMA_SNAPSHOT)

        assertThat(snapshot).isEqualTo(address)
    }

    @Test
    fun `a stencil of another catalog has the parameters of the release it is pinned to`() {
        val tenant: TenantKey = createTenant("stencil-params-pinned").id
        val shared = CatalogKey.of("shared")
        withMediator { listOf(letters, shared).forEach { CreateCatalog(tenant, it, it.value).execute() } }
        val sharedCatalog = testCatalog(tenant, shared)
        val catalog = testCatalog(tenant, letters)
        val created = dataType(sharedCatalog, "address", address)
        stencil(sharedCatalog, mapOf("\$ref" to "epistola:dataType/address"))
        val target = withMediator { GetCatalog(sharedCatalog).query()!! }
        fun release(version: String) = withMediator {
            MarkStencilReady(StencilId(StencilKey.of("address-block"), sharedCatalog), catalogVersion = null).execute()
            MarkCatalogReady(sharedCatalog, catalogVersion = null).execute()
            ReleaseCatalogDraft(sharedCatalog, version, catalogVersion = null).execute()
        }
        fun pin(version: String) = withMediator {
            UpdateCatalogDependencies(catalog, listOf(DeclaredCatalogDependency(target.registry, target.namespace, shared.value, version)), catalogVersion = null).execute()
        }
        release("1.0.0")
        withMediator { UpdateDataType(created.id, "address", schema = address + ("required" to listOf("street", "city")), catalogVersion = null, expectedRevision = created.revision).execute() }
        release("2.0.0")
        pin("1.0.0")

        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), catalog))
        fun binding(vararg names: String) = withMediator {
            UpdateVariantContent(
                variant,
                stencilDocument {
                    stencil("block", "address-block", catalogKey = shared.value, bindings = names.associateWith { "to.$it" })
                    build("block")
                },
                catalogVersion = null,
            ).execute()
        }
        withMediator {
            CreateDocumentTemplate(
                variant.templateId,
                "Letter",
                catalogVersion = null,
                dataModel = json(mapOf("type" to "object", "properties" to mapOf("to" to address))),
                dataExamples = listOf(DataExample(id = "first", name = "First", data = json(mapOf("to" to mapOf("street" to "Neude 1", "city" to "Utrecht"))))),
            ).execute()
        }

        // The draft reads the stencil from release 1.0.0, where the address requires a city.
        binding("street")
        val unbound = assertThrows<ValidationException> { withMediator { MarkVariantReady(variant, catalogVersion = null).execute() } }
        assertThat(unbound.message).contains("city")
        binding("city")
        withMediator { MarkVariantReady(variant, catalogVersion = null).execute() }

        // Pinned to 2.0.0, where it requires a street too, the release is refused.
        pin("2.0.0")
        val refused = assertThrows<ValidationException> {
            withMediator {
                MarkCatalogReady(catalog, catalogVersion = null).execute()
                ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()
            }
        }
        assertThat(refused.message).contains("street")
    }

    private fun reasons(catalog: CatalogId) = withMediator { AssessDraftNumber(catalog).query()!! }.reasons

    private fun release(catalog: CatalogId, version: String) = withMediator {
        MarkStencilReady(StencilId(StencilKey.of("address-block"), catalog), catalogVersion = null).execute()
        MarkCatalogReady(catalog, catalogVersion = null).execute()
        ReleaseCatalogDraft(catalog = catalog, version = version, catalogVersion = null).execute()
    }

    @Test
    fun `a data type change is judged on the stencils and contracts it reaches, naming the data type`() {
        val catalog = catalog("stencil-params-judged")
        val created = dataType(catalog, "address", address)
        stencil(catalog, mapOf("\$ref" to "epistola:dataType/address"))
        val variant = letter(catalog, mapOf("city" to "to.city", "street" to "to.street"))
        withMediator { MarkVariantReady(variant, catalogVersion = null).execute() }
        release(catalog, "1.0.0")

        withMediator { UpdateDataType(created.id, "address", schema = address + ("required" to listOf("street", "city")), catalogVersion = null, expectedRevision = created.revision).execute() }

        val reasons = reasons(catalog)
        // Before, only the data type itself was judged: the stencil and the template stored nothing new.
        assertThat(reasons).anySatisfy { assertThat(it).startsWith("stencil 'address-block'").contains("'street' must now be bound").contains("data type 'address'") }
        assertThat(reasons).anySatisfy { assertThat(it).startsWith("template 'letter'").contains("data contract").contains("data type 'address'") }
    }

    @Test
    fun `writing out a data type's parameters by hand changes nothing an instance relies on`() {
        val catalog = catalog("stencil-params-written-out")
        dataType(catalog, "address", address)
        stencil(catalog, mapOf("\$ref" to "epistola:dataType/address"))
        release(catalog, "1.0.0")

        withMediator { UpdateStencil(StencilId(StencilKey.of("address-block"), catalog), parameterSchema = json(address), catalogVersion = null).execute() }

        // Before, the stored reference named no parameters, so 'city' read as one that must now be bound.
        assertThat(withMediator { AssessDraftNumber(catalog).query()!! }.needs).isNotEqualTo(app.epistola.suite.catalog.releases.ChangeKind.BREAKING)
        assertThat(reasons(catalog)).noneSatisfy { assertThat(it).startsWith("stencil 'address-block'") }
    }

    @Test
    fun `moving a pin to a release whose data type narrows breaks the stencil used from it`() {
        val tenant: TenantKey = createTenant("stencil-params-lock-move").id
        val shared = CatalogKey.of("shared")
        withMediator { listOf(letters, shared).forEach { CreateCatalog(tenant, it, it.value).execute() } }
        val sharedCatalog = testCatalog(tenant, shared)
        val catalog = testCatalog(tenant, letters)
        val created = dataType(sharedCatalog, "address", address)
        stencil(sharedCatalog, mapOf("\$ref" to "epistola:dataType/address"))
        release(sharedCatalog, "1.0.0")
        withMediator { UpdateDataType(created.id, "address", schema = address + ("required" to listOf("street", "city")), catalogVersion = null, expectedRevision = created.revision).execute() }
        release(sharedCatalog, "2.0.0")
        val target = withMediator { GetCatalog(sharedCatalog).query()!! }
        fun pin(version: String) = withMediator {
            UpdateCatalogDependencies(catalog, listOf(DeclaredCatalogDependency(target.registry, target.namespace, shared.value, version)), catalogVersion = null).execute()
        }
        pin("1.0.0")
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), catalog))
        withMediator {
            CreateDocumentTemplate(variant.templateId, "Letter", catalogVersion = null).execute()
            UpdateVariantContent(
                variant,
                stencilDocument {
                    stencil("block", "address-block", catalogKey = shared.value, bindings = mapOf("city" to "'Utrecht'", "street" to "'Neude 1'"))
                    build("block")
                },
                catalogVersion = null,
            ).execute()
            MarkVariantReady(variant, catalogVersion = null).execute()
            MarkCatalogReady(catalog, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()
        }

        pin("2.0.0")

        // Before, the stencil stored the same reference in both releases, so the move fit what was used.
        assertThat(reasons(catalog)).anySatisfy { assertThat(it).contains("breaks what is used of it").contains("stencil 'address-block'").contains("'street' must now be bound") }
    }

    @Test
    fun `a data type that accepts more makes the contracts and stencils including it a minor change`() {
        val catalog = catalog("stencil-params-additive")
        val created = dataType(catalog, "address", address)
        stencil(catalog, mapOf("\$ref" to "epistola:dataType/address"))
        val variant = letter(catalog, mapOf("city" to "to.city"))
        withMediator { MarkVariantReady(variant, catalogVersion = null).execute() }
        release(catalog, "1.0.0")

        val wider = address + ("properties" to (address["properties"] as Map<*, *>) + ("postcode" to mapOf("type" to "string")))
        withMediator { UpdateDataType(created.id, "address", schema = wider, catalogVersion = null, expectedRevision = created.revision).execute() }

        val assessment = withMediator { AssessDraftNumber(catalog).query()!! }
        assertThat(assessment.needs).isEqualTo(app.epistola.suite.catalog.releases.ChangeKind.ADDITIVE)
        assertThat(assessment.reasons).anySatisfy { assertThat(it).isEqualTo("template 'letter': its data contract accepts more input (through data type 'address')") }
        assertThat(assessment.reasons).anySatisfy { assertThat(it).isEqualTo("stencil 'address-block': parameter 'postcode' added (through data type 'address')") }
    }

    @Test
    fun `a stencil's parameters are read as its data type resolves them, beside the schema as stored`() {
        val catalog = catalog("stencil-params-read")
        dataType(catalog, "address", address)
        val schema = mapOf("\$ref" to "epistola:dataType/address", "properties" to mapOf("attention" to mapOf("type" to "string")))
        stencil(catalog, schema)

        val read = withMediator { GetStencilParameters(StencilId(StencilKey.of("address-block"), catalog), catalogVersion = null).query() }!!

        assertThat(read.stored).isEqualTo(json(schema))
        assertThat(read.parameters!!.get("properties").propertyNames()).containsExactlyInAnyOrder("street", "city", "email", "attention")
        assertThat(read.parameters.has("\$ref")).isFalse()
        assertThat(withMediator { GetStencilParameters(StencilId(StencilKey.of("nothing"), catalog), catalogVersion = null).query() }).isNull()
    }
}

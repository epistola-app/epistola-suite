// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.stencils

import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.commands.CreateStencil
import app.epistola.suite.stencils.commands.UpdateStencil
import app.epistola.suite.stencils.queries.GetStencil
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
}

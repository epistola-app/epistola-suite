// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.catalog.schema.DataTypeCatalog
import app.epistola.catalog.schema.DataTypeDependency
import app.epistola.catalog.schema.DataTypeScope
import app.epistola.catalog.schema.SchemaReferences
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The form a change to a schema that includes data types is judged in (ADR 0061 section 7). */
class JudgedSchemasTest {
    private val string = mapOf("type" to "string")
    private val nothing = mapOf("type" to "null")
    private val address = fields("city" to string)

    private fun ref(to: String) = mapOf("\$ref" to to)

    private fun type(key: String) = ref("epistola:dataType/$key")

    private fun fields(vararg fields: Pair<String, Any?>) = mapOf("type" to "object", "properties" to mapOf(*fields))

    private fun definitions(vararg definitions: Pair<String, Any?>) = mapOf("\$defs" to mapOf(*definitions))

    private fun scope(vararg types: Pair<String, Map<String, Any?>>, catalog: String = "letters", shared: DataTypeScope? = null) = DataTypeScope.of(
        DataTypeCatalog(null, null, catalog),
        types.associate { (key, schema) -> key to DataTypeResource(key = key, name = key, schema = schema, dataExamples = emptyList()) },
    ) { alias -> if (alias == "shared" && shared != null) DataTypeDependency.Declared(shared) else DataTypeDependency.Undeclared }

    private fun judged(schema: Map<String, Any?>, scope: DataTypeScope) = JudgedSchemas.of(schema, scope)

    @Test
    fun `a data type as a field reads as the same fields written out`() {
        val stored = address + ("\$schema" to "https://json-schema.org/draft/2020-12/schema") + definitions("unused" to string)

        assertThat(judged(fields("home" to type("address")), scope("address" to stored))).isEqualTo(fields("home" to address))
    }

    @Test
    fun `a data type that is only a possibility is a definition of the schema itself`() {
        val scope = scope("address" to address)
        val resolved = ref("#/\$defs/address")

        assertThat(judged(fields("home" to mapOf("anyOf" to listOf(type("address"), nothing))), scope))
            .isEqualTo(fields("home" to mapOf("anyOf" to listOf(resolved, nothing))) + definitions("address" to address))
        assertThat(judged(mapOf("patternProperties" to mapOf("^to-" to type("address"))), scope))
            .isEqualTo(mapOf("patternProperties" to mapOf("^to-" to resolved)) + definitions("address" to address))
    }

    @Test
    fun `what a data type refers to within itself is found, a definition by a name with a slash too`() {
        val stored = fields("city" to ref("#/\$defs/of~1city"), "old" to ref("#/definitions/old")) +
            definitions("of/city" to fields("name" to string, "part" to ref("#/\$defs/of~1city/properties/name"))) +
            ("definitions" to mapOf("old" to nothing))
        val scope = scope("address" to stored)
        val written = fields("city" to fields("name" to string, "part" to string), "old" to nothing)

        assertThat(judged(fields("home" to type("address")), scope)).isEqualTo(fields("home" to written))
        val optional = judged(mapOf("anyOf" to listOf(type("address"))), scope)!!
        assertThat(dangling(optional)).isEmpty()
        assertThat(definitionsOf(optional).keys).containsExactlyInAnyOrder("address", "address/\$defs/of/city", "address/definitions/old")
    }

    @Test
    fun `a data type that includes another, of another catalog, brings only what is reached`() {
        val shared = scope("country" to string, "address" to fields("country" to mapOf("anyOf" to listOf(type("country")))), "other" to nothing, catalog = "shared")

        assertThat(judged(fields("home" to type("shared/address")), scope(shared = shared)))
            .isEqualTo(fields("home" to fields("country" to mapOf("anyOf" to listOf(ref("#/\$defs/shared.country"))))) + definitions("shared.country" to string))
    }

    @Test
    fun `the schema's own definitions stay, whether used or not, beside a data type of the same name`() {
        val schema = mapOf("anyOf" to listOf(type("address"), ref("#/\$defs/address"))) + definitions("address" to string, "spare" to nothing)

        val judged = judged(schema, scope("address" to address))!!

        val definitions = definitionsOf(judged)
        assertThat(definitions).containsEntry("address", string).containsEntry("spare", nothing).hasSize(3)
        assertThat(definitions.values).contains(address)
        assertThat(dangling(judged)).isEmpty()
    }

    @Test
    fun `a definition of the schema itself is kept when a data type's own would take its name`() {
        val name = "address/\$defs/city"
        val schema = mapOf("anyOf" to listOf(type("address"), ref("#/\$defs/address~1\$defs~1city"))) + definitions(name to nothing)
        val stored = fields("city" to mapOf("anyOf" to listOf(ref("#/\$defs/city")))) + definitions("city" to string)

        val judged = judged(schema, scope("address" to stored))!!

        assertThat(definitionsOf(judged)).containsEntry(name, nothing).hasSize(3)
        assertThat(definitionsOf(judged).values).contains(string)
        assertThat(dangling(judged)).isEmpty()
    }

    @Test
    fun `a built-in schema stays named by its id, as in a schema without a data type`() {
        val builtIn = ref(SchemaReferences.BUILT_IN_IDS.first())

        assertThat(judged(fields("home" to type("address"), "body" to builtIn), scope("address" to fields("note" to builtIn))))
            .isEqualTo(fields("home" to fields("note" to builtIn), "body" to builtIn))
    }

    @Test
    fun `a value that looks like a reference is left as it is`() {
        val value = ref("#/\$defs/address/\$defs/code")
        val stored = mapOf("default" to value) + definitions("code" to string)

        assertThat(judged(fields("home" to type("address")), scope("address" to stored))).isEqualTo(fields("home" to mapOf("default" to value)))
    }

    @Test
    fun `a schema that grows out of proportion keeps its references, which can still be followed`() {
        val levels = 16
        val doubling = fields("root" to ref("#/\$defs/level0")) + definitions(
            *(0 until levels).map { "level$it" to fields("left" to ref("#/\$defs/level${it + 1}"), "right" to ref("#/\$defs/level${it + 1}")) }.toTypedArray(),
            "level$levels" to type("address"),
        )

        val judged = judged(doubling, scope("address" to address))!!

        assertThat(judged["properties"]).isEqualTo(doubling["properties"])
        assertThat(definitionsOf(judged)["address"]).isEqualTo(address)
        assertThat(dangling(judged)).isEmpty()
    }

    @Test
    fun `a data type that is not there gives nothing to judge`() {
        assertThat(judged(fields("home" to type("none")), scope())).isNull()
    }

    @Suppress("UNCHECKED_CAST")
    private fun definitionsOf(schema: Map<String, Any?>) = schema["\$defs"] as Map<String, Any?>

    /** The references in [schema] that name nothing in it. */
    private fun dangling(schema: Map<String, Any?>): List<String> = SchemaReferences.find(schema).map { it.reference.raw }.filter { raw ->
        raw.removePrefix("#/").split('/').map { it.replace("~1", "/").replace("~0", "~") }
            .fold(schema as Any?) { at, step -> (at as? Map<*, *>)?.get(step) } == null
    }
}

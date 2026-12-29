// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.validation

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.catalog.schema.DataContracts
import app.epistola.catalog.schema.DataTypeCatalog
import app.epistola.catalog.schema.DataTypeDependency
import app.epistola.catalog.schema.DataTypeScope
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Counting what following references would build, against what the contract library builds of small ones (#1645). */
class SchemaExpansionTest {
    private val string = mapOf("type" to "string")

    private fun ref(to: String) = mapOf("\$ref" to to)

    private fun example(of: String) = mapOf("\$epistolaExample" to "epistola:dataType/$of")

    private fun fields(vararg fields: Pair<String, Any?>) = mapOf("type" to "object", "properties" to mapOf(*fields))

    private fun scope(vararg types: DataTypeResource, shared: DataTypeScope? = null) = DataTypeScope.of(DataTypeCatalog(null, null, if (shared == null) "shared" else "letters"), types.associateBy { it.key }) { alias ->
        if (alias == "shared" && shared != null) DataTypeDependency.Declared(shared) else DataTypeDependency.Undeclared
    }

    private fun dataType(key: String, schema: Map<String, Any?>, vararg examples: Pair<String, Any?>) = DataTypeResource(key = key, name = key, schema = schema, dataExamples = examples.map { (example, data) -> DataTypeExampleEntry(example, example, data) })

    private fun doubling(levels: Int): Map<String, Any?> = fields("root" to ref("#/\$defs/level0")) + (
        "\$defs" to (0 until levels).associate { "level$it" to fields("left" to ref("#/\$defs/level${it + 1}"), "right" to ref("#/\$defs/level${it + 1}")) } + ("level$levels" to string)
        )

    private fun size(value: Any?): Int = 1 + when (value) {
        is Map<*, *> -> value.values.sumOf(::size)
        is Collection<*> -> value.sumOf(::size)
        else -> 0
    }

    /** That the count is no lower than what the library built ([built] values), nor far above it. */
    private fun assertCounts(built: Int, fits: (Int) -> Boolean) {
        assertThat(fits(built - 1)).`as`("$built values in ${built - 1}").isFalse()
        assertThat(fits(built * 2)).`as`("$built values in ${built * 2}").isTrue()
    }

    @Test
    fun `it counts what the field view builds, whatever the references are to`() {
        val country = dataType("country", string)
        val address = dataType("address", fields("country" to ref("epistola:dataType/country"), "again" to ref("#/properties/country")))
        val inShared = scope(country, address)
        val schemas = mapOf(
            "definitions" to (doubling(6) to scope()),
            "recursion, cut where it repeats" to (fields("child" to ref("#"), "children" to mapOf("type" to "array", "items" to ref("#"))) to scope()),
            "data types" to (fields("home" to ref("epistola:dataType/address"), "work" to ref("epistola:dataType/address") + ("title" to "Work")) to inShared),
            "another catalog's data types, in its own scope" to (fields("home" to ref("epistola:dataType/shared/address")) to scope(shared = inShared)),
            "list keywords" to (mapOf("prefixItems" to listOf(ref("#/\$defs/a"), ref("#/\$defs/a")), "allOf" to listOf(ref("#/\$defs/a")), "\$defs" to mapOf("a" to fields("name" to string))) to scope()),
            "references that lead nowhere" to (fields("a" to ref("#/\$defs/none"), "b" to ref("epistola:dataType/none"), "c" to ref("epistola:dataType/other/none")) to scope()),
        )

        schemas.forEach { (_, input) ->
            val (schema, scope) = input
            assertCounts(size(DataContracts.fieldView(schema, scope))) { SchemaExpansion.fits(schema, scope, it) }
        }
    }

    @Test
    fun `it counts what resolving examples builds, all of a resource's together`() {
        val scope = scope(
            dataType("country", string, "nl" to "Netherlands"),
            dataType("address", fields(), "utrecht" to mapOf("city" to "Utrecht", "country" to example("country#nl")), "itself" to mapOf("again" to example("address#itself"))),
        )
        val examples = listOf(mapOf("home" to example("address#utrecht"), "work" to example("address#utrecht")), mapOf("loop" to example("address#itself")), mapOf("none" to example("address#none")))

        assertCounts(examples.sumOf { size(DataContracts.resolveExample(it, scope).data) }) { SchemaExpansion.examplesFit(examples, scope, it) }
    }

    @Test
    fun `definitions that double at every level are refused, without building them`() {
        // 2^60 values: only a count that stops at the limit answers.
        assertThat(SchemaExpansion.fits(doubling(60), scope())).isFalse()
        assertThat(SchemaExpansion.fits(doubling(10), scope())).isTrue()
    }

    @Test
    fun `references that nest deeper than JSON may are refused, not followed until the stack ends`() {
        val levels = 20_000
        val chain = fields("root" to ref("#/\$defs/level0")) + ("\$defs" to (0 until levels).associate { "level$it" to ref("#/\$defs/level${it + 1}") } + ("level$levels" to string))

        assertThat(SchemaExpansion.fits(chain, scope())).isFalse()
    }

    @Test
    fun `a schema without references is not limited, however large`() {
        val large = fields(*(1..SchemaExpansion.MAX_VALUES).map { "field$it" to string }.toTypedArray())

        assertThat(SchemaExpansion.fits(large, scope())).isTrue()
        assertThat(SchemaExpansion.examplesFit(listOf((1..SchemaExpansion.MAX_VALUES).toList()), scope())).isTrue()
    }

    @Test
    fun `a contract of ordinary size is far below the limit`() {
        // 40 uses of an address of 20 fields, each with a type, a title, a description and a pattern.
        val address = fields(*(1..20).map { "field$it" to mapOf("type" to "string", "title" to "Field", "description" to "A field", "pattern" to ".*") }.toTypedArray())
        val contract = fields(*(1..40).map { "address$it" to ref("#/\$defs/address") }.toTypedArray()) + ("\$defs" to mapOf("address" to address))

        assertThat(SchemaExpansion.fits(contract, scope(), SchemaExpansion.MAX_VALUES / 20)).isTrue()
    }
}

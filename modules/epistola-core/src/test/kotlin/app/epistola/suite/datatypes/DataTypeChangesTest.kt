// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.suite.catalog.releases.ChangeKind
import app.epistola.suite.catalog.types.ChangeContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper

/** What a change to a data type comes to, whatever kind of value the type is. */
class DataTypeChangesTest {
    private val type = DataTypeResourceType(ObjectMapper())

    private fun changes(old: Map<String, Any?>, new: Map<String, Any?>) = type.changes(dataType(old), dataType(new), ChangeContext.AS_STORED)

    private fun dataType(schema: Map<String, Any?>) = DataTypeResource(key = "amount", name = "Amount", schema = schema, dataExamples = emptyList())

    private fun kinds(old: Map<String, Any?>, new: Map<String, Any?>) = changes(old, new).map { it.kind }

    @Test
    fun `a number, a text or a list that accepts less is breaking`() {
        assertThat(kinds(mapOf("type" to "number"), mapOf("type" to "number", "minimum" to 0))).containsExactly(ChangeKind.BREAKING)
        assertThat(kinds(mapOf("type" to "string"), mapOf("type" to "string", "maxLength" to 5))).containsExactly(ChangeKind.BREAKING)
        assertThat(kinds(mapOf("enum" to listOf("a", "b")), mapOf("enum" to listOf("a")))).containsExactly(ChangeKind.BREAKING)
        assertThat(kinds(mapOf("type" to "array", "items" to mapOf("type" to "string")), mapOf("type" to "array", "items" to mapOf("type" to "integer")))).containsExactly(ChangeKind.BREAKING)
        assertThat(kinds(mapOf("type" to "string"), mapOf("type" to "integer"))).containsExactly(ChangeKind.BREAKING)
    }

    @Test
    fun `one that accepts more is not`() {
        assertThat(kinds(mapOf("type" to "number", "minimum" to 0), mapOf("type" to "number"))).containsExactly(ChangeKind.ADDITIVE)
        assertThat(kinds(mapOf("enum" to listOf("a")), mapOf("enum" to listOf("a", "b")))).containsExactly(ChangeKind.ADDITIVE)
        assertThat(kinds(mapOf("type" to "string"), mapOf("type" to listOf("string", "null")))).containsExactly(ChangeKind.ADDITIVE)
    }

    @Test
    fun `a type of any value that becomes an object accepts less`() {
        assertThat(kinds(emptyMap(), mapOf("type" to "object"))).containsExactly(ChangeKind.BREAKING)
    }
}

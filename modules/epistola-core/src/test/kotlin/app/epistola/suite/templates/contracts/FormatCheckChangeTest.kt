// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.suite.templates.contracts.FormatCheckChange.Contract
import app.epistola.suite.templates.contracts.FormatCheckChange.TURNED_OFF
import app.epistola.suite.templates.contracts.FormatCheckChange.TURNED_ON
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** When checking a contract's formats is a change of its own (contract ADR 0009 part 2). */
class FormatCheckChangeTest {
    private val email = mapOf("type" to "string", "format" to "email")

    private fun fields(field: Map<String, Any?>) = mapOf("type" to "object", "properties" to mapOf("f" to field))

    private fun contract(field: Map<String, Any?>, checked: Boolean?) = fields(field).let { Contract(it, it, checked) }

    @Test
    fun `turning the checks on or off counts where there is a format to check`() {
        assertThat(FormatCheckChange.of(contract(email, false), contract(email, true))).isEqualTo(TURNED_ON)
        assertThat(FormatCheckChange.of(contract(email, true), contract(email, false))).isEqualTo(TURNED_OFF)
        assertThat(FormatCheckChange.of(contract(email, true), contract(email, true))).isNull()
        assertThat(FormatCheckChange.of(contract(mapOf("type" to "string"), false), contract(mapOf("type" to "string"), true))).isNull()
    }

    @Test
    fun `a contract added or removed is no change of its checks`() {
        assertThat(FormatCheckChange.of(null, contract(email, true))).isNull()
        assertThat(FormatCheckChange.of(contract(email, true), null)).isNull()
    }

    @Test
    fun `a contract that includes a data type is checked whatever its setting`() {
        val stored = fields(mapOf("\$ref" to "epistola:dataType/email"))

        assertThat(FormatCheckChange.of(contract(email, false), Contract(stored, fields(email), false))).isEqualTo(TURNED_ON)
    }

    @Test
    fun `a format counts wherever a schema can be, and only there`() {
        val places = mapOf(
            "a possibility" to mapOf("anyOf" to listOf(email)),
            "a list" to mapOf("items" to email),
            "a field called default" to mapOf("properties" to mapOf("default" to email)),
            "a pattern" to mapOf("patternProperties" to mapOf("^x" to email)),
            "what a field called default needs" to mapOf("dependencies" to mapOf("default" to email, "other" to listOf("format"))),
        )
        val noFormat = mapOf(
            "always checked" to mapOf("format" to "date-time"),
            "a field called format" to mapOf("properties" to mapOf("format" to mapOf("type" to "string"))),
            "a default value" to mapOf("default" to mapOf("format" to "email")),
            "an allowed value" to mapOf("enum" to listOf(mapOf("format" to "email"))),
        )

        fun turnedOn(field: Map<String, Any?>) = FormatCheckChange.of(contract(field, false), contract(field, true)) == TURNED_ON
        assertThat(places.filterValues { !turnedOn(it) }.keys).isEmpty()
        assertThat(noFormat.filterValues { turnedOn(it) }.keys).isEmpty()
    }
}

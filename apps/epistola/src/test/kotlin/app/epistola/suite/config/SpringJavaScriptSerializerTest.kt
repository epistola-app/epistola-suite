// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.io.StringWriter

/**
 * The editors read what this serializer writes with `JSON.parse` from a
 * `<script type="application/json">` element (#1499). So the output must be valid JSON that
 * parses back to the same value, and must never let a value end that element or open an HTML
 * comment in it.
 */
class SpringJavaScriptSerializerTest {

    private val objectMapper = JsonMapper.builder().build()
    private val serializer = SpringJavaScriptSerializer(objectMapper)

    private fun serialize(value: Any?): String = StringWriter().also { serializer.serializeValue(value, it) }.toString()

    @Test
    fun `text holding markup round-trips as JSON`() {
        val value = mapOf("text" to "a <!-- b </script> c --> d & e <b>")

        val written = serialize(value)

        assertThat(objectMapper.readValue(written, Map::class.java)).isEqualTo(value)
    }

    @Test
    fun `no value can end the script element or open a comment in it`() {
        val written = serialize(listOf("<!--", "</script>", "</SCRIPT >", "<script>", "-->"))

        assertThat(written).doesNotContain("<", ">")
    }

    @Test
    fun `null is written as null`() {
        assertThat(serialize(null)).isEqualTo("null")
    }
}

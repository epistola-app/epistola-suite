// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextResource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper

/** Where a standard text reads its data from and goes back into a letter (ADR 0059), without a database. */
class StandardTextsPathsTest {
    private val json = ObjectMapper()

    private val data = mapOf(
        "case" to mapOf("name" to "Jane"),
        "decisions" to listOf(mapOf("appeal" to mapOf("name" to "Ann")), mapOf("appeal" to mapOf("name" to "Joe"), "note" to "old")),
    )

    @Test
    fun `a field of the data type is read in the list item the rich-text field is in`() {
        assertThat(StandardTexts.objectAt(data, "decisions[].appeal", "decisions[1].note")).isEqualTo(mapOf("name" to "Joe"))
        assertThat(StandardTexts.objectAt(data, "decisions[].appeal", "decisions[0].note")).isEqualTo(mapOf("name" to "Ann"))
        assertThat(StandardTexts.objectAt(data, "case", "decisions[1].note")).isEqualTo(mapOf("name" to "Jane"))
        assertThat(StandardTexts.objectAt(data, "", "decisions[1].note")).`as`("a contract based on the type").isEqualTo(data)
        assertThat(StandardTexts.objectAt(data, "decisions[].appeal", "decisions[5].note")).isNull()
    }

    @Test
    fun `a filled value replaces the one at its place, leaving the rest`() {
        val replaced = StandardTexts.replaceAt(data, StandardTexts.steps("decisions[1].note"), "new")

        assertThat(StandardTexts.steps("decisions[1].note")).containsExactly("decisions", 1, "note")
        assertThat((replaced as Map<*, *>)["decisions"]).isEqualTo(listOf(mapOf("appeal" to mapOf("name" to "Ann")), mapOf("appeal" to mapOf("name" to "Joe"), "note" to "new")))
        assertThat(data["decisions"]).`as`("the original is not changed").isEqualTo(listOf(mapOf("appeal" to mapOf("name" to "Ann")), mapOf("appeal" to mapOf("name" to "Joe"), "note" to "old")))
    }

    @Test
    fun `data names a text when a block or a mark is anywhere in it`() {
        assertThat(StandardTexts.namesAText(json.readTree("""{ "a": { "type": "doc", "content": [{ "type": "standardText", "attrs": { "text": "x" } }] } }"""))).isTrue()
        assertThat(StandardTexts.namesAText(json.readTree("""{ "a": [{ "b": { "type": "field", "attrs": { "id": "x" } } }] }"""))).isTrue()
        assertThat(StandardTexts.namesAText(json.readTree("""{ "a": { "type": "doc", "content": [{ "type": "paragraph" }] }, "type": "letter" }"""))).isFalse()
    }

    @Test
    fun `the wording of the letter's language is picked, the longer tag first, and no other language stands in`() {
        val text = TextResource("t", "T", alternatives = listOf(TextAlternative("nl", mapOf("v" to 1)), TextAlternative("nl-NL", mapOf("v" to 2)), TextAlternative("en", mapOf("v" to 3))))

        assertThat(StandardTexts.alternative(text, "nl-NL")?.language).isEqualTo("nl-NL")
        assertThat(StandardTexts.alternative(text, "nl-BE")?.language).isEqualTo("nl")
        assertThat(StandardTexts.alternative(text, "EN-us")?.language).isEqualTo("en")
        assertThat(StandardTexts.alternative(text, "de")).isNull()
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper

/** How a standard text goes into a letter's data and is found there again (ADR 0059), without a database. */
class StandardTextsPathsTest {
    private val json = ObjectMapper()

    private val data = mapOf(
        "case" to mapOf("name" to "Jane"),
        "decisions" to listOf(mapOf("appeal" to mapOf("name" to "Ann")), mapOf("appeal" to mapOf("name" to "Joe"), "note" to "old")),
    )

    @Test
    fun `a filled value replaces the one at its place, leaving the rest`() {
        val replaced = StandardTexts.replaceAt(data, StandardTexts.steps("decisions[1].note"), "new")

        assertThat(StandardTexts.steps("decisions[1].note")).containsExactly("decisions", 1, "note")
        assertThat(StandardTexts.inSchema("decisions[1].note")).isEqualTo("decisions[].note")
        assertThat((replaced as Map<*, *>)["decisions"]).isEqualTo(listOf(mapOf("appeal" to mapOf("name" to "Ann")), mapOf("appeal" to mapOf("name" to "Joe"), "note" to "new")))
        assertThat(data["decisions"]).`as`("the original is not changed").isEqualTo(listOf(mapOf("appeal" to mapOf("name" to "Ann")), mapOf("appeal" to mapOf("name" to "Joe"), "note" to "old")))
    }

    @Test
    fun `data may hold a text when a value, a blank, or a list of texts used is anywhere in it`() {
        assertThat(StandardTexts.holdsTextNodes(json.readTree("""{ "a": { "type": "doc", "content": [{ "type": "paragraph", "content": [{ "type": "value", "attrs": { "text": "x", "id": "y", "label": "Y" } }] }] } }"""))).isTrue()
        assertThat(StandardTexts.holdsTextNodes(json.readTree("""{ "a": [{ "b": { "type": "blank", "attrs": { "label": "x" } } }] }"""))).isTrue()
        assertThat(StandardTexts.holdsTextNodes(json.readTree("""{ "a": { "type": "doc", "attrs": { "texts": [{ "text": "x" }] }, "content": [] } }"""))).isTrue()
        assertThat(StandardTexts.holdsTextNodes(json.readTree("""{ "a": { "type": "doc", "content": [{ "type": "paragraph" }] }, "type": "letter" }"""))).isFalse()
    }

    @Test
    fun `a text's wording becomes blocks for the field, a value naming the text and a blank where it cannot be filled`() {
        val bold = listOf(mapOf("type" to "bold"))
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "Dear "),
                        mapOf("type" to "field", "attrs" to mapOf("id" to "name"), "marks" to bold),
                        mapOf("type" to "field", "attrs" to mapOf("id" to "title")),
                        mapOf("type" to "field", "attrs" to mapOf("id" to "reason")),
                        mapOf("type" to "field", "attrs" to mapOf("id" to "gone")),
                    ),
                ),
            ),
        )
        val statuses = listOf(
            OfferedPlaceholder("name", "Name", PlaceholderStatus.MISSING),
            OfferedPlaceholder("title", "Title", PlaceholderStatus.UNMAPPED),
            OfferedPlaceholder("reason", "Reason", PlaceholderStatus.BLANK),
        ).associateBy { it.id }

        val blocks = StandardTexts.forField(content, "upheld", "shared", statuses)

        assertThat(blocks).containsExactly(
            mapOf(
                "type" to "paragraph",
                "content" to listOf(
                    mapOf("type" to "text", "text" to "Dear "),
                    mapOf("type" to "value", "attrs" to mapOf("text" to "upheld", "catalog" to "shared", "id" to "name", "label" to "Name"), "marks" to bold),
                    mapOf("type" to "blank", "attrs" to mapOf("label" to "Title")),
                    mapOf("type" to "blank", "attrs" to mapOf("label" to "Reason")),
                    mapOf("type" to "blank", "attrs" to mapOf("label" to "gone")),
                ),
            ),
        )
    }
}

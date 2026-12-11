// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextFields
import app.epistola.catalog.protocol.TextResource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/** How a field offers texts (ADR 0059): which it names, which wording fits, and where a picked one's placeholders go. */
@Tag("unit")
class TextOfferTest {
    private fun doc(vararg nodes: Map<String, Any?>) = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to nodes.toList())))

    private fun placeholder(vararg attrs: Pair<String, String>) = mapOf("type" to "field", "attrs" to mapOf(*attrs))

    private fun text(vararg languages: String, tags: List<String> = emptyList()) = TextResource(
        key = "upheld",
        name = "Upheld",
        tags = tags,
        alternatives = languages.map { TextAlternative(it, doc(mapOf("type" to "text", "text" to it))) },
    )

    @Test
    fun `a field names a text by its key or by one of its tags`() {
        val offer = TextFields.Offer(tags = listOf("decision"), texts = listOf("plain"))

        assertThat(TextOffer.names(offer, text("nl").copy(key = "plain"))).isTrue()
        assertThat(TextOffer.names(offer, text("nl", tags = listOf("other", "decision")))).isTrue()
        assertThat(TextOffer.names(offer, text("nl", tags = listOf("other")))).isFalse()
    }

    @Test
    fun `the wording in the letter's language fits, or in a language it starts with, the longer tag first`() {
        assertThat(TextOffer.alternative(text("en", "nl"), "nl")?.language).isEqualTo("nl")
        assertThat(TextOffer.alternative(text("en", "nl"), "nl-NL")?.language).isEqualTo("nl")
        assertThat(TextOffer.alternative(text("nl", "nl-NL", "nl-BE"), "nl-nl")?.language).`as`("case aside, the longest").isEqualTo("nl-NL")
        assertThat(TextOffer.alternative(text("nl-NL"), "nl")).`as`("a narrower tag does not fit a wider letter").isNull()
        assertThat(TextOffer.alternative(text("nl"), "nld")).`as`("a prefix only at a subtag").isNull()
        assertThat(TextOffer.alternative(text("en"), "de")).`as`("no other language stands in").isNull()
    }

    @Test
    fun `a picked text's placeholders go under the field of its data type, carrying their label and value`() {
        val content = doc(
            placeholder("path" to "applicant.name", "label" to "stale", "value" to "stale"),
            placeholder("path" to "decisionDate", "format" to "d-M-yyyy"),
            placeholder("label" to "Reason"),
        )
        val known = mapOf("case.applicant.name" to TextOffer.Placeholder("case.applicant.name", "Name", "Jane"))

        val picked = TextOffer.picked(content, "case", known)

        val nodes = ((picked["content"] as List<*>).single() as Map<*, *>)["content"] as List<*>
        assertThat(nodes).containsExactly(
            placeholder("path" to "case.applicant.name", "label" to "Name", "value" to "Jane"),
            placeholder("path" to "case.decisionDate", "format" to "d-M-yyyy"),
            placeholder("label" to "Reason"),
        )
        assertThat(TextOffer.picked(content, "", emptyMap())).`as`("a contract based on the data type keeps the paths")
            .isEqualTo(doc(placeholder("path" to "applicant.name", "label" to "stale"), placeholder("path" to "decisionDate", "format" to "d-M-yyyy"), placeholder("label" to "Reason")))
    }

    @Test
    fun `a field's place in the data is written as its contract names it`() {
        assertThat(TextOffer.inSchema("decisions[12].items[0].note")).isEqualTo("decisions[].items[].note")
    }
}

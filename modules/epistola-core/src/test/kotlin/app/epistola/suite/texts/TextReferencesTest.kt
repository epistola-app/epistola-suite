// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.suite.catalog.revisions.ContentReference
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper

/**
 * A template refers to the texts its contract's offers list by key, in the catalog each source names,
 * and relocation points those keys at where the texts went (ADR 0059, rule 2; ADR 0042).
 */
class TextReferencesTest {
    private val json = JsonMapper.builder().build()

    private fun contract(sources: String) = json.readTree(
        """{ "type": "object", "properties": { "note": { "x-epistola-texts": { "sources": $sources } } } }""",
    )

    private fun sourcesOf(contract: tools.jackson.databind.JsonNode): String = contract.path("properties").path("note").path("x-epistola-texts").path("sources").toString()

    @Test
    fun `the keys a source lists are references in its catalog, and a source for every catalog names none`() {
        val references = TextReferences.inOffers(
            contract("""[{ "texts": ["own"], "tags": ["t"] }, { "catalog": "legal", "texts": ["upheld"] }, { "catalog": "*", "texts": ["anywhere"] }, { "tags": ["only"] }]"""),
        )

        assertThat(references).containsExactlyInAnyOrder(
            ContentReference(null, TextStore.TEXT, "own"),
            ContentReference("legal", TextStore.TEXT, "upheld"),
        )
    }

    @Test
    fun `a renamed text is renamed in its source`() {
        val contract = contract("""[{ "texts": ["granted", "refused"] }]""")

        val changed = TextReferences.repointOffers(contract) { if (it.key == "granted") ContentReference(null, TextStore.TEXT, "upheld") else null }

        assertThat(changed).isTrue()
        assertThat(sourcesOf(contract)).isEqualTo("""[{"texts":["refused","upheld"]}]""")
    }

    @Test
    fun `a text moved to another catalog joins a source of that catalog that lists keys, or a new one`() {
        val contract = contract("""[{ "texts": ["granted", "refused"], "tags": ["decision"] }, { "catalog": "legal", "tags": ["x"] }, { "catalog": "legal", "texts": ["kept"] }]""")

        TextReferences.repointOffers(contract) { if (it.key == "granted") ContentReference("legal", TextStore.TEXT, "granted") else null }

        assertThat(sourcesOf(contract)).isEqualTo(
            """[{"texts":["refused"],"tags":["decision"]},{"catalog":"legal","tags":["x"]},{"catalog":"legal","texts":["kept","granted"]}]""",
        )
    }

    @Test
    fun `a source left with neither keys nor tags goes, rather than taking every text`() {
        val contract = contract("""[{ "texts": ["granted"] }, { "tags": ["decision"], "texts": ["refused"] }]""")

        TextReferences.repointOffers(contract) { ContentReference("shared", TextStore.TEXT, it.key) }

        assertThat(sourcesOf(contract)).isEqualTo("""[{"tags":["decision"]},{"catalog":"shared","texts":["granted","refused"]}]""")
    }
}

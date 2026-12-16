// SPDX-FileCopyrightText: Epistola Nederland B.V.
// SPDX-License-Identifier: AGPL-3.0-only
package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextResource
import app.epistola.suite.catalog.releases.ChangeKind
import app.epistola.suite.catalog.types.ChangeContext
import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode

class TextCompatibilityTest {
    private val mapper = JsonMapper.builder().build()
    private fun schema(policy: String): ObjectNode = mapper.readTree("""{"type":"object","properties":{"note":{"${"$"}ref":"https://epistola.app/schemas/richtext-block-v2.json","x-epistola-texts":$policy}}}""") as ObjectNode
    private fun resource(vararg attrs: Map<String, Any?>) = TextResource(key = "chosen", name = "Chosen", alternatives = listOf(TextAlternative("en", mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to attrs.map { mapOf("type" to "field", "attrs" to it) }))))))
    private fun breaks(old: TextResource, new: TextResource) = TextResourceType().changes(old, new, ChangeContext.AS_STORED).any { it.kind == ChangeKind.BREAKING }

    @Test
    fun `source policies shrinking are breaking and expansions are compatible`() {
        val wide = schema("""{"sources":[{"texts":["text-one","text-two"]}]}""")
        val narrow = schema("""{"sources":[{"texts":["text-one"]}]}""")
        assertThat(SchemaCompatibilityChecker().checkCompatibility(wide, narrow).compatible).isFalse()
        assertThat(SchemaCompatibilityChecker().checkCompatibility(narrow, wide).compatible).isTrue()
    }

    @Test
    fun `placeholder identity meaning and required inputs take part in release compatibility`() {
        val blank = mapOf("id" to "reason", "label" to "Reason")
        val computed = mapOf("id" to "name", "label" to "Name", "expression" to "applicant.name", "optional" to true)
        assertThat(breaks(resource(), resource(blank))).isTrue()
        assertThat(breaks(resource(blank), resource())).isTrue()
        assertThat(breaks(resource(computed), resource(computed + ("expression" to "applicant.nickname")))).isTrue()
        assertThat(breaks(resource(computed), resource(computed + ("optional" to false)))).isTrue()
        assertThat(breaks(resource(), resource(computed))).isFalse()
        assertThat(breaks(resource(computed), resource(computed + ("label" to "Applicant") + ("format" to mapOf("type" to "uppercase"))))).isFalse()
    }
}

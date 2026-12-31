// SPDX-FileCopyrightText: Epistola Nederland B.V.
// SPDX-License-Identifier: AGPL-3.0-only
package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextDataType
import app.epistola.catalog.protocol.TextFields
import app.epistola.catalog.protocol.TextPlaceholder
import app.epistola.catalog.protocol.TextResource
import app.epistola.catalog.protocol.TextRole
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
    private fun resource(vararg placeholders: TextPlaceholder) = TextResource(
        key = "chosen",
        name = "Chosen",
        roles = mapOf("case" to TextRole("Case", TextDataType("epistola:dataType/case"))),
        placeholders = placeholders.toList(),
        alternatives = listOf(TextAlternative(mapOf(TextFields.LOCALE to "en"), mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to placeholders.map { mapOf("type" to "field", "attrs" to mapOf("id" to it.id)) }))))),
    )
    private fun breaks(old: TextResource, new: TextResource) = TextResourceType().changes(old, new, ChangeContext.AS_STORED).any { it.kind == ChangeKind.BREAKING }

    @Test
    fun `source policies shrinking are breaking and expansions are compatible`() {
        val wide = schema("""{"sources":[{"texts":["text-one","text-two"]}]}""")
        val narrow = schema("""{"sources":[{"texts":["text-one"]}]}""")
        assertThat(SchemaCompatibilityChecker().checkCompatibility(wide, narrow).compatible).isFalse()
        assertThat(SchemaCompatibilityChecker().checkCompatibility(narrow, wide).compatible).isTrue()
    }

    @Test
    fun `a role binding removed breaks the values it fills, one changed may, one added does not`() {
        val bound = schema("""{"sources":[{}],"roles":{"case":"case"}}""")
        val unbound = schema("""{"sources":[{}]}""")
        val rebound = schema("""{"sources":[{}],"roles":{"case":"appeal"}}""")
        val more = schema("""{"sources":[{}],"roles":{"case":"case","party":"party"}}""")
        val removed = SchemaCompatibilityChecker().checkCompatibility(bound, unbound)
        assertThat(removed.compatible).isFalse()
        assertThat(removed.breakingChanges.single().certain).isTrue()
        val changed = SchemaCompatibilityChecker().checkCompatibility(bound, rebound)
        assertThat(changed.breakingChanges).`as`("a value may then read data that is not there").singleElement().satisfies({ assertThat(it.certain).isFalse() })
        assertThat(SchemaCompatibilityChecker().checkCompatibility(bound, more).compatible).isTrue()
        assertThat(SchemaCompatibilityChecker().checkCompatibility(unbound, bound).compatible).isTrue()
    }

    @Test
    fun `what waiting letter data names may not go or change meaning, what is added or reworded may`() {
        val blank = TextPlaceholder("reason", "Reason")
        val computed = TextPlaceholder("name", "Name", expression = "applicant.name", optional = true, role = "case")
        assertThat(breaks(resource(), resource(blank))).`as`("added").isFalse()
        assertThat(breaks(resource(), resource(computed.copy(optional = null)))).`as`("added, and required").isFalse()
        assertThat(breaks(resource(blank), resource())).`as`("removed").isTrue()
        assertThat(breaks(resource(computed), resource(computed.copy(expression = "applicant.nickname")))).isTrue()
        assertThat(breaks(resource(computed), resource(computed.copy(optional = false)))).isTrue()
        assertThat(breaks(resource(computed), resource(computed.copy(label = "Applicant", format = mapOf("type" to "uppercase"))))).isFalse()
    }

    @Test
    fun `a role removed or retyped breaks, one added does not`() {
        val case = resource()
        assertThat(breaks(case, case.copy(roles = emptyMap()))).isTrue()
        assertThat(breaks(case, case.copy(roles = mapOf("case" to TextRole("Case", TextDataType("epistola:dataType/person")))))).isTrue()
        assertThat(breaks(case, case.copy(roles = case.roles + ("party" to TextRole("Party", TextDataType("epistola:dataType/person")))))).isFalse()
        assertThat(breaks(case, case.copy(roles = mapOf("case" to TextRole("The case", TextDataType("epistola:dataType/case")))))).`as`("relabelled").isFalse()
    }
}

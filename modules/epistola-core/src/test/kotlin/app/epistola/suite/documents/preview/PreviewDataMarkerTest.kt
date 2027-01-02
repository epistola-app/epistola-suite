// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.preview

import app.epistola.suite.templates.analysis.TemplatePathExtractor
import app.epistola.suite.templates.validation.BundledSchema
import app.epistola.suite.templates.validation.FieldView
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.templates.validation.ResolvedContract
import app.epistola.suite.templates.validation.TemplateDataAnalysis
import app.epistola.suite.templates.validation.TemplateDataAnalyzer
import app.epistola.suite.templates.validation.TemplateDataFaults
import app.epistola.suite.templates.validation.TemplateDataInvalidException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Duration

/** Which fields a refused preview names: those with a fault it was not asked to mark, and no others. */
class PreviewDataMarkerTest {
    private val objectMapper = ObjectMapper()
    private val validator = JsonSchemaValidator(objectMapper)
    private val marker = PreviewDataMarker(TemplateDataFaults(validator), TemplateDataAnalyzer(validator, objectMapper), TemplatePathExtractor())

    private fun json(text: String): ObjectNode = objectMapper.readValue(text, ObjectNode::class.java)

    private fun refusal(properties: String, data: ObjectNode, handling: PreviewDataHandling = PreviewDataHandling(markMissing = true)): TemplateDataAnalysis {
        val contract = json("""{"${'$'}schema": "https://json-schema.org/draft/2020-12/schema", "type": "object", "properties": {$properties}}""")
        val resolved = ResolvedContract(BundledSchema(contract), FieldView(contract))
        return assertThrows<TemplateDataInvalidException> { marker.marking(resolved, data, handling) { emptySet() } }.analysis
    }

    @Test
    fun `a wrong value is named, what is marked as missing beside it is not`() {
        val analysis = refusal(
            """"lines": {"type": "array", "items": {"type": "object", "properties": {"price": {"type": "number"}, "name": {"type": "string", "minLength": 1}}, "required": ["price"]}}""",
            json("""{"lines": [{"price": "x", "name": ""}, {"name": "b"}, {"price": 1, "name": 5}]}"""),
        )

        assertThat(analysis.invalidFields.map { it.path }).containsExactlyInAnyOrder("/lines/0/price", "/lines/2/name")
        assertThat(analysis.missingFields).isEmpty()
    }

    @Test
    fun `a member that is not allowed is named at the value around it, the nearest one`() {
        val analysis = refusal(
            """"a": {"type": "object", "maxProperties": 1, "properties": {"b": {"type": "object", "properties": {"c": {"type": "string"}}, "additionalProperties": false}}}""",
            json("""{"a": {"b": {"c": "x", "other": 1}}}"""),
        )

        assertThat(analysis.invalidFields.map { it.path }).containsExactly("/a/b")
    }

    @Test
    fun `a path that only starts with the same letters is another field`() {
        val analysis = refusal(
            """"line": {"type": "string"}, "lines": {"type": "string", "minLength": 1}""",
            json("""{"line": 5, "lines": ""}"""),
        )

        assertThat(analysis.invalidFields.map { it.path }).containsExactly("/line")
    }

    @Test
    fun `a long list with a wrong value in every item is refused naming each, in time that grows with the list`() {
        val data = objectMapper.createObjectNode().also { root -> root.putArray("l").let { list -> repeat(ITEMS) { list.add("x") } } }

        val analysis = bounded { refusal(""""l": {"type": "array", "items": {"type": "integer"}}""", data) }

        assertThat(analysis.invalidFields).hasSize(ITEMS)
    }

    private fun <T> bounded(block: () -> T): T = assertTimeoutPreemptively(Duration.ofSeconds(10), block)

    private companion object {
        /** Under half a megabyte of data; comparing every fault with every field takes far past the bound. */
        const val ITEMS = 60_000
    }
}

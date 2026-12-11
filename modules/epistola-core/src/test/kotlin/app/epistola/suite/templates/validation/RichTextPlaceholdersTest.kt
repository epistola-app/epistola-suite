// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.validation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * Data whose rich text has a placeholder naming a path that is not a simple field of the contract the
 * rich-text field can reach is refused (ADR 0059, "What is checked").
 */
@Tag("unit")
class RichTextPlaceholdersTest {
    private val objectMapper = ObjectMapper()
    private val validator = JsonSchemaValidator(objectMapper)

    private val contract = objectMapper.readTree(
        """
        {
          "type": "object",
          "properties": {
            "applicant": { "type": "object", "properties": { "name": { "type": "string" } } },
            "decisions": {
              "type": "array",
              "items": {
                "type": "object",
                "properties": {
                  "term": { "type": "string" },
                  "note": { "${"$"}ref": "https://epistola.app/schemas/richtext-block-v2.json" }
                }
              }
            },
            "letters": { "type": "array", "items": { "type": "object", "properties": { "salutation": { "type": "string" } } } }
          }
        }
        """.trimIndent(),
    ) as ObjectNode

    private fun note(path: String) = """
        { "type": "doc", "content": [ { "type": "paragraph", "content": [
          { "type": "text", "text": "Dear " }, { "type": "field", "attrs": { "path": "$path" } },
          { "type": "field", "attrs": { "label": "Reason" } }
        ] } ] }
    """.trimIndent()

    private fun data(vararg paths: String) = objectMapper.readTree(
        """{ "decisions": [ ${paths.joinToString { """{ "note": ${note(it)} }""" }} ] }""",
    ) as ObjectNode

    @Test
    fun `a placeholder naming a field the rich text can reach is accepted, and a blank`() {
        assertThat(validator.validate(contract, data("applicant.name", "decisions[].term"))).isEmpty()
    }

    @Test
    fun `a placeholder naming no simple field, or one in another list, is refused at its place`() {
        val errors = validator.validate(contract, data("applicant.name", "salary", "applicant", "letters[].salutation"))

        assertThat(errors).containsExactly(
            ValidationError("'salary' is not a field of this data contract that this rich text can use", "$.decisions[1].note"),
            ValidationError("'applicant' is not a field of this data contract that this rich text can use", "$.decisions[2].note"),
            ValidationError("'letters[].salutation' is not a field of this data contract that this rich text can use", "$.decisions[3].note"),
        )
    }

    @Test
    fun `the detailed check names the place as a JSON Pointer`() {
        val violations = validator.validateDetailed(contract, data("salary"))

        assertThat(violations).singleElement().satisfies({
            assertThat(it.keyword).isEqualTo("placeholder")
            assertThat(it.pointer).isEqualTo("/decisions/0/note")
        })
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.validation

import app.epistola.generation.marking.DataFault
import app.epistola.generation.marking.DataFault.Kind.INVALID
import app.epistola.generation.marking.DataFault.Kind.MISSING
import app.epistola.generation.marking.DataFault.Lacking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/** The table of what is missing and what is invalid in contract ADR 0013. */
class TemplateDataFaultsTest {
    private val objectMapper = ObjectMapper()
    private val validator = JsonSchemaValidator(objectMapper)

    private fun json(text: String): ObjectNode = objectMapper.readValue(text, ObjectNode::class.java)

    private fun faults(properties: String, data: String, rest: String = "", dialect: String = DRAFT_7, checkFormats: Boolean = true): List<DataFault> {
        val contract = json("""{"${'$'}schema": "$dialect", "type": "object", "properties": {$properties}$rest}""").let { ResolvedContract(BundledSchema(it, checkFormats), FieldView(it)) }
        return TemplateDataFaults(validator).find(contract, validator.applyDefaults(contract.fields, json(data)))
    }

    private fun missing(pointer: String, lacking: Lacking? = null) = DataFault(pointer, MISSING, lacking)
    private fun invalid(pointer: String) = DataFault(pointer, INVALID)

    @Test
    fun `a required member without a value is missing, unless it has a default`() {
        val properties = """"a": {"type": "string"}, "b": {"type": "string", "default": "x"}, "c": {"type": "string"}"""
        assertThat(faults(properties, "{}", """, "required": ["a", "b"]""")).containsExactly(missing("/a"))
    }

    @Test
    fun `a required member of an optional object is missing only when the object is there`() {
        val properties = """"o": {"type": "object", "properties": {"n": {"type": "string"}}, "required": ["n"]}"""
        assertThat(faults(properties, "{}")).isEmpty()
        assertThat(faults(properties, """{"o": {}}""")).containsExactly(missing("/o/n"))
    }

    @Test
    fun `an empty value the contract refuses is missing, whichever rule refuses it`() {
        val properties = """"n": {"type": "integer"}, "t": {"type": "string", "minLength": 2}, "d": {"type": "string", "format": "date"}, "e": {"enum": ["a"]}, "num": {"type": "number"}"""
        assertThat(faults(properties, """{"n": null, "t": "", "d": "", "e": null, "num": ""}"""))
            .containsExactlyInAnyOrder(missing("/n"), missing("/t"), missing("/d"), missing("/e"), missing("/num"))
    }

    @Test
    fun `an empty value the contract allows is neither`() {
        assertThat(faults(""""n": {"type": ["integer", "null"]}, "t": {"type": "string"}, "l": {"type": "array"}""", """{"n": null, "t": "", "l": []}""")).isEmpty()
    }

    @Test
    fun `too few entries are missing, with how many items`() {
        val properties = """"l": {"type": "array", "minItems": 3}, "none": {"type": "array", "minItems": 2}, "o": {"type": "object", "minProperties": 2}"""
        assertThat(faults(properties, """{"l": [1], "o": {"a": 1}}""", ""","required": ["none"]"""))
            .containsExactlyInAnyOrder(missing("/l", Lacking.Items(2)), missing("/none", Lacking.Items(2)), missing("/o", Lacking.Members))
    }

    @Test
    fun `a supplied value that breaks the contract is invalid`() {
        val properties = """"type": {"type": "number"}, "format": {"type": "string", "format": "date"}, "range": {"type": "number", "minimum": 1}, "enum": {"enum": ["a"]}, "short": {"type": "string", "minLength": 3}, "many": {"type": "array", "maxItems": 1}, "not": {"not": {"const": 1}}"""
        assertThat(faults(properties, """{"type": "x", "format": "31/12/2024", "range": 0, "enum": "b", "short": "x", "many": [1, 2], "not": 1}"""))
            .containsExactlyInAnyOrder(invalid("/type"), invalid("/format"), invalid("/range"), invalid("/enum"), invalid("/short"), invalid("/many"), invalid("/not"))
    }

    @Test
    fun `a member the contract does not allow is invalid where it is`() {
        assertThat(faults("", """{"extra/one": 1}""", ""","additionalProperties": false""")).containsExactly(invalid("/extra~1one"))
    }

    @Test
    fun `a rule that depends on other data asks for what is absent`() {
        assertThat(faults("", """{"a": 1, "b": 2}""", ""","dependentRequired": {"a": ["b", "c"]}""", DRAFT_2020)).containsExactly(missing("/c"))
        assertThat(faults("", """{"a": 1, "b": 2}""", ""","dependencies": {"a": ["b", "c"]}""")).containsExactly(missing("/c"))
        val conditional = ""","if": {"properties": {"m": {"const": true}}, "required": ["m"]}, "then": {"required": ["p"], "properties": {"q": {"type": "number"}}}"""
        assertThat(faults("", """{"m": true, "q": "x"}""", conditional)).containsExactlyInAnyOrder(missing("/p"), invalid("/q"))
    }

    @Test
    fun `a choice is missing data when more data would satisfy an option`() {
        val item = """{"oneOf": [{"required": ["x"], "properties": {"kind": {"const": "a"}}}, {"required": ["y"], "properties": {"kind": {"const": "b"}}}]}"""
        assertThat(faults(""""items": {"type": "array", "items": $item}""", """{"items": [{"kind": "a"}, {"kind": "b"}, {"kind": "c"}, {"kind": "a", "x": 1}]}"""))
            .contains(missing("/items/0/x"), missing("/items/1/y"), invalid("/items/2/kind"))
            .noneMatch { it.pointer.startsWith("/items/3") }
    }

    @Test
    fun `a nullable object is judged as the object, not as a wrong null`() {
        val properties = """"o": {"anyOf": [{"type": "null"}, {"type": "object", "properties": {"n": {"type": "string"}, "p": {"type": "number"}}, "required": ["n"]}]}"""
        assertThat(faults(properties, """{"o": {}}""")).containsExactly(missing("/o/n"))
        assertThat(faults(properties, """{"o": {"n": 1, "p": "x"}}""")).containsExactlyInAnyOrder(invalid("/o/n"), invalid("/o/p"))
    }

    @Test
    fun `data that satisfies more options than it may is invalid`() {
        assertThat(faults(""""a": {"oneOf": [{"type": "number"}, {"minimum": 1}]}""", """{"a": 5}""")).containsExactly(invalid("/a"))
    }

    @Test
    fun `a format is judged as generation judges it, so not when the template leaves formats unchecked`() {
        assertThat(faults(""""d": {"type": "string", "format": "date"}""", """{"d": "31/12/2024"}""", checkFormats = false)).isEmpty()
    }

    private companion object {
        const val DRAFT_7 = "http://json-schema.org/draft-07/schema#"
        const val DRAFT_2020 = "https://json-schema.org/draft/2020-12/schema"
    }

    @Test
    fun `data that satisfies too many options is invalid, whatever the other options lack`() {
        val choice = """"a": {"oneOf": [{"required": ["x"]}, {"type": "object"}, {"minProperties": 0}]}"""
        assertThat(faults(choice, """{"a": {}}""")).containsExactly(invalid("/a"))
    }

    @Test
    fun `older dependencies name what they ask for wherever the rule stands`() {
        val rule = """{"dependencies": {"partner": ["partnerName"]}}"""
        val data = """{"partner": true, "name": "Ann"}"""
        for (rest in listOf(
            """, "allOf": [$rule]""",
            """, "if": {"required": ["name"]}, "then": $rule""",
            """, "anyOf": [$rule]""",
            """, "definitions": {"rule": $rule}, "allOf": [{"${'$'}ref": "#/definitions/rule"}]""",
        )) {
            assertThat(faults(""""name": {}""", data, rest)).`as`(rest).containsExactly(missing("/partnerName"))
        }
    }

    @Test
    fun `each of the additional items of a tuple is judged by itself`() {
        val tuple = """"l": {"type": "array", "items": [{"type": "string"}], "additionalItems": {"oneOf": [
            {"required": ["k", "a"], "properties": {"k": {"const": "A"}}}, {"required": ["k", "b"], "properties": {"k": {"const": "B"}}}]}}"""
        assertThat(faults(tuple, """{"l": ["x", {"k": "A"}, {"k": "B"}]}""")).containsExactlyInAnyOrder(missing("/l/1/a"), missing("/l/2/b"))
    }
}

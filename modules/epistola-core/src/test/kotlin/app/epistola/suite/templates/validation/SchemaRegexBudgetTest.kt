// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.validation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Duration

/**
 * A data contract's `pattern` and `patternProperties` are author-supplied regular expressions,
 * evaluated against defaults, examples and request data. A pattern with catastrophic
 * backtracking must not hold the thread: evaluation is bounded and reported as invalid.
 *
 * Unbounded, `^(a|aa){0,10000}$` against 40 `a`s and a `!` runs for tens of seconds on JDK 25 and
 * grows about sevenfold with every four more characters.
 */
class SchemaRegexBudgetTest {
    private val objectMapper = ObjectMapper()
    private val validator = JsonSchemaValidator(objectMapper)

    private val catastrophic = "^(a|aa){0,10000}$"
    private val attack = "a".repeat(40) + "!"

    @Test
    fun `a backtracking pattern checked against its default is refused within the budget`() {
        val schema = schema(
            """{"type":"object","properties":{"x":{"type":"string","pattern":"$catastrophic","default":"$attack"}}}""",
        )

        val result = bounded { validator.validateDataContractSchema(schema) }

        assertThat(result).isInstanceOf(SchemaValidationResult.Invalid::class.java)
        assertThat((result as SchemaValidationResult.Invalid).message).contains("too expensive")
    }

    @Test
    fun `data checked against a backtracking pattern fails validation within the budget`() {
        val schema = schema("""{"type":"object","properties":{"x":{"type":"string","pattern":"$catastrophic"}}}""")

        val errors = bounded { validator.validate(schema, data("""{"x":"$attack"}""")) }

        assertThat(errors).singleElement().satisfies({ assertThat(it.message).contains("too expensive") })
    }

    @Test
    fun `detailed validation of a backtracking pattern fails within the budget`() {
        val schema = schema("""{"type":"object","properties":{"x":{"type":"string","pattern":"$catastrophic"}}}""")

        val violations = bounded { validator.validateDetailed(schema, data("""{"x":"$attack"}""")) }

        assertThat(violations).singleElement().satisfies({ assertThat(it.keyword).isEqualTo("pattern") })
    }

    @Test
    fun `a backtracking patternProperties key fails within the budget`() {
        val schema = schema("""{"type":"object","patternProperties":{"$catastrophic":{"type":"string"}}}""")

        val errors = bounded { validator.validate(schema, data("""{"$attack":"v"}""")) }

        assertThat(errors).singleElement().satisfies({ assertThat(it.message).contains("too expensive") })
    }

    @Test
    fun `the budget is shared by every string in one validation`() {
        val schema = schema(
            """{"type":"object","properties":{"xs":{"type":"array","items":{"type":"string","pattern":"^(a|aa){0,10000}$"}}}}""",
        )
        // Each item alone stays under the budget; together they would run for minutes.
        val item = "\"" + "a".repeat(26) + "!\""
        val items = List(2_000) { item }.joinToString(",")

        val errors = bounded { validator.validate(schema, data("""{"xs":[$items]}""")) }

        assertThat(errors).isNotEmpty
        assertThat(errors.last().message).contains("too expensive")
    }

    @Test
    fun `ordinary patterns still accept and reject as before`() {
        val schema = schema(
            """{"type":"object","properties":{"email":{"type":"string","pattern":"^[^@\\s]+@[^@\\s]+\\.[a-z]{2,}$"}}}""",
        )

        assertThat(validator.validate(schema, data("""{"email":"someone@example.com"}"""))).isEmpty()
        assertThat(validator.validate(schema, data("""{"email":"not an email"}""")))
            .singleElement().satisfies({ assertThat(it.message).doesNotContain("too expensive") })
    }

    @Test
    fun `a linear pattern over a long value stays within the budget`() {
        val schema = schema("""{"type":"object","properties":{"text":{"type":"string","pattern":"^[A-Za-z ]*$"}}}""")
        val long = "word ".repeat(200_000)

        assertThat(bounded { validator.validate(schema, data("""{"text":"$long"}""")) }).isEmpty()
    }

    @Test
    fun `dollar anchors keep their JSON Schema meaning`() {
        // ECMA-262 `$` does not match before a trailing newline, unlike java.util.regex.
        val schema = schema("""{"type":"object","properties":{"x":{"type":"string","pattern":"^abc$"}}}""")

        assertThat(validator.validate(schema, data("""{"x":"abc\n"}"""))).hasSize(1)
    }

    private fun <T> bounded(block: () -> T): T = assertTimeoutPreemptively(Duration.ofSeconds(5), block)

    private fun schema(json: String): ObjectNode = objectMapper.readTree(json) as ObjectNode

    private fun data(json: String): ObjectNode = objectMapper.readTree(json) as ObjectNode
}

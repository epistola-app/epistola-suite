// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker.BreakingChange
import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker.BreakingChangeType
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.templates.validation.applyDefaults
import app.epistola.suite.templates.validation.validate
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode
import java.io.File

/**
 * [SchemaCompatibilityChecker] measured against the JSON Schema validator itself. Every ordered pair
 * of schemas from [entries] is compared in every [Position], and every value of [values] is
 * validated against both, defaults filled in first as generation does:
 *
 * - **Sound**: data the old schema accepts and the new one refuses proves the change breaking, so
 *   the checker must report at least one breaking change. A value in a field the new schema names
 *   and the old one did not, where the old one said nothing about fields it does not name, proves
 *   nothing: such a field was never promised ([promised]).
 * - **Exact**: when no such data exists among the values, every change the checker reports must be
 *   one it marks as not certain (a pattern, a format, a keyword it does not compare) or a removed
 *   field, which is breaking by policy (the template no longer reads it) rather than by validation.
 *
 * A failure lists the first pairs, each with a witness; the whole list is written to
 * `build/reports/schema-compatibility-oracle.txt`.
 */
class SchemaCompatibilityOracleTest {

    private val json = ObjectMapper()
    private val validator = JsonSchemaValidator(json)
    private val checker = SchemaCompatibilityChecker()

    /** A field's schema, and the `$defs` the contract holds beside it. */
    private data class Entry(val field: String, val defs: String = "{}")

    private val entries: List<Entry> = listOf(
        // Untyped and boolean schemas
        "{}", "true", "false",
        // Types, null among them
        """{"type":"string"}""", """{"type":"integer"}""", """{"type":"number"}""", """{"type":"boolean"}""", """{"type":"null"}""",
        """{"type":["string","null"]}""", """{"type":["integer","null"]}""", """{"type":["number","null"]}""", """{"type":["boolean","null"]}""",
        """{"type":["string","integer"]}""",
        """{"type":"string","default":"red"}""",
        // Text rules
        """{"type":"string","minLength":1}""", """{"type":"string","minLength":3}""", """{"type":"string","maxLength":3}""", """{"type":"string","maxLength":10}""",
        """{"type":"string","pattern":"^[A-Z]{2}-\\d{4}-\\d{4}$"}""", """{"type":"string","pattern":"^[A-Za-z]{2}-\\d{4}-\\d{4}$"}""",
        """{"type":"string","format":"email"}""", """{"type":"string","format":"uuid"}""", """{"type":"string","format":"date"}""",
        // Allowed and fixed values
        """{"type":"string","enum":["red","blue"]}""", """{"type":"string","enum":["red","blue","green"]}""", """{"type":"string","enum":["red"]}""",
        """{"type":"string","const":"red"}""", """{"type":["string","null"],"enum":["red","blue",null]}""", """{"type":["string","null"],"enum":["red","blue"]}""",
        """{"enum":["red",1]}""", """{"const":"red"}""", """{"type":"string","enum":["red","blue"],"maxLength":3}""",
        """{"type":"integer","enum":[1,2]}""", """{"type":"integer","enum":[1]}""",
        // Numbers
        """{"type":"number","minimum":0}""", """{"type":"number","minimum":1}""", """{"type":"number","exclusiveMinimum":0}""",
        """{"type":"number","maximum":100}""", """{"type":"number","maximum":50}""", """{"type":"number","exclusiveMaximum":100}""",
        """{"type":"integer","minimum":0}""", """{"type":"integer","exclusiveMinimum":-1}""", """{"type":"integer","minimum":18}""",
        """{"type":"integer","maximum":100}""", """{"type":"integer","exclusiveMaximum":101}""",
        """{"type":"number","multipleOf":0.5}""", """{"type":"number","multipleOf":1}""", """{"type":"integer","multipleOf":1}""",
        """{"type":"integer","multipleOf":2}""", """{"type":"integer","multipleOf":4}""", """{"type":"integer","multipleOf":3}""",
        """{"minimum":0}""",
        // Lists
        """{"type":"array"}""", """{"type":"array","items":{"type":"string"}}""", """{"type":"array","items":{"type":"integer"}}""",
        """{"type":"array","items":{"type":["string","null"]}}""", """{"type":"array","items":{"type":"string","maxLength":3}}""", """{"type":"array","items":false}""",
        """{"type":"array","minItems":1}""", """{"type":"array","maxItems":1}""", """{"type":"array","uniqueItems":true}""", """{"type":"array","uniqueItems":false}""",
        """{"type":"array","items":{"type":"string"},"uniqueItems":true}""",
        // Objects
        """{"type":"object"}""", """{"type":"object","properties":{"a":{"type":"string"}}}""", """{"type":"object","properties":{"a":{"type":"integer"}}}""",
        """{"type":"object","properties":{"a":{"type":"string"}},"required":["a"]}""",
        """{"type":"object","properties":{"a":{"type":"string","default":"x"}},"required":["a"]}""",
        """{"type":"object","properties":{"a":{"type":"string"}},"additionalProperties":false}""",
        """{"type":"object","additionalProperties":{"type":"string"}}""", """{"type":"object","additionalProperties":{"type":"boolean"}}""",
        """{"type":"object","additionalProperties":true}""", """{"type":"object","additionalProperties":false}""",
        """{"type":"object","minProperties":1}""", """{"type":"object","maxProperties":1}""",
        """{"type":"object","propertyNames":{"maxLength":1}}""", """{"type":"object","dependentRequired":{"a":["b"]}}""",
        // Compositions and conditionals
        """{"anyOf":[{"type":"string"},{"type":"integer"}]}""", """{"anyOf":[{"type":"string"}]}""", """{"oneOf":[{"type":"string"},{"type":"boolean"}]}""",
        """{"allOf":[{"type":"string"},{"maxLength":3}]}""", """{"not":{"type":"string"}}""",
        """{"type":"string","if":{"minLength":3},"then":{"pattern":"^r"}}""",
    ).map { Entry(it) } + listOf(
        // References, the definition changing under the same reference
        Entry("""{"${'$'}ref":"#/${'$'}defs/code"}""", """{"code":{"type":"string"}}"""),
        Entry("""{"${'$'}ref":"#/${'$'}defs/code"}""", """{"code":{"type":"string","maxLength":3}}"""),
        Entry("""{"${'$'}ref":"#/${'$'}defs/code"}""", """{"code":{"type":"integer"}}"""),
        Entry("""{"${'$'}ref":"#/${'$'}defs/codes"}""", """{"codes":{"type":"array","items":{"${'$'}ref":"#/${'$'}defs/code"}},"code":{"type":"string"}}"""),
        Entry("""{"${'$'}ref":"#/${'$'}defs/codes"}""", """{"codes":{"type":"array","items":{"${'$'}ref":"#/${'$'}defs/code"}},"code":{"type":"string","maxLength":3}}"""),
        // A recursive definition, before and after it closes
        Entry("""{"${'$'}ref":"#/${'$'}defs/node"}""", """{"node":{"type":"object","properties":{"a":{"${'$'}ref":"#/${'$'}defs/node"}}}}"""),
        Entry("""{"${'$'}ref":"#/${'$'}defs/node"}""", """{"node":{"type":"object","properties":{"a":{"${'$'}ref":"#/${'$'}defs/node"}},"additionalProperties":false}}"""),
        // The same reference behind a keyword the check does not compare, the definition changing
        Entry("""{"anyOf":[{"${'$'}ref":"#/${'$'}defs/code"},{"type":"boolean"}]}""", """{"code":{"type":"string"}}"""),
        Entry("""{"anyOf":[{"${'$'}ref":"#/${'$'}defs/code"},{"type":"boolean"}]}""", """{"code":{"type":"string","maxLength":3}}"""),
        Entry("""{"oneOf":[{"${'$'}ref":"#/${'$'}defs/code"},{"type":"boolean"}]}""", """{"code":{"type":"string"}}"""),
        Entry("""{"oneOf":[{"${'$'}ref":"#/${'$'}defs/code"},{"type":"boolean"}]}""", """{"code":{"type":"integer"}}"""),
        Entry("""{"type":"object","patternProperties":{"^a":{"${'$'}ref":"#/${'$'}defs/code"}}}""", """{"code":{"type":"string"}}"""),
        Entry("""{"type":"object","patternProperties":{"^a":{"${'$'}ref":"#/${'$'}defs/code"}}}""", """{"code":{"type":"integer"}}"""),
        Entry("""{"${'$'}ref":"#/${'$'}defs/a%20code"}""", """{"a code":{"type":"string"}}"""),
        Entry("""{"${'$'}ref":"#/${'$'}defs/a%20code"}""", """{"a code":{"type":"string","maxLength":3}}"""),
        Entry("""{"${'$'}ref":"#code"}""", """{"code":{"${'$'}anchor":"code","type":"string"}}"""),
        Entry("""{"${'$'}ref":"#code"}""", """{"code":{"${'$'}anchor":"code","type":"string","maxLength":3}}"""),
        // What a keyword let through beside a rule for the rest, with it and without
        Entry("""{"type":"object","patternProperties":{"^a":{"type":"integer"}},"additionalProperties":{"type":"boolean"}}"""),
        Entry("""{"type":"object","patternProperties":{"^a":{"type":"integer"}},"additionalProperties":false}"""),
        Entry("""{"type":"array","prefixItems":[{"type":"integer"}],"items":{"type":"string"}}"""),
        Entry("""{"type":"array","prefixItems":[{"type":"string"}],"items":false}"""),
        Entry("""{"type":"object","anyOf":[{"properties":{"a":{"type":"string"}}}],"unevaluatedProperties":false}"""),
        Entry("""{"type":"object","unevaluatedProperties":false}"""),
        Entry("""{"type":"object","additionalProperties":true,"unevaluatedProperties":false}"""),
        Entry("""{"type":"array","contains":{"type":"integer"},"minContains":0}"""),
        Entry("""{"type":"array","contains":{"type":"integer"}}"""),
    )

    private val values: List<JsonNode> = listOf(
        "\"\"", "\"a\"", "\"ab\"", "\"abc\"", "\"red\"", "\"blue\"", "\"green\"", "\"rose\"", "\"abcdefghij\"", "\"abcdefghijk\"",
        "\"AB-2026-0001\"", "\"ab-2026-0001\"", "\"x@example.com\"", "\"550e8400-e29b-41d4-a716-446655440000\"", "\"2026-01-31\"", "\"null\"", "\"1\"",
        "-1", "-0.5", "0", "0.25", "0.5", "1", "1.25", "1.5", "2", "3", "4", "6", "17", "18", "50", "51", "100", "101",
        "true", "false", "null",
        "[]", "[\"a\"]", "[\"a\",\"a\"]", "[\"a\",\"b\"]", "[1]", "[1,1]", "[null]", "[\"abcd\"]",
        "{}", "{\"a\":\"x\"}", "{\"a\":1}", "{\"a\":true}", "{\"a\":{}}", "{\"b\":true}", "{\"a\":\"x\",\"b\":true}", "{\"a\":1,\"b\":true}", "{\"a\":true,\"b\":false}", "{\"a\":{},\"b\":true}",
        "{\"a\":\"x\",\"c\":\"y\"}", "{\"ab\":true}", "{\"a\":{\"a\":{}}}", "{\"a\":{\"b\":true}}",
    ).map { json.readTree(it) }

    /** Where in a contract a field schema sits, and the data that exercises it there. */
    private enum class Position { DATA, FIELD, REQUIRED_FIELD, MEMBER, REQUIRED_MEMBER, ITEMS }

    private fun contract(entry: Entry, position: Position): ObjectNode {
        val f = entry.field
        val body = when (position) {
            Position.DATA -> return json.readValue(
                if (f == "true") {
                    "{}"
                } else if (f == "false") {
                    """{"not":{}}"""
                } else {
                    f
                },
                ObjectNode::class.java,
            )
                .also { it.set("\$defs", json.readTree(entry.defs)) }

            Position.FIELD -> """"properties":{"f":$f}"""

            Position.REQUIRED_FIELD -> """"properties":{"f":$f},"required":["f"]"""

            Position.MEMBER -> """"properties":{"o":{"type":"object","properties":{"f":$f}}},"required":["o"]"""

            Position.REQUIRED_MEMBER -> """"properties":{"o":{"type":"object","properties":{"f":$f},"required":["f"]}},"required":["o"]"""

            Position.ITEMS -> """"properties":{"l":{"type":"array","items":$f}},"required":["l"]"""
        }
        return json.readValue("""{"type":"object",$body,"${'$'}defs":${entry.defs}}""", ObjectNode::class.java)
    }

    private fun samples(position: Position): List<ObjectNode> {
        fun obj(vararg pairs: Pair<String, JsonNode>) = json.createObjectNode().apply { pairs.forEach { (k, v) -> set(k, v) } }
        return when (position) {
            Position.DATA -> values.filterIsInstance<ObjectNode>()

            Position.FIELD, Position.REQUIRED_FIELD -> listOf(obj()) + values.map { obj("f" to it) }

            Position.MEMBER, Position.REQUIRED_MEMBER -> listOf(obj("o" to obj())) + values.map { obj("o" to obj("f" to it)) }

            Position.ITEMS -> listOf(obj("l" to json.createArrayNode())) +
                values.map { obj("l" to json.createArrayNode().add(it)) } +
                values.map { obj("l" to json.createArrayNode().add(it).add(it)) }
        }
    }

    private val validity = HashMap<Pair<String, String>, Boolean>()

    private fun accepts(contract: ObjectNode, data: ObjectNode): Boolean = validity.getOrPut(contract.toString() to data.toString()) {
        validator.validate(contract, validator.applyDefaults(contract, data)).isEmpty()
    }

    @Test
    fun `the checker reports every change that rejects accepted data, and only those`() {
        val unsound = mutableListOf<String>()
        val inexact = mutableListOf<String>()
        val cautious = mutableListOf<String>()
        var pairs = 0
        for (position in Position.entries) {
            val samples = samples(position)
            for (old in entries) {
                val oldContract = contract(old, position)
                val oldAccepted = samples.filter { accepts(oldContract, it) }
                for (new in entries) {
                    if (old == new) continue
                    pairs++
                    val newContract = contract(new, position)
                    val witness = oldAccepted.firstOrNull { !accepts(newContract, it) && !accepts(newContract, promised(it, oldContract, newContract, oldContract, newContract) as ObjectNode) }
                    val changes = checker.checkCompatibility(oldContract, newContract).breakingChanges
                    val pair = "$position ${old.field}${defsOf(old)} -> ${new.field}${defsOf(new)}"
                    if (witness != null && changes.isEmpty()) {
                        unsound += "$pair: reports nothing, but refuses $witness"
                    }
                    if (witness == null && changes.any { it.type != BreakingChangeType.FIELD_REMOVED && certain(it) }) {
                        inexact += "$pair: no accepted data is refused, but reports ${changes.map { it.description }}"
                    } else if (witness == null && changes.any { it.type != BreakingChangeType.FIELD_REMOVED }) {
                        cautious += "$pair: reports, as not certain, ${changes.map { it.description }}"
                    }
                }
            }
        }

        // The full lists, for reading a failure: build/reports/schema-compatibility-oracle.txt
        File("build/reports").mkdirs()
        File("build/reports/schema-compatibility-oracle.txt").writeText(
            "pairs: $pairs\n\nunsound (${unsound.size}):\n${unsound.joinToString("\n")}\n\ninexact (${inexact.size}):\n${inexact.joinToString("\n")}\n" +
                "\nnot certain, and no accepted data is refused (${cautious.size}):\n${cautious.joinToString("\n")}\n",
        )
        assertThat(pairs).isGreaterThan(40_000)
        assertThat(unsound.size)
            .withFailMessage { "${unsound.size} changes break data but are not reported, such as:\n${unsound.take(25).joinToString("\n")}" }
            .isZero()
        assertThat(inexact.size)
            .withFailMessage { "${inexact.size} changes are reported as breaking but refuse no accepted data, such as:\n${inexact.take(25).joinToString("\n")}" }
            .isZero()
    }

    private fun defsOf(entry: Entry) = if (entry.defs == "{}") "" else " with ${entry.defs}"

    private fun certain(change: BreakingChange): Boolean = change.certain

    /**
     * What of [data] the old contract promised to accept: [data] without the fields [new] names and
     * [old] did not where [old] says nothing about the fields it does not name. Walks `properties`
     * and `items`, and the local `$ref`s, as the entries use them.
     */
    private fun promised(data: JsonNode, oldNode: JsonNode?, newNode: JsonNode?, oldRoot: ObjectNode, newRoot: ObjectNode): JsonNode {
        fun resolve(node: JsonNode?, root: ObjectNode): JsonNode? = node?.get("\$ref")?.takeIf { it.isString && it.asString().startsWith("#/") }?.let { root.at(it.asString().removePrefix("#")) } ?: node
        val old = resolve(oldNode, oldRoot)
        val new = resolve(newNode, newRoot)
        if (old !is ObjectNode || new !is ObjectNode) return data
        return when (data) {
            is ObjectNode -> {
                val oldProperties = old.get("properties") as? ObjectNode
                val newProperties = new.get("properties") as? ObjectNode
                val oldOthers = old.get("additionalProperties")
                val open = oldOthers == null || (oldOthers.isBoolean && oldOthers.asBoolean())
                json.createObjectNode().also { result ->
                    for ((name, value) in data.properties()) {
                        if (open && oldProperties?.has(name) != true && newProperties?.has(name) == true) continue
                        result.set(name, promised(value, oldProperties?.get(name) ?: oldOthers, newProperties?.get(name) ?: new.get("additionalProperties"), oldRoot, newRoot))
                    }
                }
            }

            is ArrayNode -> json.createArrayNode().also { result -> data.forEach { result.add(promised(it, old.get("items"), new.get("items"), oldRoot, newRoot)) } }

            else -> data
        }
    }
}

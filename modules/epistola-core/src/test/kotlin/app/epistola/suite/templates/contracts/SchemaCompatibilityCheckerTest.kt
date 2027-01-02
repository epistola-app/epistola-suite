// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker.BreakingChangeType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Duration

class SchemaCompatibilityCheckerTest {

    private lateinit var checker: SchemaCompatibilityChecker
    private lateinit var objectMapper: ObjectMapper

    @BeforeEach
    fun setUp() {
        checker = SchemaCompatibilityChecker()
        objectMapper = ObjectMapper()
    }

    private fun schema(json: String): ObjectNode = objectMapper.readValue(json, ObjectNode::class.java)

    @Nested
    inner class NullHandling {
        @Test
        fun `both null is compatible`() {
            val result = checker.checkCompatibility(null, null)
            assertThat(result.compatible).isTrue()
        }

        @Test
        fun `adding a schema where there was none is breaking, as a release reads it`() {
            val result = checker.checkCompatibility(null, schema("""{"type":"object","properties":{"name":{"type":"string"}}}"""))
            assertThat(result.breakingChanges.map { it.description }).containsExactly("A data contract was added, which rejects input accepted before")
        }

        @Test
        fun `removing the schema entirely accepts any input, as a release reads it`() {
            val result = checker.checkCompatibility(schema("""{"type":"object","properties":{"name":{"type":"string"}}}"""), null)
            assertThat(result.compatible).isTrue()
        }
    }

    @Nested
    inner class FieldChanges {
        @Test
        fun `adding optional field is compatible`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string"}}}""")
            val new = schema("""{"type":"object","properties":{"name":{"type":"string"},"age":{"type":"integer"}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isTrue()
        }

        @Test
        fun `removing field is breaking`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string"},"age":{"type":"integer"}}}""")
            val new = schema("""{"type":"object","properties":{"name":{"type":"string"}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges).hasSize(1)
            assertThat(result.breakingChanges[0].type).isEqualTo(BreakingChangeType.FIELD_REMOVED)
            assertThat(result.breakingChanges[0].path).isEqualTo("age")
        }

        @Test
        fun `changing field type is breaking`() {
            val old = schema("""{"type":"object","properties":{"age":{"type":"integer"}}}""")
            val new = schema("""{"type":"object","properties":{"age":{"type":"string"}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges).hasSize(1)
            assertThat(result.breakingChanges[0].type).isEqualTo(BreakingChangeType.TYPE_CHANGED)
        }

        @Test
        fun `changing description is compatible`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string","description":"old"}}}""")
            val new = schema("""{"type":"object","properties":{"name":{"type":"string","description":"new"}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isTrue()
        }
    }

    @Nested
    inner class RequiredChanges {
        @Test
        fun `adding new required field is breaking`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string"}}}""")
            val new = schema("""{"type":"object","properties":{"name":{"type":"string"},"age":{"type":"integer"}},"required":["age"]}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges).anyMatch { it.type == BreakingChangeType.REQUIRED_ADDED }
        }

        @Test
        fun `adding new required field with a default is compatible`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string"}}}""")
            val new = schema(
                """{"type":"object","properties":{"name":{"type":"string"},"age":{"type":"integer","default":0}},"required":["age"]}""",
            )
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isTrue()
        }

        @Test
        fun `making optional field required is breaking`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string"}}}""")
            val new = schema("""{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges).hasSize(1)
            assertThat(result.breakingChanges[0].type).isEqualTo(BreakingChangeType.MADE_REQUIRED)
        }

        @Test
        fun `making optional field with a default required is compatible`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string","default":"unknown"}}}""")
            val new = schema(
                """{"type":"object","properties":{"name":{"type":"string","default":"unknown"}},"required":["name"]}""",
            )
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isTrue()
        }

        @Test
        fun `removing the default from a required field is breaking`() {
            val old = schema(
                """{"type":"object","properties":{"name":{"type":"string","default":"unknown"}},"required":["name"]}""",
            )
            val new = schema("""{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges).containsExactly(
                SchemaCompatibilityChecker.BreakingChange(
                    SchemaCompatibilityChecker.BreakingChangeType.MADE_REQUIRED,
                    "name",
                    "\"name\" no longer has a default, so it is now required",
                ),
            )
        }

        @Test
        fun `removing the default from an optional field is compatible`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string","default":"unknown"}}}""")
            val new = schema("""{"type":"object","properties":{"name":{"type":"string"}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isTrue()
        }

        @Test
        fun `keeping required field required is compatible`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}""")
            val new = schema("""{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isTrue()
        }

        @Test
        fun `making required field optional is compatible`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}""")
            val new = schema("""{"type":"object","properties":{"name":{"type":"string"}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isTrue()
        }
    }

    @Nested
    inner class ConstraintNarrowing {
        @Test
        fun `adding enum constraint is breaking`() {
            val old = schema("""{"type":"object","properties":{"status":{"type":"string"}}}""")
            val new = schema("""{"type":"object","properties":{"status":{"type":"string","enum":["active","inactive"]}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges).hasSize(1)
            assertThat(result.breakingChanges[0].type).isEqualTo(BreakingChangeType.CONSTRAINT_NARROWED)
        }

        @Test
        fun `removing enum values is breaking`() {
            val old = schema("""{"type":"object","properties":{"status":{"type":"string","enum":["a","b","c"]}}}""")
            val new = schema("""{"type":"object","properties":{"status":{"type":"string","enum":["a","b"]}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges.map { it.description }).containsExactly("\"status\" no longer accepts: c")
        }

        @Test
        fun `adding enum values is compatible`() {
            val old = schema("""{"type":"object","properties":{"status":{"type":"string","enum":["a","b"]}}}""")
            val new = schema("""{"type":"object","properties":{"status":{"type":"string","enum":["a","b","c"]}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isTrue()
        }

        @Test
        fun `increasing minimum is breaking`() {
            val old = schema("""{"type":"object","properties":{"age":{"type":"integer","minimum":0}}}""")
            val new = schema("""{"type":"object","properties":{"age":{"type":"integer","minimum":18}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges.map { it.description }).containsExactly("\"age\" must now be at least 18")
        }

        @Test
        fun `decreasing minimum is compatible`() {
            val old = schema("""{"type":"object","properties":{"age":{"type":"integer","minimum":18}}}""")
            val new = schema("""{"type":"object","properties":{"age":{"type":"integer","minimum":0}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isTrue()
        }

        @Test
        fun `decreasing maximum is breaking`() {
            val old = schema("""{"type":"object","properties":{"count":{"type":"integer","maximum":100}}}""")
            val new = schema("""{"type":"object","properties":{"count":{"type":"integer","maximum":50}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
        }

        @Test
        fun `adding maxLength is breaking`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string"}}}""")
            val new = schema("""{"type":"object","properties":{"name":{"type":"string","maxLength":50}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
        }

        @Test
        fun `adding pattern is breaking`() {
            val old = schema("""{"type":"object","properties":{"code":{"type":"string"}}}""")
            val new = schema("""{"type":"object","properties":{"code":{"type":"string","pattern":"^[A-Z]+$"}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges.map { it.description }).containsExactly("\"code\" must now match ^[A-Z]+$")
        }
    }

    @Nested
    inner class NestedObjects {
        @Test
        fun `removing nested field is breaking`() {
            val old = schema("""{"type":"object","properties":{"address":{"type":"object","properties":{"street":{"type":"string"},"city":{"type":"string"}}}}}""")
            val new = schema("""{"type":"object","properties":{"address":{"type":"object","properties":{"street":{"type":"string"}}}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges).hasSize(1)
            assertThat(result.breakingChanges[0].path).isEqualTo("address.city")
        }

        @Test
        fun `adding optional nested field is compatible`() {
            val old = schema("""{"type":"object","properties":{"address":{"type":"object","properties":{"street":{"type":"string"}}}}}""")
            val new = schema("""{"type":"object","properties":{"address":{"type":"object","properties":{"street":{"type":"string"},"city":{"type":"string"}}}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isTrue()
        }
    }

    @Nested
    inner class ArrayItems {
        @Test
        fun `changing array item type is breaking`() {
            val old = schema("""{"type":"object","properties":{"tags":{"type":"array","items":{"type":"string"}}}}""")
            val new = schema("""{"type":"object","properties":{"tags":{"type":"array","items":{"type":"integer"}}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges).anyMatch { it.type == BreakingChangeType.TYPE_CHANGED }
        }

        @Test
        fun `removing field from array item objects is breaking`() {
            val old = schema("""{"type":"object","properties":{"items":{"type":"array","items":{"type":"object","properties":{"name":{"type":"string"},"price":{"type":"number"}}}}}}""")
            val new = schema("""{"type":"object","properties":{"items":{"type":"array","items":{"type":"object","properties":{"name":{"type":"string"}}}}}}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges).anyMatch { it.path == "items[].price" }
        }
    }

    @Nested
    inner class MultipleBreakingChanges {
        @Test
        fun `reports all breaking changes`() {
            val old = schema("""{"type":"object","properties":{"name":{"type":"string"},"age":{"type":"integer"},"email":{"type":"string"}}}""")
            val new = schema("""{"type":"object","properties":{"name":{"type":"integer"},"email":{"type":"string"}},"required":["email"]}""")
            val result = checker.checkCompatibility(old, new)
            assertThat(result.compatible).isFalse()
            // name type changed, age removed, email made required
            assertThat(result.breakingChanges).hasSize(3)
            assertThat(result.breakingChanges.map { it.type }).containsExactlyInAnyOrder(
                BreakingChangeType.TYPE_CHANGED,
                BreakingChangeType.FIELD_REMOVED,
                BreakingChangeType.MADE_REQUIRED,
            )
        }
    }

    /** The keywords the visual contract editor edits, and how a change to each one counts. */
    @Nested
    inner class EditedKeywords {
        private fun changes(oldField: String, newField: String): List<String> = checker.checkCompatibility(
            schema("""{"type":"object","properties":{"f":$oldField}}"""),
            schema("""{"type":"object","properties":{"f":$newField}}"""),
        ).breakingChanges.map { "${it.type}: ${it.description}" }

        @Test
        fun `allowing null as well is compatible, whichever way round the type lists it`() {
            assertThat(changes("""{"type":"string"}""", """{"type":["string","null"]}""")).isEmpty()
            assertThat(changes("""{"type":"integer"}""", """{"type":["null","integer"]}""")).isEmpty()
            assertThat(changes("""{"type":["string","null"]}""", """{"type":["null","string"]}""")).isEmpty()
        }

        @Test
        fun `no longer allowing null is breaking, and not a change of type`() {
            assertThat(changes("""{"type":["string","null"]}""", """{"type":"string"}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" no longer accepts null")
        }

        @Test
        fun `a type that no longer includes the old one is still a change of type`() {
            assertThat(changes("""{"type":["string","null"]}""", """{"type":["integer","null"]}"""))
                .containsExactly("TYPE_CHANGED: \"f\" type changed from string to integer")
        }

        @Test
        fun `null on list items counts the same`() {
            assertThat(
                changes(
                    """{"type":"array","items":{"type":["string","null"]}}""",
                    """{"type":"array","items":{"type":"string"}}""",
                ),
            ).containsExactly("CONSTRAINT_NARROWED: each item of \"f\" no longer accepts null")
        }

        @Test
        fun `requiring unique items is breaking, dropping the requirement is not`() {
            val list = """{"type":"array","items":{"type":"string"}}"""
            val unique = """{"type":"array","items":{"type":"string"},"uniqueItems":true}"""
            assertThat(changes(list, unique)).containsExactly("CONSTRAINT_NARROWED: \"f\" must now hold unique items")
            assertThat(changes(unique, list)).isEmpty()
        }

        @Test
        fun `rejecting fields the contract does not name is breaking, at every level`() {
            assertThat(
                changes(
                    """{"type":"object","properties":{}}""",
                    """{"type":"object","properties":{},"additionalProperties":false}""",
                ),
            ).containsExactly("CONSTRAINT_NARROWED: \"f\" no longer accepts fields the contract does not name")
            assertThat(
                changes(
                    """{"type":"array","items":{"type":"object","properties":{}}}""",
                    """{"type":"array","items":{"type":"object","properties":{},"additionalProperties":false}}""",
                ),
            ).containsExactly(
                "CONSTRAINT_NARROWED: each item of \"f\" no longer accepts fields the contract does not name",
            )
            val root = checker.checkCompatibility(
                schema("""{"type":"object","properties":{}}"""),
                schema("""{"type":"object","properties":{},"additionalProperties":false}"""),
            )
            assertThat(root.breakingChanges.map { it.description })
                .containsExactly("The data no longer accepts fields the contract does not name")
            assertThat(
                changes(
                    """{"type":"object","properties":{},"additionalProperties":false}""",
                    """{"type":"object","properties":{}}""",
                ),
            ).isEmpty()
        }

        @Test
        fun `a new or changed format is breaking, a removed one is not`() {
            assertThat(changes("""{"type":"string"}""", """{"type":"string","format":"uuid"}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now be formatted as uuid")
            assertThat(changes("""{"type":"string","format":"email"}""", """{"type":"string","format":"uri"}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now be formatted as uri")
            assertThat(changes("""{"type":"string","format":"email"}""", """{"type":"string"}""")).isEmpty()
        }

        @Test
        fun `a new or changed fixed value is breaking`() {
            assertThat(changes("""{"type":"string"}""", """{"type":"string","const":"v2"}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now be v2")
        }

        @Test
        fun `allowed values compare as JSON values, null and numbers included`() {
            assertThat(changes("""{"type":"integer","enum":[1,2]}""", """{"type":"integer","enum":[1]}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" no longer accepts: 2")
            assertThat(
                changes(
                    """{"type":["string","null"],"enum":["yes",null]}""",
                    """{"type":["string","null"],"enum":["yes","null"]}""",
                ),
            ).containsExactly("CONSTRAINT_NARROWED: \"f\" no longer accepts null")
            assertThat(changes("""{"type":"string"}""", """{"type":"string","enum":["a","b"]}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" now accepts only: a, b")
        }

        @Test
        fun `bounds are named as written`() {
            assertThat(changes("""{"type":"string"}""", """{"type":"string","minLength":3,"maxLength":40}"""))
                .containsExactly(
                    "CONSTRAINT_NARROWED: \"f\" must now be at least 3 characters",
                    "CONSTRAINT_NARROWED: \"f\" must now be at most 40 characters",
                )
            assertThat(changes("""{"type":"number","exclusiveMinimum":0}""", """{"type":"number","exclusiveMinimum":0.5}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now be more than 0.5")
            assertThat(changes("""{"type":"array","items":{"type":"string"}}""", """{"type":"array","items":{"type":"string"},"minItems":1}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now hold at least 1 item")
        }
    }

    /**
     * Rules beyond the keywords the editor edits, one example each. `SchemaCompatibilityOracleTest`
     * holds the whole behaviour to the validator; these name what it found.
     */
    @Nested
    inner class MeasuredRules {
        private fun changes(oldField: String, newField: String, defs: String = "{}"): List<String> = checker.checkCompatibility(
            schema("""{"type":"object","properties":{"f":$oldField},"${'$'}defs":$defs}"""),
            schema("""{"type":"object","properties":{"f":$newField},"${'$'}defs":$defs}"""),
        ).breakingChanges.map { "${it.type}: ${it.description}${if (it.certain) "" else " (not certain)"}" }

        @Test
        fun `an integer field becoming a number field accepts more`() {
            assertThat(changes("""{"type":"integer"}""", """{"type":"number"}""")).isEmpty()
            assertThat(changes("""{"type":"integer","minimum":0}""", """{"type":"number","multipleOf":0.5}""")).isEmpty()
        }

        @Test
        fun `bounds compare as bounds, on whole numbers for an integer field`() {
            assertThat(changes("""{"type":"number","minimum":1}""", """{"type":"number","exclusiveMinimum":0}""")).isEmpty()
            assertThat(changes("""{"type":"integer","exclusiveMaximum":101}""", """{"type":"integer","maximum":100}""")).isEmpty()
            assertThat(changes("""{"type":"number","minimum":0}""", """{"type":"number","exclusiveMinimum":0}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now be more than 0")
        }

        @Test
        fun `a step is breaking unless the old one was a multiple of it`() {
            assertThat(changes("""{"type":"integer","multipleOf":4}""", """{"type":"integer","multipleOf":2}""")).isEmpty()
            assertThat(changes("""{"type":"integer"}""", """{"type":"integer","multipleOf":2}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now be a multiple of 2")
        }

        @Test
        fun `a rule for one kind of value narrows only a field that took that kind`() {
            assertThat(changes("""{"type":"string"}""", """{"minimum":0}""")).isEmpty()
            assertThat(changes("""{}""", """{"minimum":0}""")).containsExactly("CONSTRAINT_NARROWED: \"f\" must now be at least 0")
            assertThat(changes("""{}""", """{"type":"string"}""")).containsExactly("CONSTRAINT_NARROWED: \"f\" must now be of type string")
        }

        @Test
        fun `a field with few values has each one judged`() {
            assertThat(changes("""{"type":"string","enum":["red"]}""", """{"const":"red"}""")).isEmpty()
            assertThat(changes("""{"type":"integer","enum":[1,2]}""", """{"type":"number","maximum":100}""")).isEmpty()
            assertThat(changes("""{"type":"boolean"}""", """{"type":"boolean","enum":[true]}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" no longer accepts: false")
        }

        @Test
        fun `a reference is followed, also when only its definition changes`() {
            assertThat(changes("""{"${'$'}ref":"#/${'$'}defs/code"}""", """{"type":"string"}""", """{"code":{"type":"string"}}""")).isEmpty()
            assertThat(
                checker.checkCompatibility(
                    schema("""{"type":"object","properties":{"f":{"${'$'}ref":"#/${'$'}defs/code"}},"${'$'}defs":{"code":{"type":"string"}}}"""),
                    schema("""{"type":"object","properties":{"f":{"${'$'}ref":"#/${'$'}defs/code"}},"${'$'}defs":{"code":{"type":"string","maxLength":3}}}"""),
                ).breakingChanges.map { it.description },
            ).containsExactly("\"f\" must now be at most 3 characters")
        }

        @Test
        fun `a recursive definition is compared once, and a change within it still shows`() {
            val open = """{"node":{"type":"object","properties":{"child":{"${'$'}ref":"#/${'$'}defs/node"},"name":{"type":"string"}}}}"""
            val closed = """{"node":{"type":"object","properties":{"child":{"${'$'}ref":"#/${'$'}defs/node"},"name":{"type":"string","maxLength":3}}}}"""
            val node = """{"${'$'}ref":"#/${'$'}defs/node"}"""
            assertThat(changes(node, node, open)).isEmpty()
            assertThat(
                checker.checkCompatibility(
                    schema("""{"type":"object","properties":{"f":$node},"${'$'}defs":$open}"""),
                    schema("""{"type":"object","properties":{"f":$node},"${'$'}defs":$closed}"""),
                ).breakingChanges.map { it.path },
            ).containsExactly("f.name")
        }

        @Test
        fun `an allOf that merges is compared as one schema`() {
            assertThat(changes("""{"allOf":[{"type":"string"},{"maxLength":3}]}""", """{"type":"string","maxLength":3}""")).isEmpty()
            assertThat(changes("""{"type":"string"}""", """{"allOf":[{"type":"string"},{"maxLength":3}]}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now be at most 3 characters")
        }

        @Test
        fun `a keyword this check does not compare counts as breaking, not certain`() {
            assertThat(changes("""{"type":"string"}""", """{"anyOf":[{"type":"string"},{"type":"integer"}]}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" has a new or changed anyOf, which this check does not compare (not certain)")
            assertThat(changes("""{"anyOf":[{"type":"string"},{"type":"integer"}]}""", """{"type":"string"}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now be of type string (not certain)")
        }

        @Test
        fun `a pattern or format counts as breaking, not certain`() {
            assertThat(changes("""{"type":"string","pattern":"^[A-Z]+$"}""", """{"type":"string","pattern":"^[A-Za-z]+$"}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now match ^[A-Za-z]+$ (not certain)")
            assertThat(changes("""{"type":"string","pattern":"^[A-Z]+$"}""", """{"type":"string","pattern":"^[A-Z]+$","minLength":1}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now be at least 1 character (not certain)")
        }

        @Test
        fun `a field count compares with what the old object could hold`() {
            assertThat(changes("""{"type":"object","properties":{"a":{"type":"string"}},"additionalProperties":false}""", """{"type":"object","properties":{"a":{"type":"string"}},"maxProperties":1}""")).isEmpty()
            assertThat(changes("""{"type":"object","properties":{"a":{"type":"string"}},"required":["a"]}""", """{"type":"object","properties":{"a":{"type":"string"}},"required":["a"],"minProperties":1}""")).isEmpty()
            assertThat(changes("""{"type":"object"}""", """{"type":"object","maxProperties":1}"""))
                .containsExactly("CONSTRAINT_NARROWED: \"f\" must now have at most 1 field")
        }

        @Test
        fun `what fields the contract does not name may hold is compared as a schema`() {
            assertThat(changes("""{"type":"object","additionalProperties":{"type":"integer"}}""", """{"type":"object","additionalProperties":{"type":"number"}}""")).isEmpty()
            assertThat(changes("""{"type":"object","additionalProperties":{"type":"string"}}""", """{"type":"object","additionalProperties":{"type":"boolean"}}"""))
                .containsExactly("TYPE_CHANGED: a field of \"f\" the contract does not name type changed from string to boolean")
            assertThat(changes("""{"type":"object","additionalProperties":{"type":"boolean"}}""", """{"type":"object","properties":{"a":{"type":"string"}}}"""))
                .containsExactly("TYPE_CHANGED: \"a\" type changed from boolean to string")
        }

        @Test
        fun `a field newly named is not breaking where the contract said nothing about other fields`() {
            assertThat(changes("""{"type":"object"}""", """{"type":"object","properties":{"a":{"type":"integer"}}}""")).isEmpty()
        }

        @Test
        fun `a default excuses a missing field only where generation fills it in`() {
            val withDefault = """{"type":"object","properties":{"a":{"type":"string","default":"x"}},"required":["a"]}"""
            assertThat(changes("""{"type":"object","properties":{"a":{"type":"string"}}}""", withDefault)).isEmpty()
            assertThat(changes("""{"type":"array","items":{"type":"object","properties":{"a":{"type":"string"}}}}""", """{"type":"array","items":$withDefault}"""))
                .containsExactly("MADE_REQUIRED: \"a\" is now required")
        }

        @Test
        fun `the data as a whole is an object, so only the object the old contract accepted counts`() {
            assertThat(checker.checkCompatibility(schema("""{"type":["object","string"]}"""), schema("""{"type":"object"}""")).breakingChanges).isEmpty()
            assertThat(checker.checkCompatibility(schema("""{}"""), schema("""{"type":"string"}""")).breakingChanges.map { it.description })
                .containsExactly("The data type changed from object to string")
        }
    }

    /** Valid contracts the visual editor does not write, but an import, the REST API or MCP can (#1647). */
    @Nested
    inner class ContractsFromElsewhere {
        private fun changes(old: String, new: String) = checker.checkCompatibility(schema(old), schema(new)).breakingChanges

        @Test
        fun `a reference to an anchor is followed`() {
            fun contract(address: String, title: String = "") = """{"type":"object"$title,"properties":{"to":{"${'$'}ref":"#address"}},"${'$'}defs":{"address":{"${'$'}anchor":"address",$address}}}"""

            assertThat(changes(contract(""""type":"string""""), contract(""""type":"string"""", title = ""","title":"Letter""""))).isEmpty()
            assertThat(changes(contract(""""type":"string""""), contract(""""type":"string","maxLength":3""")).map { it.description })
                .containsExactly("\"to\" must now be at most 3 characters")
        }

        @Test
        fun `a size larger than an int is compared`() {
            fun contract(size: String) = """{"type":"object","properties":{"text":{"type":"string","maxLength":$size}}}"""

            assertThat(changes(contract("4294967295"), contract("4294967296"))).isEmpty()
            assertThat(changes(contract("4294967296"), contract("4294967295")).map { it.description })
                .containsExactly("\"text\" must now be at most 4294967295 characters")
        }

        @Test
        fun `a definition whose allOf names itself is compared`() {
            fun contract(more: String = "") = """{"type":"object","properties":{"code":{"${'$'}ref":"#/${'$'}defs/code"}$more},"${'$'}defs":{"code":{"allOf":[{"${'$'}ref":"#/${'$'}defs/code"},{"minLength":1},{"minLength":2}]}}}"""

            assertThat(changes(contract(), contract(""","name":{"type":"string"}"""))).isEmpty()
        }

        @Test
        fun `a contract that cannot be compared counts as breaking, to be safe`() {
            // No whole number is a multiple of 0, a division the comparison cannot make.
            val change = changes(
                """{"type":"object","properties":{"count":{"type":"integer"}}}""",
                """{"type":"object","properties":{"count":{"type":"integer","multipleOf":0}}}""",
            ).single()

            assertThat(change.description).isEqualTo("The schema could not be compared, so it may reject data accepted before")
            assertThat(change.certain).isFalse()
        }
    }

    /** What a comparison may cost, whatever the schemas (#1646). */
    @Nested
    inner class Limits {
        private val note = ""","note":{"type":"string"}"""

        /** `r` is the first of [count] definitions, each with a field per definition [refersTo] gives it. */
        private fun contract(count: Int, more: String = "", leaf: String = "", refersTo: (Int) -> List<Int>): ObjectNode {
            val definitions = (0 until count).joinToString(",") { i ->
                val fields = refersTo(i).joinToString(",") { """"f$it":{"${'$'}ref":"#/${'$'}defs/d$it"}""" }
                """"d$i":{"type":"object","properties":{$fields}${if (i == count - 1) leaf else ""}}"""
            }
            return schema("""{"type":"object","properties":{"r":{"${'$'}ref":"#/${'$'}defs/d0"}$more},"${'$'}defs":{$definitions}}""")
        }

        @Test
        fun `definitions that all refer to each other are each compared once`() {
            val everyOther = { i: Int -> (0 until 11).filter { it != i } }

            val result = assertTimeoutPreemptively(Duration.ofSeconds(10)) { checker.checkCompatibility(contract(11, refersTo = everyOther), contract(11, note, refersTo = everyOther)) }

            assertThat(result.breakingChanges).isEmpty()
        }

        @Test
        fun `a change in definitions that all refer to each other is reported, not for every path to it`() {
            val everyOther = { i: Int -> (0 until 7).filter { it != i } }

            val result = checker.checkCompatibility(contract(7, refersTo = everyOther), contract(7, leaf = ""","required":["f0"]""", refersTo = everyOther))

            assertThat(result.breakingChanges).isNotEmpty().hasSizeLessThan(200)
            assertThat(result.breakingChanges.map { it.description }.distinct()).containsExactly("\"f0\" is now required")
        }

        @Test
        fun `a definition used in two places is reported at both`() {
            fun twice(city: String) = schema("""{"type":"object","properties":{"home":{"${'$'}ref":"#/${'$'}defs/address"},"work":{"${'$'}ref":"#/${'$'}defs/address"}},"${'$'}defs":{"address":{"type":"object","properties":{"city":$city}}}}""")

            assertThat(checker.checkCompatibility(twice("""{"type":"string"}"""), twice("""{"type":"integer"}""")).breakingChanges.map { it.path })
                .containsExactly("home.city", "work.city")
        }

        @Test
        fun `a long chain of definitions is compared to its end`() {
            val next = { i: Int -> if (i < 59) listOf(i + 1) else emptyList() }

            assertThat(checker.checkCompatibility(contract(60, refersTo = next), contract(60, note, refersTo = next)).breakingChanges).isEmpty()
            assertThat(checker.checkCompatibility(contract(60, refersTo = next), contract(60, leaf = ""","required":["z"]""", refersTo = next)).breakingChanges.map { it.description })
                .containsExactly("\"z\" added as required")
        }

        @Test
        fun `a rule beside a recursive reference is compared`() {
            fun node(rule: String) = schema("""{"type":"object","properties":{"f":{"${'$'}ref":"#/${'$'}defs/node"}},"${'$'}defs":{"node":{"type":"object","properties":{"child":{"${'$'}ref":"#/${'$'}defs/node"$rule}}}}}""")
            assertThat(checker.checkCompatibility(node(""), node(""","minProperties":1""")).breakingChanges.map { it.description })
                .containsExactly("\"child\" must now have at least 1 field")
        }

        @Test
        fun `a schema whose reading multiplies is too complex, one uncertain breaking change`() {
            // Each definition doubles the next: 2^18 readings from about a kilobyte.
            val definitions = (0 until 18).joinToString(",") { """"d$it":{"allOf":[{"${'$'}ref":"#/${'$'}defs/d${it + 1}"},{"${'$'}ref":"#/${'$'}defs/d${it + 1}"}]}""" }
            val doubling = schema("""{"type":"object","allOf":[{"${'$'}ref":"#/${'$'}defs/d0"}],"${'$'}defs":{$definitions,"d18":{"type":"object"}}}""")

            val change = checker.checkCompatibility(schema("""{"type":"object"}"""), doubling).breakingChanges.single()

            assertThat(change.description).isEqualTo("The schema is too complex to compare, so it may reject data accepted before")
            assertThat(change.certain).isFalse()
        }
    }

    /** What a keyword the check does not compare may hide (#1648). */
    @Nested
    inner class BehindUncomparedKeywords {
        private fun changes(oldField: String, newField: String, oldDefs: String = "{}", newDefs: String = oldDefs) = checker.checkCompatibility(
            schema("""{"type":"object","properties":{"f":$oldField},"${'$'}defs":$oldDefs}"""),
            schema("""{"type":"object","properties":{"f":$newField},"${'$'}defs":$newDefs}"""),
        ).breakingChanges.map { "${it.description}${if (it.certain) "" else " (not certain)"}" }

        private val code = """{"code":{"type":"string"},"other":{"type":"integer"}}"""
        private val shortCode = """{"code":{"type":"string","maxLength":3},"other":{"type":"integer"}}"""

        @Test
        fun `a definition that changed behind a keyword this check does not compare counts as breaking`() {
            val reference = """{"${'$'}ref":"#/${'$'}defs/code"}"""
            for ((keyword, field) in listOf(
                "anyOf" to """{"anyOf":[$reference,{"type":"integer"}]}""",
                "oneOf" to """{"oneOf":[$reference,{"type":"integer"}]}""",
                "not" to """{"not":$reference}""",
                "patternProperties" to """{"type":"object","patternProperties":{"^x":$reference}}""",
                "prefixItems" to """{"type":"array","prefixItems":[$reference]}""",
            )) {
                assertThat(changes(field, field, code, shortCode)).describedAs(keyword)
                    .containsExactly("\"f\" has a new or changed $keyword, which this check does not compare (not certain)")
                assertThat(changes(field, field, code, """{"code":{"type":"string"},"other":{"type":"number"}}""")).describedAs("$keyword, another definition changed").isEmpty()
            }
        }

        @Test
        fun `a definition reached through another, or named with an escape, is seen`() {
            val field = """{"anyOf":[{"${'$'}ref":"#/${'$'}defs/a%20b"},{"type":"integer"}]}"""
            assertThat(changes(field, field, """{"a b":{"${'$'}ref":"#/${'$'}defs/c"},"c":{"type":"string"}}""", """{"a b":{"${'$'}ref":"#/${'$'}defs/c"},"c":{"type":"string","maxLength":3}}""")).hasSize(1)
            val direct = """{"${'$'}ref":"#/${'$'}defs/a%20b"}"""
            assertThat(changes(direct, direct, """{"a b":{"type":"string"}}""", """{"a b":{"type":"string","maxLength":3}}"""))
                .containsExactly("\"f\" must now be at most 3 characters")
        }

        @Test
        fun `a keyword gone counts as breaking where it let something through`() {
            assertThat(changes("""{"type":"object","patternProperties":{"^x":{"type":"integer"}},"additionalProperties":{"type":"string"}}""", """{"type":"object","additionalProperties":{"type":"string"}}"""))
                .containsExactly("\"f\" no longer has patternProperties, so its other rules may now reject more (not certain)")
            assertThat(changes("""{"type":"object","patternProperties":{"^x":{"type":"integer"}}}""", """{"type":"object"}""")).isEmpty()
            assertThat(changes("""{"type":"array","prefixItems":[{"type":"integer"}],"items":{"type":"string"}}""", """{"type":"array","items":{"type":"string"}}"""))
                .containsExactly("\"f\" no longer has prefixItems, so its other rules may now reject more (not certain)")
            assertThat(changes("""{"type":"object","anyOf":[{"properties":{"a":{}}}],"unevaluatedProperties":false}""", """{"type":"object","unevaluatedProperties":false}"""))
                .containsExactly("\"f\" no longer has anyOf, so its other rules may now reject more (not certain)")
            assertThat(changes("""{"anyOf":[{"type":"string"},{"type":"integer"}]}""", """{}""")).isEmpty()
        }
    }

    @Nested
    inner class EmptySchemas {
        @Test
        fun `empty schema to empty schema is compatible`() {
            val result = checker.checkCompatibility(schema("""{"type":"object"}"""), schema("""{"type":"object"}"""))
            assertThat(result.compatible).isTrue()
        }

        @Test
        fun `empty schema to schema with properties is compatible`() {
            val result = checker.checkCompatibility(schema("""{"type":"object"}"""), schema("""{"type":"object","properties":{"name":{"type":"string"}}}"""))
            assertThat(result.compatible).isTrue()
        }
    }

    /** What the review of #1709 found. */
    @Nested
    inner class ReviewFindings {
        private fun changes(old: String, new: String) = checker.checkCompatibility(schema(old), schema(new)).breakingChanges.map { "${it.path}: ${it.description}" }

        @Test
        fun `a new optional field that no old pattern matches breaks nothing`() {
            val pattern = """"patternProperties":{"^x-":{"type":"integer"}}"""

            assertThat(changes("""{"type":"object",$pattern}""", """{"type":"object",$pattern,"properties":{"name":{"type":"string"}}}""")).isEmpty()
        }

        @Test
        fun `a new field that an old pattern matches is compared with it`() {
            val pattern = """"patternProperties":{"^x-":{"type":"integer"}}"""

            assertThat(changes("""{"type":"object",$pattern}""", """{"type":"object",$pattern,"properties":{"x-a":{"type":"string"}}}""")).isNotEmpty()
        }

        @Test
        fun `a new field that an old pattern matches is not one of the others`() {
            val rules = """"patternProperties":{"^x-":{"type":"string"}},"additionalProperties":{"type":"integer"}"""

            assertThat(changes("""{"type":"object",$rules}""", """{"type":"object",$rules,"properties":{"x-a":{"type":"string"}}}""")).isEmpty()
            assertThat(changes("""{"type":"object",$rules}""", """{"type":"object",$rules,"properties":{"a":{"type":"string"}}}""")).isNotEmpty()
        }

        @Test
        fun `a pattern is read as the validator reads it`() {
            val rules = """"patternProperties":{"^\\p{Letter}+$":{"type":"integer"}}"""
            fun changesWith(name: String) = changes("""{"type":"object",$rules}""", """{"type":"object",$rules,"properties":{"$name":{"type":"string"}}}""")

            assertThat(changesWith("12")).isEmpty()
            assertThat(changesWith("ab")).isNotEmpty()
        }

        @Test
        fun `an old pattern that cannot be read may match or not, so both rules are compared`() {
            val rules = """"patternProperties":{"(":{"type":"string"}},"additionalProperties":{"type":"integer"}"""

            assertThat(changes("""{"type":"object",$rules}""", """{"type":"object",$rules,"properties":{"a":{"type":"string"}}}""")).isNotEmpty()
        }

        @Test
        fun `an anchor in what a field depends on is found, whatever the field is called`() {
            fun contract(type: String) = """{"type":"object","properties":{"f":{"@ref":"#code"}},"dependencies":{"default":{"@anchor":"code","type":"$type"}}}""".replace('@', '$')

            assertThat(changes(contract("string"), contract("integer")).filter { it.startsWith("f: ") }).isNotEmpty()
        }

        @Test
        fun `a definition reached by its dynamic anchor is compared`() {
            fun contract(type: String) = """{"type":"object","properties":{"f":{"@ref":"#text"}},"@defs":{"t":{"@dynamicAnchor":"text","type":"$type"}}}""".replace('@', '$')

            assertThat(changes(contract("string"), contract("integer"))).isNotEmpty()
        }

        @Test
        fun `a definition that changed behind a dynamic reference counts as breaking`() {
            fun contract(keyword: String, type: String) = """{"type":"object","properties":{"f":{"@$keyword":"#/@defs/t"}},"@defs":{"t":{"type":"$type"}}}""".replace('@', '$')

            assertThat(changes(contract("dynamicRef", "string"), contract("dynamicRef", "integer"))).isNotEmpty()
            assertThat(changes(contract("recursiveRef", "string"), contract("recursiveRef", "integer"))).isNotEmpty()
        }

        @Test
        fun `a default value that looks like an anchor is not one`() {
            fun contract(type: String) = """{"type":"object","default":{"@anchor":"code","type":"string"},"properties":{"f":{"@ref":"#code"}},"@defs":{"c":{"@anchor":"code","type":"$type"}}}""".replace('@', '$')

            assertThat(changes(contract("string"), contract("integer"))).isNotEmpty()
        }

        @Test
        fun `a pattern that takes long on a name is given up on`() {
            val name = "a".repeat(40) + "!"
            fun contract(properties: String) = """{"type":"object","patternProperties":{"^(a|aa)+\\1b$":{"type":"integer"}}$properties}"""

            assertThat(assertTimeoutPreemptively(Duration.ofSeconds(20)) { changes(contract(""), contract(""","properties":{"$name":{"type":"string"}}""")) })
                .containsExactly(": The schema is too complex to compare, so it may reject data accepted before")
        }

        @Test
        fun `a long list of values is compared, and one changed in it found`() {
            fun contract(values: Iterable<Int>) = """{"type":"object","properties":{"n":{"description":"${values.last()}","type":"integer","enum":[${values.joinToString()}]}}}"""

            assertTimeoutPreemptively(Duration.ofSeconds(20)) {
                assertThat(changes(contract(1..50_000), contract(0..50_000))).isEmpty()
                assertThat(changes(contract(1..50_000), contract(2..50_001))).containsExactly("n: \"n\" no longer accepts: 1")
            }
        }

        @Test
        fun `a default that excuses a field in one place does not excuse it in a list`() {
            // The two rules cannot be joined into one schema, so the allOf stays.
            fun entry(required: String) = """{"type":"object","properties":{"a":{"type":"string","default":"x"}}$required,"allOf":[{"maxProperties":4},{"maxProperties":5}]}"""
            fun contract(required: String) = entry(required).let { """{"type":"object","properties":{"one":$it,"many":{"type":"array","items":$it}}}""" }

            assertThat(changes(contract(""), contract(""","required":["a"]"""))).anySatisfy { assertThat(it).startsWith("many[].a: ") }
        }
    }
}

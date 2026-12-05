// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker.BreakingChangeType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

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
        fun `adding schema where there was none is compatible`() {
            val result = checker.checkCompatibility(null, schema("""{"type":"object","properties":{"name":{"type":"string"}}}"""))
            assertThat(result.compatible).isTrue()
        }

        @Test
        fun `removing schema entirely is breaking`() {
            val result = checker.checkCompatibility(schema("""{"type":"object","properties":{"name":{"type":"string"}}}"""), null)
            assertThat(result.compatible).isFalse()
            assertThat(result.breakingChanges).hasSize(1)
            assertThat(result.breakingChanges[0].type).isEqualTo(BreakingChangeType.FIELD_REMOVED)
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
            ).containsExactly("CONSTRAINT_NARROWED: \"f\" no longer accepts: null")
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
}

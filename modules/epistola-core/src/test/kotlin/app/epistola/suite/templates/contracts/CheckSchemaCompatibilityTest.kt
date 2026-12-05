// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker.BreakingChangeType
import app.epistola.suite.templates.contracts.queries.CheckSchemaCompatibility
import app.epistola.suite.testing.IntegrationTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/** The contract editor's warning, dispatched: two schemas compared, nothing read from storage. */
class CheckSchemaCompatibilityTest : IntegrationTestBase() {

    private val objectMapper = ObjectMapper()
    private val tenantKey: TenantKey by lazy { createTenant("Schema compatibility").id }

    private fun schema(json: String): ObjectNode = objectMapper.readValue(json, ObjectNode::class.java)

    private val previous = """{"type":"object","properties":{"name":{"type":"string"},"note":{"type":["string","null"]}}}"""

    private fun check(previous: String?, next: String?) = withMediator {
        CheckSchemaCompatibility(tenantKey, previous?.let { schema(it) }, next?.let { schema(it) }).query()
    }

    @Test
    fun `measures the next schema against the previous one`() {
        val result = check(previous, """{"type":"object","required":["name"],"properties":{"name":{"type":"string"},"note":{"type":"string"}}}""")

        assertThat(result.breakingChanges.map { it.type to it.description }).containsExactly(
            BreakingChangeType.MADE_REQUIRED to "\"name\" is now required",
            BreakingChangeType.CONSTRAINT_NARROWED to "\"note\" no longer accepts null",
        )
    }

    @Test
    fun `the same schema and a wider one break nothing`() {
        assertThat(check(previous, previous).breakingChanges).isEmpty()
        assertThat(check(previous, """{"type":"object","properties":{"name":{"type":["string","null"]},"note":{"type":["string","null"]},"extra":{"type":"integer"}}}""").breakingChanges).isEmpty()
    }

    @Test
    fun `adding a schema is breaking and dropping one is not, as a release reads it`() {
        assertThat(check(null, previous).breakingChanges.map { it.description }).containsExactly("A data contract was added, which rejects input accepted before")
        assertThat(check(previous, null).breakingChanges).isEmpty()
    }
}

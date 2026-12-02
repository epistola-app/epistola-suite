// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.api.model.ReleaseDependencyDto
import app.epistola.api.model.ValidationError
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

/**
 * [ContractNullInclusionModule] leaves out a contract model's optional property without a value,
 * and keeps the `null` of a required one.
 */
class ContractNullInclusionTest {
    private val mapper = JsonMapper.builder()
        .addModule(KotlinModule.Builder().build())
        .addModule(ContractNullInclusionModule())
        .build()

    @Test
    fun `an optional property without a value is left out`() {
        val json = mapper.writeValueAsString(ValidationError(field = "key", message = "is missing"))

        assertThat(json).isEqualTo("""{"field":"key","message":"is missing"}""")
    }

    @Test
    fun `an optional property with a value is written`() {
        val json = mapper.writeValueAsString(ValidationError(field = "key", message = "too long", code = "max-length"))

        assertThat(json).contains(""""code":"max-length"""")
    }

    @Test
    fun `a required property keeps its null, an optional one beside it is left out`() {
        // `alias` is required and nullable in the contract; `contentHash` is optional.
        val dependency = ReleaseDependencyDto(alias = null, registry = "r", namespace = "n", catalogKey = "c", version = "1.0.0", direct = true, contentHash = null)

        val tree = mapper.readTree(mapper.writeValueAsString(dependency))

        assertThat(tree.has("alias")).isTrue()
        assertThat(tree.get("alias").isNull).isTrue()
        assertThat(tree.has("contentHash")).isFalse()
    }

    @Test
    fun `only the contract's models are affected`() {
        data class Own(val name: String?)

        assertThat(mapper.writeValueAsString(Own(null))).isEqualTo("""{"name":null}""")
    }
}

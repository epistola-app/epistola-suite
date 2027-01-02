// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents

import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class CallerContextsTest {

    @Test
    fun `no context, an empty one and one at every limit pass`() {
        assertThatCode { CallerContexts.validate("context", null) }.doesNotThrowAnyException()
        assertThatCode { CallerContexts.validate("context", emptyMap()) }.doesNotThrowAnyException()
        // 12 × (6 + 250) = 3072 bytes, a 64-character key, 25 members: each at its bound.
        assertThatCode { CallerContexts.validate("context", (10..21).associate { "key-$it" to "v".repeat(250) }) }.doesNotThrowAnyException()
        assertThatCode { CallerContexts.validate("context", mapOf("K_a.b-" + "c".repeat(58) to "v")) }.doesNotThrowAnyException()
        assertThatCode { CallerContexts.validate("context", (1..25).associate { "k$it" to "v" }) }.doesNotThrowAnyException()
    }

    @Test
    fun `more than 25 members is max-items`() {
        assertRefused((1..26).associate { "k$it" to "v" }, "context", ValidationCode.MAX_ITEMS)
    }

    @Test
    fun `a key that is empty, has another character or is longer than 64 is refused`() {
        assertRefused(mapOf("" to "v"), "context", ValidationCode.PATTERN)
        assertRefused(mapOf("case id" to "v"), "context", ValidationCode.PATTERN)
        assertRefused(mapOf("zaak/id" to "v"), "context", ValidationCode.PATTERN)
        assertRefused(mapOf("ë" to "v"), "context", ValidationCode.PATTERN)
        assertRefused(mapOf("k".repeat(65) to "v"), "context", ValidationCode.MAX_LENGTH)
    }

    @Test
    fun `a value over 255 characters is refused under its key`() {
        assertRefused(mapOf("caseId" to "v".repeat(256)), "context.caseId", ValidationCode.MAX_LENGTH)
    }

    @Test
    fun `a value with a NUL character, which cannot be stored, is refused under its key`() {
        assertRefused(mapOf("caseId" to "Z\u0000 1"), "context.caseId", ValidationCode.PATTERN)
    }

    @Test
    fun `keys and values together over 3072 bytes of UTF-8 is context-too-large, though every length fits`() {
        // One two-byte character takes the 3072-byte context above to 3073 bytes.
        val over = (10..21).associate { "key-$it" to "v".repeat(250) } + ("key-10" to "é" + "v".repeat(249))
        assertRefused(over, "context", ValidationCode.CONTEXT_TOO_LARGE)
    }

    @Test
    fun `a refusal never repeats a value`() {
        val value = "ZAAK-2026-0042"
        val refused = runCatching { CallerContexts.validate("context", mapOf("caseId" to value + "v".repeat(256))) }.exceptionOrNull()
        assertThat(refused).isInstanceOf(ValidationException::class.java)
        assertThat(refused!!.message).doesNotContain(value)
    }

    @Test
    fun `the field names the batch item it was given`() {
        assertRefused(mapOf("case id" to "v"), "items[3].context", ValidationCode.PATTERN, field = "items[3].context")
    }

    private fun assertRefused(context: Map<String, String>, expectedField: String, code: ValidationCode, field: String = "context") {
        assertThatThrownBy { CallerContexts.validate(field, context) }
            .isInstanceOfSatisfying(ValidationException::class.java) {
                assertThat(it.field).isEqualTo(expectedField)
                assertThat(it.code).isEqualTo(code)
            }
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing.i18n

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.context.HierarchicalMessageSource
import org.springframework.context.support.StaticMessageSource
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/** The test message source refuses a moment as an argument, and otherwise behaves as the one it wraps. */
class ScreenTimeMessageArgumentsTest {
    private val en = Locale.ENGLISH
    private val wrapped = StaticMessageSource().apply { addMessage("ep.test.at", en, "At {0}") }
    private val source = ScreenTimeMessageArguments.RefusingMoments(wrapped)

    @Test
    fun `a moment is refused, a day and plain text pass`() {
        assertThatThrownBy { source.getMessage("ep.test.at", arrayOf(Instant.EPOCH), en) }.hasMessageContaining("ep.test.at").hasMessageContaining("Instant")
        assertThat(source.getMessage("ep.test.at", arrayOf(LocalDate.of(2026, 11, 30)), en)).isEqualTo("At 2026-11-30")
        assertThat(source.getMessage("ep.test.at", arrayOf("noon"), en)).isEqualTo("At noon")
    }

    @Test
    fun `it keeps the wrapped source's parent, so a child context reaches its parent's messages`() {
        val parent = StaticMessageSource().apply { addMessage("ep.test.parent", en, "From the parent") }
        (source as HierarchicalMessageSource).parentMessageSource = parent

        assertThat(wrapped.parentMessageSource).isSameAs(parent)
        assertThat(source.getMessage("ep.test.parent", null, en)).isEqualTo("From the parent")
    }
}

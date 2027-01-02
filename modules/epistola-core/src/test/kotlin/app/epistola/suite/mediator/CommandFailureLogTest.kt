// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mediator

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.sql.SQLException

/** What the log says of a command that failed. */
class CommandFailureLogTest {
    /** The one line logged of [failure], in a logging context of its own: tests that run at the same time log to, and reset, the JVM's. */
    private fun logged(failure: Exception): ILoggingEvent {
        val context = LoggerContext()
        val appender = ListAppender<ILoggingEvent>().apply {
            this.context = context
            start()
        }
        val logger = context.getLogger("test").apply { addAppender(appender) }

        CommandFailureLog.log(logger, "Fail", failure)

        return appender.list.single()
    }

    @Test
    fun `a failure is logged with its message`() {
        val event = logged(IllegalStateException("no such catalog"))

        assertThat(event.level).isEqualTo(Level.WARN)
        assertThat(event.formattedMessage).contains("Fail", "no such catalog")
    }

    @Test
    fun `an error that quotes the JSON the caller sent is logged without it, however deep it is`() {
        val quoting = SQLException("unsupported Unicode escape sequence: {\"name\": \"Jansen", "22P05")

        for (failure in listOf(quoting, IllegalStateException("failed: ${quoting.message}", RuntimeException(quoting)))) {
            assertThat(logged(failure).formattedMessage).contains("22P05").doesNotContain("Jansen")
        }
    }
}

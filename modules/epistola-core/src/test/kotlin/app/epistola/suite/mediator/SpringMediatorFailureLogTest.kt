// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mediator

import app.epistola.suite.security.SystemInternal
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.context.support.StaticApplicationContext
import java.sql.SQLException

/** What the log says of a command that failed. */
class SpringMediatorFailureLogTest {
    data class Fail(val failure: Exception) :
        Command<Unit>,
        SystemInternal

    class FailHandler : CommandHandler<Fail, Unit> {
        override fun handle(command: Fail) = throw command.failure
    }

    private val mediator = StaticApplicationContext().let { context ->
        context.beanFactory.registerSingleton("fail", FailHandler())
        context.refresh()
        SpringMediator(context, context, SimpleMeterRegistry(), emptyList(), emptyList(), null)
    }

    /** What the mediator logs of [failure] failing a command: on this thread, as other tests log through it at the same time. */
    private fun loggedFor(failure: Exception): List<String> {
        val logger = LoggerFactory.getLogger(SpringMediator::class.java) as Logger
        val test = Thread.currentThread()
        val appender = object : ListAppender<ILoggingEvent>() {
            override fun append(event: ILoggingEvent) {
                if (Thread.currentThread() === test) super.append(event)
            }
        }.apply { start() }
        logger.addAppender(appender)
        try {
            assertThat(runCatching { mediator.send(Fail(failure)) }.exceptionOrNull()).isSameAs(failure)
        } finally {
            logger.detachAppender(appender)
        }
        return appender.list.map { it.formattedMessage }.filter { "Command failed" in it }
    }

    @Test
    fun `a failure is logged with its message`() {
        assertThat(loggedFor(IllegalStateException("no such catalog"))).singleElement().asString().contains("Fail", "no such catalog")
    }

    @Test
    fun `an error that quotes the JSON the caller sent is logged without it, however deep it is`() {
        val quoting = SQLException("unsupported Unicode escape sequence: {\"name\": \"Jansen", "22P05")

        for (failure in listOf(quoting, IllegalStateException("failed: ${quoting.message}", RuntimeException(quoting)))) {
            assertThat(loggedFor(failure)).singleElement().asString().contains("22P05").doesNotContain("Jansen")
        }
    }

    @Test
    fun `a command that fails elsewhere at the same time is not among them`() {
        val elsewhere = object : RuntimeException() {
            override val message: String get() {
                // Logged while this failure is: another test's command, on a thread of its own.
                Thread { runCatching { mediator.send(Fail(IllegalStateException("another test's"))) } }.apply { start() }.join()
                return "this test's"
            }
        }

        assertThat(loggedFor(elsewhere)).singleElement().asString().contains("this test's")
    }
}

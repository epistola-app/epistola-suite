// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing.metrics

import app.epistola.suite.testing.TestRuntimeLifecycle
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ApplicationListener
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.event.ContextClosedEvent
import org.springframework.context.event.ContextRefreshedEvent
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Counts and times fresh Spring `ApplicationContext` boots during a test run.
 *
 * Registered globally via `META-INF/spring.factories`, so Spring Boot applies it
 * to every context it builds. A context that is served from the test-context
 * cache (a cache hit) is NOT rebuilt, so this initializer does not run for it —
 * therefore the count equals the number of cache misses, the metric that tracks
 * test-context fragmentation.
 *
 * The initializer runs early (before the bean factory is refreshed), so the span
 * from here to the first `ContextRefreshedEvent` covers the expensive part of a
 * boot — component scan, bean instantiation, autoconfiguration, and Flyway
 * migration of the per-context database. See [TestRunMetrics].
 */
class ContextBootCounter : ApplicationContextInitializer<ConfigurableApplicationContext> {
    override fun initialize(applicationContext: ConfigurableApplicationContext) {
        TestRuntimeLifecycle.registerContext(applicationContext)
        val startNanos = System.nanoTime()
        val testClass = TestRunMetrics.currentTestClass.get()
        val startedBy = startedBy()
        TestRunMetrics.contextBoots.incrementAndGet()
        TestRunMetrics.contextOpened()
        val closed = AtomicBoolean(false)
        applicationContext.addApplicationListener(
            ApplicationListener<ContextClosedEvent> {
                if (closed.compareAndSet(false, true)) TestRunMetrics.contextClosed()
            },
        )
        val recorded = AtomicBoolean(false)
        applicationContext.addApplicationListener(
            ApplicationListener<ContextRefreshedEvent> {
                if (recorded.compareAndSet(false, true)) {
                    val nanos = System.nanoTime() - startNanos
                    TestRunMetrics.recordContextBootNanos(nanos)
                    TestRunMetrics.contextBootDetails.add(TestRunMetrics.ContextBoot(testClass, startedBy, nanos / 1_000_000))
                }
            },
        )
    }

    /**
     * What asked for this context: Spring's test context cache (a test class whose configuration no
     * live context matches), or the first frame of our own code that started an application itself.
     */
    private fun startedBy(): String {
        val frames = Thread.currentThread().stackTrace
        if (frames.any { it.className.endsWith("DefaultCacheAwareContextLoaderDelegate") }) return "test-context-cache"
        val own = frames.firstOrNull { it.className.startsWith("app.epistola") && it.className != ContextBootCounter::class.java.name }
        return own?.let { "${it.className.substringAfterLast('.')}.${it.methodName}" } ?: "unknown"
    }
}

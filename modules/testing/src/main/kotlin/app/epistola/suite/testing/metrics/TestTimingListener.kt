// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing.metrics

import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.support.descriptor.ClassSource
import org.junit.platform.launcher.TestExecutionListener
import org.junit.platform.launcher.TestIdentifier
import org.junit.platform.launcher.TestPlan
import java.io.File
import java.lang.management.ManagementFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Cross-cutting test-run metrics harness. Auto-registered via
 * `META-INF/services/org.junit.platform.launcher.TestExecutionListener`, so it
 * observes every test in every module that depends on `modules:testing` — no
 * per-test code.
 *
 * It times each test class, and at the end of the run writes a machine-readable
 * JSON report (wall time, context boots, tenant bootstraps, slowest classes) to
 * `epistola.test.metrics.outDir` and prints a compact console summary. The JSON
 * is uploaded as a CI artifact so test performance is monitorable over time and
 * regressions (like the cluster-scheduling series that added ~3 min) are caught.
 */
class TestTimingListener : TestExecutionListener {
    private val startNanosByUniqueId = ConcurrentHashMap<String, Long>()

    @Volatile
    private var planStartNanos = 0L

    @Volatile
    private var planStartCpu = JvmCpu(0, 0, 0)

    /**
     * What the test JVM has cost in processor time so far. Wall time on a shared CI runner moves by a
     * quarter between two runs of the same commit; processor time barely does, so it is the number
     * to compare two runs on.
     */
    private data class JvmCpu(val processMillis: Long, val gcMillis: Long, val jitMillis: Long) {
        operator fun minus(other: JvmCpu) = JvmCpu(processMillis - other.processMillis, gcMillis - other.gcMillis, jitMillis - other.jitMillis)
    }

    private fun jvmCpu(): JvmCpu {
        val process = (ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean)?.processCpuTime ?: 0
        val gc = ManagementFactory.getGarbageCollectorMXBeans().sumOf { maxOf(0, it.collectionTime) }
        val jit = ManagementFactory.getCompilationMXBean()?.takeIf { it.isCompilationTimeMonitoringSupported }?.totalCompilationTime ?: 0
        return JvmCpu(process / 1_000_000, gc, jit)
    }

    override fun testPlanExecutionStarted(testPlan: TestPlan) {
        planStartNanos = System.nanoTime()
        planStartCpu = jvmCpu()
        TestRunMetrics.reset()
    }

    override fun executionStarted(testIdentifier: TestIdentifier) {
        if (testIdentifier.isClassContainer()) {
            startNanosByUniqueId[testIdentifier.uniqueId] = System.nanoTime()
            TestRunMetrics.currentTestClass.set(testIdentifier.className())
        }
    }

    override fun executionFinished(testIdentifier: TestIdentifier, testExecutionResult: TestExecutionResult) {
        val start = startNanosByUniqueId.remove(testIdentifier.uniqueId) ?: return
        val millis = (System.nanoTime() - start) / 1_000_000
        TestRunMetrics.recordClassDuration(testIdentifier.className(), millis)
    }

    override fun testPlanExecutionFinished(testPlan: TestPlan) {
        if (TestRunMetrics.classDurationsMs.isEmpty()) return
        val wallMillis = (System.nanoTime() - planStartNanos) / 1_000_000
        val ranked = TestRunMetrics.classDurationsMs.entries.sortedByDescending { it.value }
        val cpu = jvmCpu() - planStartCpu
        writeJsonReport(wallMillis, cpu, ranked)
        printSummary(wallMillis, cpu, ranked)
    }

    private fun TestIdentifier.isClassContainer(): Boolean = isContainer && source.map { it is ClassSource }.orElse(false)

    private fun TestIdentifier.className(): String = source.map { (it as? ClassSource)?.className }.orElse(null) ?: displayName

    private fun writeJsonReport(wallMillis: Long, cpu: JvmCpu, ranked: List<Map.Entry<String, Long>>) {
        val outDir = System.getProperty("epistola.test.metrics.outDir") ?: return
        val label = System.getProperty("epistola.test.metrics.label") ?: "test"
        val file = File(outDir).apply { mkdirs() }
            .resolve(label.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")
        file.writeText(
            """
            |{
            |  "label": ${label.quoted()},
            |  "wallMillis": $wallMillis,
            |  "jvmCpuMillis": ${cpu.processMillis},
            |  "gcMillis": ${cpu.gcMillis},
            |  "jitMillis": ${cpu.jitMillis},
            |  "classCount": ${ranked.size},
            |  "contextBoots": ${TestRunMetrics.contextBoots.get()},
            |  "contextBootMillisTotal": ${TestRunMetrics.contextBootMillis.sum()},
            |  "contextBootMillisMax": ${TestRunMetrics.contextBootMillis.maxOrNull() ?: 0},
            |  "contextBootDetails": [
            |${TestRunMetrics.contextBootDetails.sortedByDescending { it.millis }.joinToString(",\n") { """    { "testClass": ${(it.testClass ?: "").quoted()}, "startedBy": ${it.startedBy.quoted()}, "millis": ${it.millis} }""" }}
            |  ],
            |  "contextsAliveMax": ${TestRunMetrics.contextsAliveMax.get()},
            |  "postgresStartupMillis": ${TestRunMetrics.postgresStartupMillis.get()},
            |  "tenantsCreated": ${TestRunMetrics.tenantsCreated()},
            |  "invariantChecks": ${TestRunMetrics.invariantChecks.count.get()},
            |  "invariantCheckMillisTotal": ${TestRunMetrics.invariantChecks.totalMillis()},
            |  "classes": [
            |${ranked.joinToString(",\n") { (name, millis) -> """    { "name": ${name.quoted()}, "millis": $millis }""" }}
            |  ],
            |  "commands": [
            |${dispatchJson(TestRunMetrics.commandStats)}
            |  ],
            |  "queries": [
            |${dispatchJson(TestRunMetrics.queryStats)}
            |  ]
            |}
            """.trimMargin() + "\n",
        )
    }

    private fun dispatchJson(stats: Map<String, TestRunMetrics.DispatchStat>): String = stats.entries.sortedByDescending { it.value.selfNanos.get() }.joinToString(",\n") { (name, s) ->
        """    { "name": ${name.quoted()}, "count": ${s.count.get()}, "selfMillis": ${s.selfMillis()}, "totalMillis": ${s.totalMillis()} }"""
    }

    private fun printSummary(wallMillis: Long, cpu: JvmCpu, ranked: List<Map.Entry<String, Long>>) {
        val label = System.getProperty("epistola.test.metrics.label") ?: "test"
        val sb = StringBuilder()
        sb.appendLine()
        val boots = TestRunMetrics.contextBootMillis
        sb.appendLine("──── test-run metrics [$label] ────")
        sb.appendLine(
            "wall=${wallMillis}ms  jvmCpu=${cpu.processMillis}ms (gc=${cpu.gcMillis}ms, jit=${cpu.jitMillis}ms)  classes=${ranked.size}  " +
                "tenantsCreated=${TestRunMetrics.tenantsCreated()}",
        )
        sb.appendLine(
            "contextBoots=${TestRunMetrics.contextBoots.get()} " +
                "(total=${boots.sum()}ms, max=${boots.maxOrNull() ?: 0}ms)  " +
                "postgresStartup=${TestRunMetrics.postgresStartupMillis.get()}ms  " +
                "invariantChecks=${TestRunMetrics.invariantChecks.count.get()} (total=${TestRunMetrics.invariantChecks.totalMillis()}ms)",
        )
        sb.appendLine("context boots by what started them:")
        TestRunMetrics.contextBootDetails.groupBy { it.startedBy }.entries.sortedByDescending { (_, boots) -> boots.sumOf { it.millis } }.forEach { (startedBy, boots) ->
            sb.appendLine("  ${boots.sumOf { it.millis }.toString().padStart(7)}ms  x${boots.size}  $startedBy")
        }
        sb.appendLine("slowest classes:")
        ranked.take(TOP_N).forEach { (name, millis) ->
            sb.appendLine("  ${millis.toString().padStart(7)}ms  ${name.substringAfterLast('.')}")
        }
        sb.appendLine("costliest commands (self ms = excl. nested; total = incl. nested):")
        TestRunMetrics.commandStats.entries.sortedByDescending { it.value.selfNanos.get() }.take(TOP_N).forEach { (name, s) ->
            sb.appendLine("  self=${s.selfMillis().toString().padStart(6)}ms  total=${s.totalMillis().toString().padStart(6)}ms  x${s.count.get()}  $name")
        }
        sb.append("──────────────────────────────────")
        println(sb)
    }

    private fun String.quoted(): String = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private companion object {
        const val TOP_N = 15
    }
}

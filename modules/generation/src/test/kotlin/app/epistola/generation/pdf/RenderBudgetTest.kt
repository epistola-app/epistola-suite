// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A render has a budget as a whole: at most [RenderLimits.maxElements] rendered elements and loop
 * iterations, and a deadline. Layout time grows quadratically with the number of elements, so
 * without one a template looping over a large array, or nested loops over generated ranges, holds
 * a render node for minutes to hours (EPIS-2026-009).
 */
class RenderBudgetTest {

    @Test
    fun `nested loops over generated ranges are stopped by the element budget`() {
        val error = assertFailsWith<RenderLimitExceededException> {
            assertTimeoutPreemptively(Duration.ofSeconds(30)) { render(nestedLoops(300), emptyMap(), RenderLimits.DEFAULT) }
        }
        assertTrue(error.message!!.contains("20000"), error.message)
        assertFalse(error.timedOut, "it never fits, however long it may take")
    }

    @Test
    fun `a loop over a large data array is stopped by the element budget`() {
        assertFailsWith<RenderLimitExceededException> {
            assertTimeoutPreemptively(Duration.ofSeconds(30)) { render(dataLoop(), mapOf("items" to List(80_000) { "x$it" }), RenderLimits.DEFAULT) }
        }
    }

    @Test
    fun `a render that runs past its deadline is stopped`() {
        val limits = RenderLimits(maxElements = Int.MAX_VALUE, timeout = Duration.ofSeconds(2))
        val error = assertFailsWith<RenderLimitExceededException> {
            assertTimeoutPreemptively(Duration.ofSeconds(30)) { render(dataLoop(), mapOf("items" to List(40_000) { "x$it" }), limits) }
        }
        assertTrue(error.message!!.contains("2 seconds"), error.message)
        assertTrue(error.timedOut)
    }

    @Test
    fun `an ordinary document renders within the budget`() {
        val pdf = render(dataLoop(), mapOf("items" to List(500) { "x$it" }), RenderLimits.DEFAULT)
        assertTrue(pdf.decodeToString(0, 5).startsWith("%PDF"))
    }

    @Test
    fun `the default renderer stops a runaway render instead of running for minutes`() {
        // In a JVM of its own, so an unbounded render can be killed: unbounded it takes minutes.
        val log = Files.createTempFile("render", ".log").toFile()
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(java, "-Xmx1g", "-cp", System.getProperty("java.class.path"), "app.epistola.generation.pdf.RenderBudgetTestKt")
            .redirectErrorStream(true).redirectOutput(log).start()
        val finished = process.waitFor(60, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly().waitFor()
        val output = log.readText()
        assertTrue(finished && output.contains("PROBE refused"), "finished=$finished output=$output")
    }

    private fun render(document: TemplateDocument, data: Map<String, Any?>, limits: RenderLimits): ByteArray = ByteArrayOutputStream().also {
        DirectPdfRenderer(limits = limits).render(document, data, it)
    }.toByteArray()
}

private fun text(id: String, content: String) = Node(
    id = id,
    type = "text",
    props = mapOf("content" to mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to content)))))),
)

private fun loop(id: String, slot: String, expression: Map<String, String>, alias: String) = Node(
    id = id,
    type = "loop",
    slots = listOf(slot),
    props = mapOf("expression" to expression, "itemAlias" to alias),
)

/** Two loops over `[1..n]`, one inside the other: n² paragraphs from no data at all. */
internal fun nestedLoops(n: Int) = TemplateDocument(
    root = "root",
    nodes = mapOf(
        "root" to Node(id = "root", type = "root", slots = listOf("s-root")),
        "outer" to loop("outer", "s-outer", mapOf("raw" to "[1..$n]", "language" to "jsonata"), "i"),
        "inner" to loop("inner", "s-inner", mapOf("raw" to "[1..$n]", "language" to "jsonata"), "j"),
        "t" to text("t", "{{j}}"),
    ),
    slots = mapOf(
        "s-root" to Slot(id = "s-root", nodeId = "root", name = "children", children = listOf("outer")),
        "s-outer" to Slot(id = "s-outer", nodeId = "outer", name = "children", children = listOf("inner")),
        "s-inner" to Slot(id = "s-inner", nodeId = "inner", name = "children", children = listOf("t")),
    ),
)

/** A paragraph per element of the data's `items`. */
internal fun dataLoop() = TemplateDocument(
    root = "root",
    nodes = mapOf(
        "root" to Node(id = "root", type = "root", slots = listOf("s-root")),
        "lines" to loop("lines", "s-lines", mapOf("raw" to "items", "language" to "simple_path"), "item"),
        "t" to text("t", "Line {{item}}"),
    ),
    slots = mapOf(
        "s-root" to Slot(id = "s-root", nodeId = "root", name = "children", children = listOf("lines")),
        "s-lines" to Slot(id = "s-lines", nodeId = "lines", name = "children", children = listOf("t")),
    ),
)

/** Child-JVM entry for [RenderBudgetTest]: 90,000 paragraphs, rendered with the renderer's defaults. */
fun main() {
    try {
        DirectPdfRenderer().render(nestedLoops(300), emptyMap(), ByteArrayOutputStream())
        println("PROBE rendered")
    } catch (e: RuntimeException) {
        println("PROBE refused: ${e::class.simpleName}: ${e.message}")
    }
}

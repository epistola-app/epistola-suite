// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.generation.testing.RegistryExamples
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Data is data (#1564): a value in the data of a document is printed, never read as an expression.
 * Every block type's registry example is rendered with each string in its sample data replaced by a
 * reference to a field the data holds and an expression, so a block that evaluates what it was given
 * shows the field's value in the PDF.
 */
class HostileDataRenderingTest {
    private val renderer = DirectPdfRenderer()

    private val hostile = "{{secret}} {{1+1}}"

    /** Every string in [value], at any depth, replaced by [hostile]. */
    private fun hostile(value: Any?): Any? = when (value) {
        is String -> hostile
        is Map<*, *> -> value.mapValues { hostile(it.value) }
        is Iterable<*> -> value.map { hostile(it) }
        else -> value
    }

    private fun hostileData(): Map<String, Any?> {
        @Suppress("UNCHECKED_CAST")
        val replaced = hostile(RegistryExamples.sampleData) as Map<String, Any?>
        return replaced + ("secret" to SECRET)
    }

    private fun textOf(pdf: ByteArray): String = PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { document ->
        (1..document.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(document.getPage(it)) }
    }

    @Test
    fun `no block type shows a field's value because a value in the data refers to it`() {
        val data = hostileData()
        val leaks = mutableListOf<String>()
        val notRendered = mutableListOf<String>()
        var printedAsTyped = 0

        for (example in RegistryExamples.all()) {
            val text = try {
                val output = ByteArrayOutputStream()
                renderer.render(example.document, data, output)
                textOf(output.toByteArray())
            } catch (e: Exception) {
                // Hostile text can be a value a block cannot use (a date, a link). That is not a leak.
                notRendered += "${example.id}: ${e.javaClass.simpleName}"
                continue
            }
            if (text.contains(SECRET)) leaks += example.id
            if (text.contains("{{secret}}")) printedAsTyped++
        }

        assertEquals(emptyList(), leaks, "blocks that evaluated a value from the data")
        assertTrue(printedAsTyped > 0, "the sweep should show hostile text printed as typed in at least one block; not rendered: $notRendered")
    }

    private companion object {
        const val SECRET = "S3CRET"
    }
}

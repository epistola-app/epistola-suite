// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing

import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import java.io.ByteArrayInputStream

/** A rendered PDF read back as text, so a test asserts on what a reader of the document would see. */
object PdfText {
    fun of(pdf: ByteArray): String = PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { document ->
        (1..document.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(document.getPage(it)) }
    }
}

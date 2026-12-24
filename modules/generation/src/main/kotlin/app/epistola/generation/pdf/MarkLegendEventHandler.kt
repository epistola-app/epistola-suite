// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import com.itextpdf.kernel.pdf.canvas.CanvasArtifact
import com.itextpdf.kernel.pdf.canvas.PdfCanvas
import com.itextpdf.kernel.pdf.event.AbstractPdfDocumentEvent
import com.itextpdf.kernel.pdf.event.AbstractPdfDocumentEventHandler
import com.itextpdf.kernel.pdf.event.PdfDocumentEvent
import com.itextpdf.layout.Canvas
import com.itextpdf.layout.element.Paragraph
import com.itextpdf.layout.properties.TextAlignment

/**
 * Says at the bottom of every page of a marked preview what its markings mean. In the page margin,
 * under the watermark's footer line, and an artifact like it: it is not part of the document.
 */
internal class MarkLegendEventHandler(private val legend: Paragraph) : AbstractPdfDocumentEventHandler() {
    override fun onAcceptedEvent(event: AbstractPdfDocumentEvent) {
        val page = (event as? PdfDocumentEvent)?.page ?: return
        val pageSize = page.pageSize
        val canvas = PdfCanvas(page.newContentStreamAfter(), page.resources, event.document)
        canvas.saveState()
        canvas.openTag(CanvasArtifact())
        try {
            Canvas(canvas, pageSize).use {
                it.showTextAligned(legend, pageSize.left + pageSize.width / 2f, pageSize.bottom + BOTTOM, TextAlignment.CENTER)
            }
        } finally {
            canvas.closeTag()
            canvas.restoreState()
            canvas.release()
        }
    }

    private companion object {
        /** Distance (pt) from the page edge, under the watermark's footer line. */
        const val BOTTOM = 8f
    }
}

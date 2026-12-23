// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import com.itextpdf.layout.layout.LayoutContext
import com.itextpdf.layout.layout.LayoutResult
import com.itextpdf.layout.renderer.IRenderer
import com.itextpdf.layout.renderer.LineRenderer
import com.itextpdf.layout.renderer.ListRenderer
import com.itextpdf.layout.element.List as ListElement

/**
 * A list whose markers fill a column [column] points wide, each right-aligned in it (#1509).
 *
 * iText starts a list's text after its widest marker, so a numbered, a roman and a bulleted list
 * each started theirs elsewhere. A marker that reports the column's width puts every list's text at
 * the same place, as the editor shows it. A marker wider than the column keeps its own width, so
 * that list's column grows, for it alone.
 */
class MarkerColumnListRenderer(
    private val list: ListElement,
    private val column: Float,
) : ListRenderer(list) {

    override fun makeListSymbolRenderer(index: Int, renderer: IRenderer): IRenderer? {
        val symbol = super.makeListSymbolRenderer(index, renderer)
        if (symbol !is LineRenderer) return symbol
        // iText wraps a text marker in a line of its own; the same children in a line of the
        // column's width, so the list measures every marker as that wide.
        return MarkerLineRenderer(column).also { line ->
            symbol.childRenderers.forEach(line::addChild)
            symbol.getOwnProperty<Any>(UNDERLINE)?.let { line.setProperty(UNDERLINE, it) }
        }
    }

    override fun getNextRenderer(): IRenderer = MarkerColumnListRenderer(list, column)

    /** A marker's line, at least [column] wide, its text right-aligned in it. */
    private class MarkerLineRenderer(private val column: Float) : LineRenderer() {
        override fun layout(layoutContext: LayoutContext): LayoutResult {
            val result = super.layout(layoutContext)
            val box = occupiedArea?.bBox ?: return result
            val room = column - box.width
            if (room > 0) {
                childRenderers.forEach { it.move(room, 0f) }
                box.setWidth(column)
            }
            return result
        }

        override fun getNextRenderer(): IRenderer = MarkerLineRenderer(column)
    }

    private companion object {
        const val UNDERLINE = com.itextpdf.layout.properties.Property.UNDERLINE
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.template.model.Node
import app.epistola.template.model.TemplateDocument
import com.itextpdf.layout.element.IElement

/**
 * Renders a "loop" node to iText elements.
 *
 * Iterates over the specified array/collection and renders slot children for each item.
 *
 * Props:
 * - `expression`: Expression object stored as Map (with "raw" and optional "language" keys)
 * - `itemAlias`: String (defaults to "item")
 * - `indexAlias`: String (optional)
 */
class LoopNodeRenderer : NodeRenderer {
    override fun render(
        node: Node,
        document: TemplateDocument,
        context: RenderContext,
        registry: NodeRendererRegistry,
    ): List<IElement> {
        // Extract loop expression from props
        val expression = extractExpression(node.props?.get("expression"), context.defaultExpressionLanguage)
            ?: return emptyList()

        val items = LoopItems.of(node, expression, context)

        if (items.isEmpty()) return items.marked(emptyList())

        val results = mutableListOf<IElement>()

        // Render slot children for each item
        for (index in 0 until items.size) {
            // An iteration costs even when its slot is empty: a loop over a huge array is stopped too.
            context.budget.charge()

            if (items.isPlaceholder(index)) items.placeholderNote?.let(results::add)

            val childContext = context.copy(loopContext = items.variables(index, context))

            // Render all slots with new context
            val childElements = registry.renderSlots(node, document, childContext)
            results.addAll(childElements)
        }

        return items.marked(results)
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.generation.marking.AbsentValue
import app.epistola.generation.marking.DataFault
import app.epistola.generation.marking.Traced
import app.epistola.template.model.Expression
import app.epistola.template.model.Node
import com.itextpdf.layout.element.IElement
import com.itextpdf.layout.element.Paragraph

/**
 * What a `loop`, `datalist` or `datatable` repeats over, with the loop variables of each item.
 *
 * In a marked render the last item may be a placeholder: one item whose values are all marked, where
 * the data has too few items or something that is not a list, so the layout of an item still shows.
 *
 * @property placeholderNote Says what is wrong, to go with the placeholder; null without one
 */
internal class LoopItems private constructor(
    private val node: Node,
    private val values: List<Any?>,
    val placeholderNote: Paragraph?,
    private val around: (List<IElement>) -> List<IElement>,
) {
    val size: Int get() = values.size

    fun isEmpty(): Boolean = values.isEmpty()

    fun isPlaceholder(index: Int): Boolean = placeholderNote != null && index == values.lastIndex

    /** The loop variables inside the item at [index], over those of [outer]. */
    fun variables(index: Int, outer: RenderContext): Map<String, Any?> {
        val itemAlias = node.props?.get("itemAlias") as? String ?: "item"
        val indexAlias = node.props?.get("indexAlias") as? String
        val last = values.lastIndex
        val item = values[index]
        return outer.loopContext.toMutableMap().apply {
            put(itemAlias, item)
            put("${itemAlias}_index", index)
            put("${itemAlias}_first", index == 0)
            put("${itemAlias}_last", index == last)
            // Add explicit index alias if provided
            if (indexAlias != null) put(indexAlias, index)
        }
    }

    /** [elements], what the node rendered, with the marking its list calls for. */
    fun marked(elements: List<IElement>): List<IElement> = around(elements)

    companion object {
        fun of(node: Node, expression: Expression, context: RenderContext): LoopItems {
            val marking = context.marking
                ?: return LoopItems(node, context.expressionEvaluator.evaluateIterable(expression, context.effectiveData, context.loopContext), null) { it }

            val outcome = marking.evaluate(context.expressionEvaluator, expression.raw, expression.language, context.effectiveData, context.loopContext)
            val found = when (val value = outcome.shown) {
                null -> emptyList()
                is List<*> -> value
                else -> listOf(value)
            }
            val items = marking.tracer.items(outcome, found)
            // What was read for an object the expression built is marked where its members are used.
            val list = marking.tracer.aroundItems(outcome, found)
            val missing = list.missing
            val invalid = list.invalid
            // An item that is itself missing already stands in the list, and is marked there.
            val alreadyShown = found.any { it is AbsentValue } && missing.none { it.lacking is DataFault.Lacking.Items }
            return when {
                missing.isNotEmpty() && !alreadyShown -> {
                    val lacking = missing.firstNotNullOfOrNull { it.lacking as? DataFault.Lacking.Items }
                    val names = marking.names(missing)
                    val why = lacking?.let { if (it.count == 1) "1 more item needed in $names" else "${it.count} more items needed in $names" } ?: "Example item, because $names is missing"
                    val item = marking.tracer.placeholderItem(missing.firstOrNull { it.lacking is DataFault.Lacking.Items } ?: missing.first(), items.size)
                    LoopItems(node, items + item, marking.note(MarkStyle.MISSING, why)) { it }
                }

                invalid.isNotEmpty() && !isList(outcome) ->
                    LoopItems(node, listOf(marking.tracer.placeholderItem(invalid.first(), 0)), marking.note(MarkStyle.INVALID, "Example item, because ${marking.names(invalid)} is invalid")) { it }

                invalid.isNotEmpty() -> LoopItems(node, items, null) { marking.framed(MarkStyle.INVALID, marking.faultText(list), it) }

                marking.markUsage && list.usesData -> LoopItems(node, items, null) {
                    marking.framed(MarkStyle.EVALUATED, (if (items.isEmpty()) "Empty: " else "Repeats: ") + marking.names(list), it)
                }

                else -> LoopItems(node, items, null) { it }
            }
        }

        /**
         * Whether an expression over invalid data still gave items: a list did, and so did a value
         * computed from it. Nothing at all, or the wrong value itself, is not a list of items.
         */
        private fun isList(outcome: Traced): Boolean = when (val value = outcome.shown) {
            null -> false
            is List<*> -> true
            else -> value !is AbsentValue && outcome.uses.none { it.faults.isNotEmpty() && it.value === value }
        }
    }
}

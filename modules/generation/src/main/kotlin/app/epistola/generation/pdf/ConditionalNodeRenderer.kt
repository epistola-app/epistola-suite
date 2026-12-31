// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.generation.expression.ExpressionEvaluator
import app.epistola.template.model.Expression
import app.epistola.template.model.Node
import app.epistola.template.model.TemplateDocument
import com.itextpdf.layout.element.IElement

/**
 * Renders a "conditional" node to iText elements.
 *
 * Renders its body (every slot but `else`) when the condition holds (or does not, if inverse is
 * set), and otherwise its `else` slot, when it has one (contract `2.0.0-alpha.3`).
 *
 * Props:
 * - `condition`: Expression object stored as Map (with "raw" and optional "language" keys)
 * - `inverse`: Boolean (optional, defaults to false)
 */
class ConditionalNodeRenderer : NodeRenderer {
    override fun render(
        node: Node,
        document: TemplateDocument,
        context: RenderContext,
        registry: NodeRendererRegistry,
    ): List<IElement> {
        // Extract condition expression from props
        val expression = extractExpression(node.props?.get("condition"), context.defaultExpressionLanguage)
            ?: return emptyList()

        val inverse = node.props?.get("inverse") as? Boolean ?: false

        val (otherwise, body) = node.slots.partition { document.slots[it]?.name == ELSE_SLOT }
        context.marking?.let { return renderMarked(it, expression, inverse, body, otherwise, document, context, registry) }

        // Evaluate the condition
        val conditionResult = context.expressionEvaluator.evaluateCondition(
            expression,
            context.effectiveData,
            context.loopContext,
        )

        // Apply inverse if needed
        val shouldRender = if (inverse) !conditionResult else conditionResult

        return (if (shouldRender) body else otherwise).flatMap { registry.renderSlot(it, document, context) }
    }

    /**
     * As [render], with the condition's part in it marked. When missing or invalid data leaves the
     * condition undecided, both outcomes show, so that nothing the document could say is hidden.
     */
    private fun renderMarked(
        marking: RenderMarking,
        expression: Expression,
        inverse: Boolean,
        body: List<String>,
        otherwise: List<String>,
        document: TemplateDocument,
        context: RenderContext,
        registry: NodeRendererRegistry,
    ): List<IElement> {
        fun rendered(slots: List<String>) = slots.flatMap { registry.renderSlot(it, document, context) }
        val outcome = marking.evaluate(context.expressionEvaluator, expression.raw, expression.language, context.effectiveData, context.loopContext)
        val style = when {
            outcome.missing.isNotEmpty() -> MarkStyle.MISSING
            outcome.invalid.isNotEmpty() -> MarkStyle.INVALID
            else -> MarkStyle.EVALUATED
        }
        if (style == MarkStyle.MISSING || (style == MarkStyle.INVALID && outcome.shown == null)) {
            val why = "conditional on ${marking.faultText(outcome)}"
            val alternative = rendered(otherwise)
            return marking.framed(style, "Shown, $why", rendered(body)) +
                if (alternative.isEmpty()) emptyList() else marking.framed(style, "Otherwise, $why", alternative)
        }
        val holds = ExpressionEvaluator.isTruthy(marking.tracer.untraced { outcome.shown })
        val elements = rendered(if (holds != inverse) body else otherwise)
        if (style == MarkStyle.EVALUATED && (!marking.markUsage || !outcome.usesData)) return elements
        val why = if (style == MarkStyle.INVALID) marking.faultText(outcome) else marking.names(outcome)
        return marking.framed(style, (if (elements.isEmpty()) "Left out, because of " else "Shown, because of ") + why, elements)
    }

    companion object {
        /** The slot a conditional renders when its condition does not hold. */
        const val ELSE_SLOT = "else"
    }
}

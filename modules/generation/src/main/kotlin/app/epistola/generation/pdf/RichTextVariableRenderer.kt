// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.generation.expression.UnsupportedExpressionLanguages
import app.epistola.template.model.Node
import app.epistola.template.model.TemplateDocument
import com.itextpdf.layout.element.Div
import com.itextpdf.layout.element.IElement
import org.slf4j.LoggerFactory

/**
 * Renders a `richTextVariable` node — resolves its `binding` against the data
 * via [CompositeExpressionEvaluator][app.epistola.generation.expression.CompositeExpressionEvaluator],
 * expects a ProseMirror rich-text doc, and feeds it through [ProseMirrorConverter]
 * to emit block-level iText elements (paragraphs, lists, marks). The doc's text is
 * printed as it is sent; a doc with an `expression` node fails the render.
 *
 * Props:
 *   - `binding` — expression resolving to a rich-text doc (`{ type: 'doc', content: [...] }`)
 *   - `language` — ignored except that `javascript` fails the render: the binding is always
 *     evaluated in the context's default expression language (JSONata)
 *
 * If the binding resolves to a non-doc value (null, plain string, primitive),
 * the renderer emits an empty Div and logs at debug. This is intentionally
 * forgiving: previewing a template with missing example data should not abort
 * generation.
 */
class RichTextVariableRenderer : NodeRenderer {

    override fun render(
        node: Node,
        document: TemplateDocument,
        context: RenderContext,
        registry: NodeRendererRegistry,
    ): List<IElement> {
        val div = Div()

        StyleApplicator.applyStylesWithPreset(
            div,
            node.styles?.filterNonNullValues(),
            node.stylePreset,
            context.blockStylePresets,
            context.inheritedStyles,
            context.fontCache,
            context.componentDefaults("richTextVariable")
                ?: context.componentDefaults("text"),
            context.renderingDefaults.baseFontSizePt,
            context.spacingUnit,
            mergedFontSelection = context.renderingDefaults.mergedFontSelection,
            applyLetterSpacing = context.renderingDefaults.applyLetterSpacing,
        )

        val binding = (node.props?.get("binding") as? String)?.trim().orEmpty()
        if (binding.isEmpty()) {
            log.debug("richTextVariable node has no binding node={}", node.id)
            return listOf(div)
        }

        // A JavaScript binding fails the render; it is never evaluated as JSONata.
        UnsupportedExpressionLanguages.rejectJavaScript(node.props?.get("language") as? String)
        val language = context.defaultExpressionLanguage

        val value = context.expressionEvaluator.evaluate(
            binding,
            language,
            context.effectiveData,
            context.loopContext,
        )

        if (!isRichTextDoc(value)) {
            log.debug(
                "richTextVariable binding did not resolve to a rich-text doc binding={} type={}",
                binding,
                value?.javaClass?.simpleName,
            )
            return listOf(div)
        }

        @Suppress("UNCHECKED_CAST")
        val doc = value as Map<String, Any>
        requireNoExpressions(doc)

        val rawStyles = buildMap<String, Any> {
            putAll(context.inheritedStyles)
            StyleApplicator.resolveBlockStyles(
                context.blockStylePresets,
                node.stylePreset,
                node.styles?.filterNonNullValues(),
            )?.let { putAll(it) }
        }
        val resolvedStyles = buildMap<String, Any> {
            rawStyles["lineHeight"]?.toString()?.toFloatOrNull()?.let {
                put("lineHeight", it)
            }
            // Forward the resolved font face so bound rich-text headings and
            // bold/italic marks render in the selected family (see TextNodeRenderer).
            rawStyles["fontFamily"]?.let { put("fontFamily", it) }
            rawStyles["fontWeight"]?.let { put("fontWeight", it) }
            rawStyles["fontStyle"]?.let { put("fontStyle", it) }
            put("listItemSpacing", resolveListItemSpacing(node, context))
            // A list's markers follow the text's alignment (#1509); its paragraphs already did,
            // through the block.
            rawStyles["textAlign"]?.let { put("textAlign", it) }
        }

        val elements = context.proseMirrorConverter.convert(
            doc,
            context.effectiveData,
            context.loopContext,
            context.fontCache,
            resolvedStyles,
        )

        for (element in elements) {
            div.add(element)
        }

        return listOf(div)
    }

    /**
     * Rich text in the data is printed as it is sent, so it may not hold an `expression` node: the
     * rich-text schemas leave them out, and evaluating one would let whoever wrote the data read
     * the rest of it (#1564).
     */
    private fun requireNoExpressions(node: Map<*, *>) {
        require(node["type"] != TemplateParser.EXPRESSION_NODE) {
            "Rich text in the data may not contain an expression"
        }
        (node["content"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach(::requireNoExpressions)
    }

    private fun isRichTextDoc(value: Any?): Boolean {
        @Suppress("UNCHECKED_CAST")
        val map = value as? Map<String, Any?> ?: return false
        if (map["type"] != "doc") return false
        return map["content"] is List<*>
    }

    companion object {
        private val log = LoggerFactory.getLogger(RichTextVariableRenderer::class.java)
    }
}

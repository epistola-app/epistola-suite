// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import app.epistola.template.model.TemplateDocument

/**
 * Prepares a template for the render. Only the template goes through here, never the data, and the
 * stored template is not changed.
 */
internal object TemplateParser {

    const val EXPRESSION_NODE = "expression"

    private val EXPRESSION_IN_TEXT = Regex("""\{\{(.+?)\}\}""")

    fun parse(document: TemplateDocument): TemplateDocument = splitEmbeddedExpressions(document)

    /**
     * Turns every `{{…}}` written as text into an `expression` node. The editor inserts one when an
     * author types `{{`, but pasted text and text written over REST or MCP can hold `{{…}}` as plain
     * text. After this step the render evaluates `expression` nodes only and prints all text as it
     * is, so text from the data is never evaluated (#1564).
     */
    private fun splitEmbeddedExpressions(document: TemplateDocument): TemplateDocument = document.copy(
        nodes = document.nodes.mapValues { (_, node) ->
            val content = node.props?.get("content").asProseMirrorNode() ?: return@mapValues node
            node.copy(props = node.props.orEmpty() + ("content" to split(content)))
        },
    )

    private fun split(node: Map<String, Any?>): Map<String, Any?> {
        val children = node["content"] as? List<*> ?: return node
        val splitChildren = children.flatMap { child ->
            val childNode = child.asProseMirrorNode() ?: return@flatMap listOf(child)
            if (childNode["type"] == "text") splitText(childNode) else listOf(split(childNode))
        }
        return node + ("content" to splitChildren)
    }

    /** `Dear {{name}},` becomes the text `Dear `, an expression `name` and the text `,`, each with the text's marks. */
    private fun splitText(textNode: Map<String, Any?>): List<Map<String, Any?>> {
        val text = textNode["text"] as? String ?: return listOf(textNode)
        val parts = mutableListOf<Map<String, Any?>>()
        var start = 0
        for (match in EXPRESSION_IN_TEXT.findAll(text)) {
            if (match.range.first > start) parts += textNode + ("text" to text.substring(start, match.range.first))
            parts += expressionNode(match.groupValues[1], textNode["marks"])
            start = match.range.last + 1
        }
        if (start < text.length) parts += textNode + ("text" to text.substring(start))
        return parts
    }

    private fun expressionNode(expression: String, marks: Any?): Map<String, Any?> = buildMap {
        put("type", EXPRESSION_NODE)
        put("attrs", mapOf("expression" to expression))
        if (marks != null) put("marks", marks)
    }

    @Suppress("UNCHECKED_CAST")
    private fun Any?.asProseMirrorNode(): Map<String, Any?>? = this as? Map<String, Any?>
}

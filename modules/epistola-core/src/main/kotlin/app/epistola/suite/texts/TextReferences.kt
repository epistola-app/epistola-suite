// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextFields
import app.epistola.suite.catalog.revisions.ContentReference
import app.epistola.suite.datatypes.DataTypeReferences
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode

/**
 * What texts refer to and what refers to texts, for the reference index (ADR 0059): a template refers
 * to each text a `standardText` block in its data examples names, never to the texts an offer's tags
 * reach; a text refers to its data type.
 */
object TextReferences {
    /**
     * The texts [examples] (a template's data examples, `{key, name, data}`, null for none) name in a
     * `standardText` block: by its key, in the catalog its `catalog` alias names (null for the
     * template's own). A text an offer reaches by a tag is not one: deleting it leaves the offer
     * meaning fewer texts, not a dangling name.
     */
    fun inExamples(examples: JsonNode?): Set<ContentReference> = buildSet {
        blocks(examples).forEach { attrs ->
            val key = attrs.text("text") ?: return@forEach
            add(ContentReference(attrs.text("catalog"), TextStore.TEXT, key))
        }
    }

    /**
     * Points each `standardText` block in [examples] (changed in place) for which [to] gives another
     * text at that one, as relocation does to what names a moved resource (ADR 0042). True when one
     * changed.
     */
    fun repointExamples(examples: JsonNode?, to: (ContentReference) -> ContentReference?): Boolean {
        var changed = false
        blocks(examples).forEach { attrs ->
            val key = attrs.text("text") ?: return@forEach
            val moved = to(ContentReference(attrs.text("catalog"), TextStore.TEXT, key)) ?: return@forEach
            attrs.put("text", moved.key)
            if (moved.alias == null) attrs.remove("catalog") else attrs.put("catalog", moved.alias)
            changed = true
        }
        return changed
    }

    /** The data type a text (its wire form, as stored) is written against, when it has one. */
    fun ofText(text: JsonNode): Set<ContentReference> = DataTypeReferences.inSchema(text.get("dataType"))

    /** The `attrs` of every `standardText` block in [node], at any depth. */
    private fun blocks(node: JsonNode?): List<ObjectNode> = buildList {
        fun walk(current: JsonNode?) {
            when {
                current == null -> return

                current.isArray -> current.forEach(::walk)

                current.isObject -> {
                    if (current.text("type") == TextFields.STANDARD_TEXT) (current.get("attrs") as? ObjectNode)?.let(::add)
                    current.properties().forEach { (_, child) -> walk(child) }
                }
            }
        }
        walk(node)
    }

    private fun JsonNode.text(field: String): String? = get(field)?.takeIf { it.isString }?.asString()?.takeIf { it.isNotBlank() }
}

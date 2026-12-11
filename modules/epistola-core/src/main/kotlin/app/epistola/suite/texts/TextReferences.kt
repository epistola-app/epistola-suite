// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextFields
import app.epistola.suite.catalog.revisions.ContentReference
import app.epistola.suite.datatypes.DataTypeReferences
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ArrayNode

/**
 * What texts refer to and what refers to texts, for the reference index (ADR 0059): a template refers
 * to each text its data contract names by key in an offer ([TextFields.TEXTS]), never to the texts a
 * tag reaches; a text refers to its data type.
 */
object TextReferences {
    private val mapper = JsonMapper.builder().build()

    /**
     * The texts [schema] (a data contract, null for none) names by key: a text is always its
     * template's own catalog's, so a reference names no alias. A text reached by a tag is not one:
     * deleting it leaves the offer meaning fewer texts, not a dangling name.
     */
    fun inSchema(schema: JsonNode?): Set<ContentReference> {
        if (schema == null || !schema.isObject) return emptySet()

        @Suppress("UNCHECKED_CAST")
        val map = mapper.convertValue(schema, Map::class.java) as Map<String, Any?>
        return TextFields.inSchema(map).flatMap { field -> field.offer.texts.map { ContentReference(null, TextStore.TEXT, it) } }.toSet()
    }

    /**
     * Renames in [schema] (a data contract) the texts it names by key that [to] moves, and says whether
     * any was. Only a text that stays in the template's own catalog can be followed: an offer holds a
     * key and no alias, so one [to] answers with an alias is left as it is (the move planner refuses
     * to part a text from a template naming it).
     */
    fun repointSchema(schema: JsonNode?, to: (ContentReference) -> ContentReference?): Boolean {
        var changed = false
        fun walk(node: JsonNode?) {
            when {
                node == null -> return

                node.isArray -> node.forEach(::walk)

                node.isObject -> {
                    val texts = node.get(TextFields.TEXTS)?.get("texts") as? ArrayNode
                    if (texts != null) {
                        for (index in 0 until texts.size()) {
                            val key = texts.get(index).takeIf { it.isString }?.asString() ?: continue
                            val moved = to(ContentReference(null, TextStore.TEXT, key)) ?: continue
                            if (moved.alias == null && moved.key != key) {
                                texts.set(index, moved.key)
                                changed = true
                            }
                        }
                    }
                    node.properties().forEach { (name, child) -> if (name != TextFields.TEXTS) walk(child) }
                }
            }
        }
        walk(schema)
        return changed
    }

    /** The data type a text (its wire form, as stored) is written against, when it has one. */
    fun ofText(text: JsonNode): Set<ContentReference> = DataTypeReferences.inSchema(text.get("dataType"))
}

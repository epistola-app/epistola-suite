// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextFields
import app.epistola.suite.catalog.revisions.ContentReference
import app.epistola.suite.datatypes.DataTypeReferences
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode

/**
 * What texts refer to and what refers to texts, for the reference index (ADR 0059): a template refers
 * to each text a `value` node in its data examples names, and to each text a source of a field's
 * offer lists by key; never to the texts an offer's tags reach, nor to those `attrs.texts` counts. A
 * text refers to the data types of its roles.
 */
object TextReferences {
    /**
     * The texts [examples] (a template's data examples, `{key, name, data}`, null for none) name in a
     * `value` node: by its key, in the catalog its `catalog` alias names (null for the template's
     * own). A text an offer reaches by a tag is not one: deleting it leaves the offer meaning fewer
     * texts, not a dangling name.
     */
    fun inExamples(examples: JsonNode?): Set<ContentReference> = buildSet {
        blocks(examples).forEach { attrs ->
            val key = attrs.text("text") ?: return@forEach
            add(ContentReference(attrs.text("catalog"), TextStore.TEXT, key))
        }
    }

    /**
     * Points each `value` node in [examples] (changed in place) for which [to] gives another text at
     * that one, as relocation does to what names a moved resource (ADR 0042). True when one changed.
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

    /**
     * The texts the offers in [dataModel] (a template's data contract) list by key: each in the
     * catalog its source names (null for the template's own). A key listed in a source for every
     * catalog (`*`) names no one catalog, so it is no reference; a release still checks that it is
     * found in one.
     */
    fun inOffers(dataModel: JsonNode?): Set<ContentReference> = buildSet {
        sources(dataModel).forEach { source ->
            val catalog = source.text("catalog")
            if (catalog == ANY_TEXT_CATALOG) return@forEach
            source.get("texts")?.forEach { key -> key.takeIf { it.isString }?.asString()?.let { add(ContentReference(catalog, TextStore.TEXT, it)) } }
        }
    }

    /**
     * Points each key a source of an offer in [dataModel] (changed in place) lists at the text [to]
     * gives instead, as relocation does to what names a moved resource (ADR 0042). A text that moved
     * to another catalog leaves its source for one of that catalog's: one that lists keys, or a new
     * one; a source left with neither keys nor tags goes, since it would take every text. True when
     * one changed.
     */
    fun repointOffers(dataModel: JsonNode?, to: (ContentReference) -> ContentReference?): Boolean {
        var changed = false
        offers(dataModel).forEach { offer ->
            val sources = offer.get("sources") as? ArrayNode ?: return@forEach
            sources.toList().filterIsInstance<ObjectNode>().forEach { source ->
                val catalog = source.text("catalog")
                val keys = source.get("texts") as? ArrayNode
                if (catalog == ANY_TEXT_CATALOG || keys == null) return@forEach
                keys.toList().mapNotNull { it.takeIf { k -> k.isString }?.asString() }.forEach { key ->
                    val moved = to(ContentReference(catalog, TextStore.TEXT, key)) ?: return@forEach
                    changed = true
                    remove(keys, key)
                    val target = if (moved.alias == catalog) source else listingSource(sources, moved.alias)
                    val targetKeys = target.get("texts") as? ArrayNode ?: target.putArray("texts")
                    if (targetKeys.none { it.isString && it.asString() == moved.key }) targetKeys.add(moved.key)
                }
                if (keys.isEmpty) {
                    source.remove("texts")
                    if (source.get("tags") == null) sources.removeIf { it === source }
                }
            }
        }
        return changed
    }

    /** A source of [sources] for the catalog [alias] that lists keys, added when there is none. */
    private fun listingSource(sources: ArrayNode, alias: String?): ObjectNode = sources
        .filterIsInstance<ObjectNode>()
        .firstOrNull { it.text("catalog") == alias && it.get("texts") is ArrayNode }
        ?: sources.addObject().also { created -> alias?.let { created.put("catalog", it) } }

    private fun remove(keys: ArrayNode, key: String) {
        val index = keys.indexOfFirst { it.isString && it.asString() == key }
        if (index >= 0) keys.remove(index)
    }

    /** The data types of a text's roles (its wire form, as stored). */
    fun ofText(text: JsonNode): Set<ContentReference> = roleTypes(text).flatMap { DataTypeReferences.inSchema(it) }.toSet()

    /** Points the data type of each role of [text] (changed in place) that [to] moves. True when one changed. */
    fun repointRoles(text: ObjectNode, to: (ContentReference) -> ContentReference?): Boolean = roleTypes(text).map { DataTypeReferences.repointSchema(it, to) }.any { it }

    private fun roleTypes(text: JsonNode): List<JsonNode> = text.get("roles")?.takeIf { it.isObject }?.properties()?.mapNotNull { (_, role) -> role.get("type") }.orEmpty()

    /** Every offer (`x-epistola-texts`) in [schema], at any depth. */
    private fun offers(schema: JsonNode?): List<ObjectNode> = buildList {
        fun walk(current: JsonNode?) {
            when {
                current == null -> return

                current.isArray -> current.forEach(::walk)

                current.isObject -> current.properties().forEach { (name, child) ->
                    if (name == TextFields.TEXTS) (child as? ObjectNode)?.let(::add) else walk(child)
                }
            }
        }
        walk(schema)
    }

    /** Every source of every offer in [schema]. */
    private fun sources(schema: JsonNode?): List<ObjectNode> = offers(schema).flatMap { (it.get("sources") as? ArrayNode)?.filterIsInstance<ObjectNode>().orEmpty() }

    /** The `attrs` of every `value` node in [node], at any depth. */
    private fun blocks(node: JsonNode?): List<ObjectNode> = buildList {
        fun walk(current: JsonNode?) {
            when {
                current == null -> return

                current.isArray -> current.forEach(::walk)

                current.isObject -> {
                    if (current.text("type") == TextFields.VALUE) (current.get("attrs") as? ObjectNode)?.let(::add)
                    current.properties().forEach { (_, child) -> walk(child) }
                }
            }
        }
        walk(node)
    }

    private fun JsonNode.text(field: String): String? = get(field)?.takeIf { it.isString }?.asString()?.takeIf { it.isNotBlank() }
}

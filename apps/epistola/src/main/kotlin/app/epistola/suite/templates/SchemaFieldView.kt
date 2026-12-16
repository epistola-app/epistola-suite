// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates

import app.epistola.suite.htmx.UiText
import app.epistola.suite.templates.contracts.schemaType
import app.epistola.suite.templates.validation.RefTypeRegistry
import tools.jackson.databind.node.ObjectNode

/** A data contract field as the read-only contract view lists it. */
data class SchemaFieldView(
    val path: String,
    val name: String,
    /** The type as the contract editor names it: a date is "Date", not "string". */
    val type: UiText,
    val required: Boolean,
    val description: String?,
    val depth: Int,
    /** The sources a rich-text field offers standard texts from (`x-epistola-texts`); empty for any other field. */
    val offerSources: List<OfferSourceView> = emptyList(),
)

/**
 * One source of a field's offer: its [catalog] (null for the template's own, `*` for the own and every
 * one it declares, else an alias), the texts it lists by key and the tags it takes; every text of
 * its catalogs when it names neither.
 */
data class OfferSourceView(val catalog: String?, val texts: List<String>, val tags: List<String>) {
    val everyCatalog: Boolean get() = catalog == "*"
    val everyText: Boolean get() = texts.isEmpty() && tags.isEmpty()
}

/**
 * The contract's fields in order, each nested field after its parent with a [SchemaFieldView.depth]
 * one deeper: the object's properties, or those of a list's items when they are objects.
 */
fun schemaFieldViews(dataModel: ObjectNode): List<SchemaFieldView> = collectFields(dataModel, prefix = "", depth = 0)

private fun collectFields(dataModel: ObjectNode, prefix: String, depth: Int): List<SchemaFieldView> {
    val properties = dataModel.get("properties") as? ObjectNode ?: return emptyList()
    val required: Set<String> = buildSet { dataModel.get("required")?.forEach { add(it.asString()) } }
    return properties.properties().flatMap { (name, node) ->
        val prop = node as? ObjectNode ?: return@flatMap emptyList()
        val path = if (prefix.isEmpty()) name else "$prefix.$name"
        val field = SchemaFieldView(
            path = path,
            name = name,
            type = fieldType(prop),
            required = name in required,
            description = prop.get("description")?.asString(),
            depth = depth,
            offerSources = offerSources(prop),
        )
        val items = prop.get("items") as? ObjectNode
        val children = when (prop.schemaType()) {
            "object" -> collectFields(prop, path, depth + 1)
            "array" -> if (items?.schemaType() == "object") collectFields(items, "$path[]", depth + 1) else emptyList()
            else -> emptyList()
        }
        listOf(field) + children
    }
}

/** The sources [prop] offers standard texts from (`x-epistola-texts.sources`), as written. */
private fun offerSources(prop: ObjectNode): List<OfferSourceView> = (prop.get("x-epistola-texts") as? ObjectNode)?.get("sources")
    ?.filterIsInstance<ObjectNode>()
    ?.map { source ->
        fun strings(name: String) = source.get(name)?.filter { it.isString }?.map { it.asString() }.orEmpty()
        OfferSourceView(source.get("catalog")?.takeIf { it.isString }?.asString(), strings("texts"), strings("tags"))
    }
    .orEmpty()

/** The contract editor's name for [prop]'s type (field-types.ts), with a list's item type in it. */
private fun fieldType(prop: ObjectNode): UiText {
    val format = prop.get("format")?.asString()
    return when (val type = prop.schemaType()) {
        "string" -> when (format) {
            "date" -> UiText("ep.app.templates.field-type.date")
            "date-time" -> UiText("ep.app.templates.field-type.date-time")
            else -> UiText("ep.app.templates.field-type.text")
        }

        "number" -> UiText("ep.app.templates.field-type.number")

        "integer" -> UiText("ep.app.templates.field-type.integer")

        "boolean" -> UiText("ep.app.templates.field-type.yes-no")

        "object" -> UiText("ep.app.templates.field-type.object")

        "array" -> (prop.get("items") as? ObjectNode)
            ?.let { UiText("ep.app.templates.field-type.list-of", fieldType(it)) }
            ?: UiText("ep.app.templates.field-type.list")

        null -> when (RefTypeRegistry.findByUrl(prop.get("\$ref")?.asString())?.id) {
            "richTextInline" -> UiText("ep.app.templates.field-type.rich-text-inline")
            "richTextBlock" -> UiText("ep.app.templates.field-type.rich-text-block")
            "richTextFields" -> UiText("ep.app.templates.field-type.rich-text-fields")
            else -> UiText("ep.app.templates.field-type.unknown")
        }

        else -> UiText("ep.app.templates.field-type.other", type)
    }
}

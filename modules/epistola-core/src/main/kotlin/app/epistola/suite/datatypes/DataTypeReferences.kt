// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.schema.ExampleReferences
import app.epistola.catalog.schema.LocatedExampleReference
import app.epistola.catalog.schema.SchemaReference
import app.epistola.catalog.schema.SchemaReferences
import app.epistola.suite.catalog.revisions.ContentReference
import tools.jackson.core.JsonPointer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode

/**
 * The data types a stored schema or data example names (contract ADR 0009): each
 * `$ref: epistola:dataType/[alias/]key` of a JSON Schema, and each `$epistolaExample` reference of an example,
 * as the reference index holds them, read the way the contract module reads them. What a template's
 * data contract, a stencil's parameter schema and a data type carry, for their types' `references`.
 */
object DataTypeReferences {
    private val mapper = JsonMapper.builder().build()

    /** The data types [schema] (a JSON Schema, null for none) refers to. */
    fun inSchema(schema: JsonNode?): Set<ContentReference> {
        if (schema == null || !schema.isObject) return emptySet()

        @Suppress("UNCHECKED_CAST")
        val map = mapper.convertValue(schema, Map::class.java) as Map<String, Any?>
        return SchemaReferences.find(map).mapNotNull { (it.reference as? SchemaReference.DataType)?.let { ref -> ContentReference(ref.alias, DataTypeStore.DATA_TYPE, ref.key) } }.toSet()
    }

    /**
     * Where a change came from, for its reasons (contract ADR 0009 part 6): " (through data type
     * 'address')" when [old] and [new], a schema as stored before and after, are the same and name data
     * types, so what changed is a data type they include; empty otherwise.
     */
    fun through(old: Map<String, Any?>?, new: Map<String, Any?>?): String {
        if (old != new || new == null) return ""
        val names = SchemaReferences.find(new).mapNotNull { it.reference as? SchemaReference.DataType }
            .map { listOfNotNull(it.alias, it.key).joinToString("/") }.distinct()
        return when (names.size) {
            0 -> ""
            1 -> " (through data type '${names.single()}')"
            else -> names.joinToString("', '", " (through data types '", "')")
        }
    }

    /** The data types whose examples [data] (one data example's value) takes values from. */
    fun inExample(data: JsonNode?): Set<ContentReference> {
        if (data == null || data.isNull) return emptySet()
        return ExampleReferences.find(mapper.convertValue(data, Any::class.java))
            .filterIsInstance<LocatedExampleReference.Valid>()
            .map { ContentReference(it.reference.alias, DataTypeStore.DATA_TYPE, it.reference.key) }
            .toSet()
    }

    /** The data types each of [examples] (an array of `{key, name, data}`, null for none) takes values from. */
    fun inExamples(examples: JsonNode?): Set<ContentReference> = examples?.flatMap { inExample(it.get("data")) }?.toSet().orEmpty()

    /**
     * Points each data type reference of [schema] (changed in place) for which [to] gives another at
     * that one, as relocation does to what names a moved resource (ADR 0042). True when one changed.
     */
    fun repointSchema(schema: JsonNode?, to: (ContentReference) -> ContentReference?): Boolean {
        if (schema == null || !schema.isObject) return false

        @Suppress("UNCHECKED_CAST")
        val map = mapper.convertValue(schema, Map::class.java) as Map<String, Any?>
        var changed = false
        SchemaReferences.find(map).forEach { located ->
            val ref = located.reference as? SchemaReference.DataType ?: return@forEach
            val moved = to(ContentReference(ref.alias, DataTypeStore.DATA_TYPE, ref.key)) ?: return@forEach
            val pointer = JsonPointer.compile(located.pointer)
            val holder = schema.at(pointer.head()) as? ObjectNode ?: return@forEach
            holder.put("\$ref", SchemaReferences.dataType(moved.alias, moved.key))
            changed = true
        }
        return changed
    }

    /** As [repointSchema], for the example references of one example's [data]. */
    fun repointExample(data: JsonNode?, to: (ContentReference) -> ContentReference?): Boolean {
        if (data == null || data.isNull) return false
        var changed = false
        ExampleReferences.find(mapper.convertValue(data, Any::class.java)).filterIsInstance<LocatedExampleReference.Valid>().forEach { located ->
            val ref = located.reference
            val moved = to(ContentReference(ref.alias, DataTypeStore.DATA_TYPE, ref.key)) ?: return@forEach
            val holder = data.at(JsonPointer.compile(located.pointer)) as? ObjectNode ?: return@forEach
            holder.put(SchemaReferences.EXAMPLE_KEYWORD, SchemaReferences.dataType(moved.alias, moved.key) + "#" + ref.exampleKey)
            changed = true
        }
        return changed
    }

    /** As [repointExample], for each of [examples] (an array of `{key, name, data}`). */
    fun repointExamples(examples: JsonNode?, to: (ContentReference) -> ContentReference?): Boolean = examples?.toList()?.map { repointExample(it.get("data"), to) }?.any { it } ?: false
}

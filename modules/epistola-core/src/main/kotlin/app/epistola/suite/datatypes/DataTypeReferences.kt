// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.schema.ExampleReferences
import app.epistola.catalog.schema.LocatedExampleReference
import app.epistola.catalog.schema.SchemaReference
import app.epistola.catalog.schema.SchemaReferences
import app.epistola.suite.catalog.revisions.ContentReference
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * The data types a stored schema or data example names (contract ADR 0009): each
 * `$ref: epistola:dataType/[alias/]key` of a JSON Schema, and each `$example` reference of an example,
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
}

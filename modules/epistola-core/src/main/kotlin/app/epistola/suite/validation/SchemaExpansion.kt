// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.validation

import app.epistola.catalog.schema.DataTypeIdentity
import app.epistola.catalog.schema.DataTypeLookup
import app.epistola.catalog.schema.DataTypeScope
import app.epistola.catalog.schema.ExampleReferences
import app.epistola.catalog.schema.SchemaReference
import app.epistola.catalog.schema.SchemaReferences

/**
 * How large a schema or an example becomes when its references are followed, without building it
 * (#1645). The contract library's field view (`DataContracts.fieldView`) and example resolution
 * (`DataContracts.resolveExample`) copy what a reference names at every place that names it, without
 * a limit, so definitions that each refer twice to the next double at every level: a few kilobytes of
 * schema fill the heap. The library's validator does the same for every template's contract. So
 * this is asked before any of them, and what does not fit is refused, or read as it is stored.
 *
 * It takes the steps the library takes, a reference already being followed on the way down left as it
 * is, counting instead of copying; each reference followed counts too, so it never counts fewer
 * values than the library builds. It stops at the limit, so asking never costs more than expanding
 * something that fits.
 *
 * **The limit** is [MAX_VALUES] JSON values (an object, a list or a scalar each count as one). A
 * property takes three to five, so a contract may list some 4,000 properties or more once everything
 * it refers to is written out. A contract someone maintains has tens to hundreds of properties; the
 * largest bundled one expands to well under 1,000 values. Deliberately on the low side: raising the
 * limit later breaks nothing, while lowering it would refuse contracts accepted until then.
 * [MAX_DEPTH] is how deep JSON may nest to be read at all (Jackson's own limit), so a deeper expansion
 * could not be stored or sent either. Content without references is not limited here: expanding does
 * not make it larger.
 */
object SchemaExpansion {
    const val MAX_VALUES = 20_000
    const val MAX_DEPTH = 500

    /** Why a schema that does not fit is refused. */
    const val SCHEMA_REFUSAL =
        "the schema becomes too large when its references are followed (more than $MAX_VALUES values, or $MAX_DEPTH levels deep): refer to fewer definitions or data types, or nest them less"

    /** Why an example that does not fit is refused. */
    const val EXAMPLE_REFUSAL =
        "the examples become too large when the examples they take values from are filled in (more than $MAX_VALUES values, or $MAX_DEPTH levels deep): take values from fewer examples, or nest them less"

    /** Whether [schema], its references resolved in [scope], can be expanded. */
    fun fits(schema: Map<String, Any?>, scope: DataTypeScope, limit: Int = MAX_VALUES): Boolean = SchemaReferences.find(schema).isEmpty() || SchemaWalk(limit).fits(schema, Document(schema, scope, null), 0)

    /**
     * Whether [examples] (the data of each example of one resource), the examples they take values
     * from resolved in [scope], can be expanded together.
     */
    fun examplesFit(examples: Collection<Any?>, scope: DataTypeScope, limit: Int = MAX_VALUES): Boolean {
        val referring = examples.filter { ExampleReferences.find(it).isNotEmpty() }
        val walk = ExampleWalk(limit)
        return referring.all { walk.fits(it, scope, 0) }
    }

    /** Counts the values an expansion holds, up to the limit. */
    private open class Count(private val limit: Int) {
        private var values = 0

        fun add(depth: Int): Boolean = ++values <= limit && depth <= MAX_DEPTH

        /** Whether [value], copied as it is, still fits. */
        fun copies(value: Any?, depth: Int): Boolean = add(depth) &&
            when (value) {
                is Map<*, *> -> value.values.all { copies(it, depth + 1) }
                is Collection<*> -> value.all { copies(it, depth + 1) }
                else -> true
            }
    }

    /** The document a schema's `#…` references point into: the data type it is ([identity]), or null for the schema asked about. */
    private data class Document(val root: Map<String, Any?>, val scope: DataTypeScope, val identity: DataTypeIdentity?)

    /** The steps of the library's field view. */
    private class SchemaWalk(limit: Int) : Count(limit) {
        private val following = mutableSetOf<Pair<DataTypeIdentity?, String>>()

        fun fits(node: Map<String, Any?>, document: Document, depth: Int): Boolean {
            if (!add(depth)) return false
            val target = (node["\$ref"] as? String)?.let { follow(it, document) }
            if (target != null && following.add(target.step)) {
                val followed = fits(target.schema, target.document, depth + 1)
                following -= target.step
                val beside = node - "\$ref"
                return followed && (beside.isEmpty() || fits(beside, document, depth + 1))
            }
            return node.all { (keyword, value) ->
                when {
                    keyword == "properties" && value is Map<*, *> -> add(depth + 1) && value.values.all { schemaFits(it, document, depth + 2) }
                    keyword in LISTS && value is List<*> -> add(depth + 1) && value.all { schemaFits(it, document, depth + 2) }
                    keyword in SCHEMAS -> schemaFits(value, document, depth + 1)
                    else -> copies(value, depth + 1)
                }
            }
        }

        @Suppress("UNCHECKED_CAST")
        private fun schemaFits(value: Any?, document: Document, depth: Int): Boolean = if (value is Map<*, *>) fits(value as Map<String, Any?>, document, depth) else copies(value, depth)

        private inner class Target(val schema: Map<String, Any?>, val document: Document, val step: Pair<DataTypeIdentity?, String>)

        private fun follow(ref: String, document: Document): Target? = when (val reference = SchemaReferences.parse(ref)) {
            is SchemaReference.Local -> pointed(document.root, reference.raw.removePrefix("#"))?.let { Target(it, document, document.identity to reference.raw) }

            is SchemaReference.DataType -> (document.scope.find(reference.alias, reference.key) as? DataTypeLookup.Found)?.dataType?.let { found ->
                Target(found.resource.schema - DOCUMENT_KEYWORDS, Document(found.resource.schema, found.scope, found.identity), found.identity to "#")
            }

            else -> null
        }

        @Suppress("UNCHECKED_CAST")
        private fun pointed(root: Map<String, Any?>, pointer: String): Map<String, Any?>? {
            if (pointer.isEmpty()) return root
            if (!pointer.startsWith("/")) return null
            return pointer.substring(1).split('/').map { it.replace("~1", "/").replace("~0", "~") }
                .fold(root as Any?) { at, segment ->
                    when (at) {
                        is Map<*, *> -> at[segment]
                        is List<*> -> segment.toIntOrNull()?.let(at::getOrNull)
                        else -> null
                    }
                } as? Map<String, Any?>
        }
    }

    /** The steps of the library's example resolution. */
    private class ExampleWalk(limit: Int) : Count(limit) {
        private val following = mutableSetOf<Pair<DataTypeIdentity, String>>()

        fun fits(value: Any?, scope: DataTypeScope, depth: Int): Boolean {
            if (!add(depth)) return false
            val taken = ExampleReferences.of(value)?.let { reference ->
                val dataType = (scope.find(reference.alias, reference.key) as? DataTypeLookup.Found)?.dataType ?: return@let null
                dataType.resource.dataExamples.orEmpty().firstOrNull { it.key == reference.exampleKey }?.let { dataType to it }
            }
            if (taken != null) {
                val (dataType, example) = taken
                val step = dataType.identity to example.key
                if (following.add(step)) return fits(example.data, dataType.scope, depth + 1).also { following -= step }
            }
            return when (value) {
                is Map<*, *> -> value.values.all { fits(it, scope, depth + 1) }
                is Collection<*> -> value.all { fits(it, scope, depth + 1) }
                else -> true
            }
        }
    }

    /** Keywords holding one schema that the field view follows. */
    private val SCHEMAS = setOf("items", "additionalProperties", "contains", "propertyNames", "unevaluatedProperties", "unevaluatedItems")

    /** Keywords holding a list of schemas that the field view follows. */
    private val LISTS = setOf("prefixItems", "allOf")

    /** What the field view leaves out of a data type it follows. */
    private val DOCUMENT_KEYWORDS = setOf("\$schema", "\$id", "\$defs", "definitions")
}

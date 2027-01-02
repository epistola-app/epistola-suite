// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.schema.DataContracts
import app.epistola.catalog.schema.DataTypeScope
import app.epistola.catalog.schema.SchemaReferences
import app.epistola.suite.validation.SchemaExpansion
import app.epistola.suite.validation.SchemaKeywords

/**
 * A schema that includes data types as a change to it is judged (ADR 0061 section 7). The field view
 * alone does not do: it follows a data type where a field is, and leaves the reference where a schema
 * is only a possibility (`anyOf`, `oneOf`, `not`, `if`) or has no field of its own
 * (`patternProperties`), so a change to that data type went unseen. Here every such reference points
 * to a definition in the schema itself, which the comparison follows.
 *
 * A definition nothing refers to is left out, so a schema that includes a data type reads as one with
 * the same fields written out does.
 */
internal object JudgedSchemas {
    private const val DEFS = "\$defs"
    private const val PREFIX = "#/$DEFS/"

    /** [schema] judged in [scope]; null when it cannot be resolved there. */
    fun of(schema: Map<String, Any?>, scope: DataTypeScope): Map<String, Any?>? {
        val bundled = DataContracts.bundle(schema, scope).schema ?: return null
        val own = definitions(schema, DEFS).keys
        val resolved = flattened(bundled, own)
        // Room for the definitions beside what is written out of them. Without room they stay references, which the comparison follows too.
        val viewed = if (SchemaExpansion.fits(resolved, scope, limit = 2 * SchemaExpansion.MAX_VALUES)) DataContracts.fieldView(resolved, scope) else resolved
        return withoutUnused(viewed, own)
    }

    /**
     * [bundled] with each data type's own definitions beside it instead of within it, so that writing
     * the data type out does not copy them along, and with a built-in schema named by its id, as in a
     * schema that includes no data type.
     */
    private fun flattened(bundled: Map<String, Any?>, own: Set<String>): Map<String, Any?> {
        val builtIns = SchemaReferences.BUILT_IN_IDS.associateBy(DataContracts::builtInName).filterKeys { it !in own }
        val moved = mutableMapOf<String, String>()
        val definitions = linkedMapOf<String, Any?>()
        val taken = definitions(bundled, DEFS).keys.toMutableSet()
        for ((name, definition) in definitions(bundled, DEFS)) {
            if (name in builtIns) continue
            if (name in own || definition !is Map<*, *>) {
                definitions[name] = definition
                continue
            }
            for (keyword in listOf(DEFS, "definitions")) {
                for ((inner, nested) in definitions(definition, keyword)) {
                    // The schema may have a definition of that name itself.
                    val flat = generateSequence("$name/$keyword/$inner") { "$it'" }.first(taken::add)
                    definitions[flat] = nested
                    moved["$PREFIX${SchemaReferences.escape(name)}/${SchemaReferences.escape(keyword)}/${SchemaReferences.escape(inner)}"] = PREFIX + SchemaReferences.escape(flat)
                }
            }
            definitions[name] = definition - DEFS - "definitions" - "\$schema"
        }
        val ids = builtIns.mapKeys { (name, _) -> PREFIX + SchemaReferences.escape(name) }
        return schema(bundled + (DEFS to definitions)) { ref ->
            ids[ref] ?: run {
                // The first three steps of the pointer are the data type, the keyword and the name.
                val definition = ref.split('/').take(DEFINITION_STEPS).joinToString("/")
                moved[definition]?.let { it + ref.removePrefix(definition) } ?: ref
            }
        }
    }

    /** `#`, `$defs`, the data type, the keyword, the name. */
    private const val DEFINITION_STEPS = 5

    /** [schema] without the definitions bundling gave it that nothing in it refers to. */
    private fun withoutUnused(schema: Map<String, Any?>, own: Set<String>): Map<String, Any?> {
        val definitions = definitions(schema, DEFS)
        val used = mutableSetOf<String>()

        fun use(from: Any?) {
            @Suppress("UNCHECKED_CAST")
            for (located in SchemaReferences.find(from as? Map<String, Any?> ?: return)) {
                val raw = located.reference.raw
                if (!raw.startsWith(PREFIX)) continue
                val name = raw.removePrefix(PREFIX).substringBefore('/').replace("~1", "/").replace("~0", "~")
                if (used.add(name)) use(definitions[name])
            }
        }
        use(schema - DEFS)
        own.forEach { use(definitions[it]) }
        val kept = definitions.filterKeys { it in used || it in own }
        return if (kept.isEmpty()) schema - DEFS else schema + (DEFS to kept)
    }

    @Suppress("UNCHECKED_CAST")
    private fun definitions(schema: Map<*, *>, keyword: String): Map<String, Any?> = (schema[keyword] as? Map<String, Any?>).orEmpty()

    /** [node], a schema, with each reference in it passed through [to]. */
    private fun schema(node: Map<*, *>, to: (String) -> String): Map<String, Any?> = node.entries.associate { (keyword, value) ->
        keyword as String to when {
            keyword == "\$ref" && value is String -> to(value)
            keyword in SchemaKeywords.DATA -> value
            keyword in SchemaKeywords.NAMED_SCHEMAS && value is Map<*, *> -> value.mapValues { (_, named) -> schemas(named, to) }
            else -> schemas(value, to)
        }
    }

    private fun schemas(value: Any?, to: (String) -> String): Any? = when (value) {
        is Map<*, *> -> schema(value, to)
        is List<*> -> value.map { schemas(it, to) }
        else -> value
    }
}

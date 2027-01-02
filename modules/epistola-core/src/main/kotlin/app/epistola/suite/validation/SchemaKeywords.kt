// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.validation

/** Where the schemas within a JSON Schema are: behind every keyword but these, whose members are not keywords. */
object SchemaKeywords {
    /** Keywords whose value is data, not a schema. */
    val DATA = setOf("enum", "const", "default", "examples")

    /** Keywords whose members are names, each naming a schema (or, in `dependencies`, a list of names). */
    val NAMED_SCHEMAS = setOf("properties", "patternProperties", "\$defs", "definitions", "dependentSchemas", "dependencies")
}

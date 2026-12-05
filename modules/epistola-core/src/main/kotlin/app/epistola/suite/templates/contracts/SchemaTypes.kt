// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ArrayNode

/**
 * The types a JSON Schema node lists, `null` among them: `"type": "string"` and
 * `"type": ["string", "null"]` alike. Empty when it states none.
 *
 * Read a schema's type through this or [schemaType], never with `get("type").asString()`: on a list
 * Jackson 3 throws, and a contract field that may be null is written as one.
 */
fun JsonNode.schemaTypes(): Set<String> = when (val type = get("type")) {
    null -> emptySet()
    is ArrayNode -> type.filter { it.isString }.map { it.asString() }.toSet()
    else -> if (type.isString) setOf(type.asString()) else emptySet()
}

/**
 * The type a schema node gives its value when it has one: `string` for `"type": "string"` and for
 * `"type": ["string", "null"]` alike. Null when it states none, or more than one besides `null`.
 */
fun JsonNode.schemaType(): String? = (schemaTypes() - "null").singleOrNull()

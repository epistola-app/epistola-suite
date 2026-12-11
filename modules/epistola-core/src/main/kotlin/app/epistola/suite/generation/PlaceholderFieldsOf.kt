// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation

import app.epistola.catalog.protocol.TextFields
import app.epistola.generation.PlaceholderField
import app.epistola.generation.PlaceholderFields
import app.epistola.suite.templates.validation.ResolvedContract
import tools.jackson.databind.json.JsonMapper

/**
 * The simple fields of [ResolvedContract]'s field view, by path, as the renderer formats the
 * placeholders of supplied rich text by them (ADR 0059); [PlaceholderFields.NONE] for no contract.
 */
object PlaceholderFieldsOf {
    private val mapper = JsonMapper.builder().build()

    fun of(contract: ResolvedContract?): PlaceholderFields {
        if (contract == null) return PlaceholderFields.NONE

        @Suppress("UNCHECKED_CAST")
        val view = mapper.convertValue(contract.fields.node, Map::class.java) as Map<String, Any?>
        val fields = TextFields.simpleFields(view).associate { it.path to PlaceholderField(it.type, it.format, it.required, it.label) }
        return if (fields.isEmpty()) PlaceholderFields.NONE else PlaceholderFields(fields)
    }
}

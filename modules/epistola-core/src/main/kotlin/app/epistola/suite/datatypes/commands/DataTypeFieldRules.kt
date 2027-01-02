// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes.commands

import app.epistola.suite.validation.FieldLimits.MAX_DATA_TYPE_DESCRIPTION_LENGTH
import app.epistola.suite.validation.FieldLimits.MAX_DATA_TYPE_TAGS
import app.epistola.suite.validation.FieldLimits.MAX_DATA_TYPE_TAG_LENGTH
import app.epistola.suite.validation.FieldLimits.MAX_NAME_LENGTH
import app.epistola.suite.validation.validate

/**
 * What [CreateDataType] and [UpdateDataType] hold a data type's name, description and tags to: the
 * REST contract's limits, so that MCP and the UI cannot write what REST refuses. The name and the
 * tags are short labels and refuse markup and control characters, as a stencil's do (the
 * stencil-picker XSS fix); the description is free text, where '<' is legitimate. A member an update
 * leaves out is null, and holds to nothing.
 */
internal fun validateDataTypeFields(
    name: String?,
    description: String?,
    tags: List<String>?,
) {
    name?.let {
        validate("name", it.isNotBlank()) { "Name is required" }
        validate("name", it.length <= MAX_NAME_LENGTH) { "Name must be $MAX_NAME_LENGTH characters or less" }
        validate("name", it.none(::isMarkupOrControl)) { "Name must not contain '<', '>', or control characters" }
    }
    description?.let {
        validate("description", it.length <= MAX_DATA_TYPE_DESCRIPTION_LENGTH) { "Description must be $MAX_DATA_TYPE_DESCRIPTION_LENGTH characters or less" }
    }
    validate("tags", tags.orEmpty().size <= MAX_DATA_TYPE_TAGS) { "Maximum $MAX_DATA_TYPE_TAGS tags allowed" }
    tags.orEmpty().forEachIndexed { i, tag ->
        validate("tags[$i]", tag.length <= MAX_DATA_TYPE_TAG_LENGTH) { "Tag must be $MAX_DATA_TYPE_TAG_LENGTH characters or less" }
        validate("tags[$i]", tag.none(::isMarkupOrControl)) { "Tag must not contain '<', '>', or control characters" }
    }
}

private fun isMarkupOrControl(c: Char) = c == '<' || c == '>' || c.isISOControl()

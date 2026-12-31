// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts.commands

import app.epistola.catalog.protocol.TextRole
import app.epistola.catalog.schema.SchemaReferences
import app.epistola.suite.validation.FieldLimits.MAX_NAME_LENGTH
import app.epistola.suite.validation.FieldLimits.MAX_TEXT_DESCRIPTION_LENGTH
import app.epistola.suite.validation.FieldLimits.MAX_TEXT_TAGS
import app.epistola.suite.validation.FieldLimits.MAX_TEXT_TAG_LENGTH
import app.epistola.suite.validation.validate

/**
 * What [CreateText] and [UpdateText] hold a text's name, description, tags and the labels and data
 * type references of its roles to, as a data type's are: short labels refuse markup and control
 * characters; the description is free text. What a reference names, the placeholders and the
 * alternatives are checked when saving ([app.epistola.suite.texts.TextChecks]).
 */
internal fun validateTextFields(
    name: String,
    description: String?,
    tags: List<String>,
    roles: Map<String, TextRole>,
) {
    validate("name", name.isNotBlank()) { "Name is required" }
    validate("name", name.length <= MAX_NAME_LENGTH) { "Name must be $MAX_NAME_LENGTH characters or less" }
    validate("name", name.none(::isMarkupOrControl)) { "Name must not contain '<', '>', or control characters" }
    description?.let {
        validate("description", it.length <= MAX_TEXT_DESCRIPTION_LENGTH) { "Description must be $MAX_TEXT_DESCRIPTION_LENGTH characters or less" }
    }
    roles.forEach { (name, role) ->
        validate("roles.$name.label", role.label.isNotBlank() && role.label.length <= MAX_NAME_LENGTH) { "A role's label is 1 to $MAX_NAME_LENGTH characters" }
        validate("roles.$name.label", role.label.none(::isMarkupOrControl)) { "A role's label must not contain '<', '>', or control characters" }
        validate("roles.$name.type", role.type.ref.startsWith(SchemaReferences.DATA_TYPE_PREFIX) && role.type.ref.length <= MAX_DATA_TYPE_REFERENCE_LENGTH) {
            "A role's type must be a data type reference, epistola:dataType/[alias/]key"
        }
    }
    validate("tags", tags.size <= MAX_TEXT_TAGS) { "Maximum $MAX_TEXT_TAGS tags allowed" }
    tags.forEachIndexed { i, tag ->
        validate("tags[$i]", tag.length <= MAX_TEXT_TAG_LENGTH) { "Tag must be $MAX_TEXT_TAG_LENGTH characters or less" }
        validate("tags[$i]", tag.none(::isMarkupOrControl)) { "Tag must not contain '<', '>', or control characters" }
    }
}

private const val MAX_DATA_TYPE_REFERENCE_LENGTH = 200

private fun isMarkupOrControl(c: Char) = c == '<' || c == '>' || c.isISOControl()

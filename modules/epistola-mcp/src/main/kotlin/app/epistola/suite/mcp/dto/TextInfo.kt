// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp.dto

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextPlaceholder
import app.epistola.catalog.protocol.TextRole
import app.epistola.suite.texts.Text
import java.time.OffsetDateTime

/**
 * A standard text (ADR 0059, docs/standard-texts.md): rich text with placeholders, written against
 * [dataType], with its wording per language, that a template's rich-text field offers by tag.
 */
data class TextInfo(
    val id: String,
    val catalogId: String,
    val name: String,
    val description: String?,
    val tags: List<String>,
    /** The objects its values are read from, by name: each a label and a data type (`{"$ref": "epistola:dataType/case"}`). */
    val roles: Map<String, TextRole>,
    /**
     * Its placeholders: one with a `role` and a JSONata `expression` over that role's data type is a
     * value; one with neither is a blank the person fills in.
     */
    val placeholders: List<TextPlaceholder>,
    /**
     * Its wording, each picked by `attributes` (`system.locale` required) and its `content` a
     * text-content-v1 document, where `{"type": "field", "attrs": {"id": "name"}}` stands for a placeholder.
     */
    val alternatives: List<TextAlternative>,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
    /** Pass back as `expectedRevision` when updating: the update is refused if someone changed it since. */
    val revision: Long,
) {
    companion object {
        fun from(text: Text): TextInfo = TextInfo(
            id = text.key.value,
            catalogId = text.id.catalogId.key.value,
            name = text.name,
            description = text.description,
            tags = text.resource.tags,
            roles = text.roles,
            placeholders = text.placeholders,
            alternatives = text.alternatives,
            createdAt = text.createdAt,
            updatedAt = text.updatedAt,
            revision = text.revision,
        )
    }
}

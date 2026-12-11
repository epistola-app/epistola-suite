// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp.dto

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.suite.texts.Text
import java.time.OffsetDateTime

/**
 * A standard text (ADR 0059, docs/standard-texts.md): rich text with placeholders, written against
 * [dataType], with its wording per language, that a template's rich-text field offers by key or tag.
 */
data class TextInfo(
    val id: String,
    val catalogId: String,
    val name: String,
    val description: String?,
    val tags: List<String>,
    /** The data type its placeholders' paths are into (`epistola:dataType/case`); null for a text with blanks only. */
    val dataType: String?,
    /**
     * Its wording per language (BCP 47): each `content` a richtext-block-v2 document, where
     * `{"type": "field", "attrs": {"path": "applicant.name"}}` names a field of the data type and
     * `{"type": "field", "attrs": {"label": "Reason"}}` is a blank the person fills in.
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
            dataType = text.dataType,
            alternatives = text.alternatives,
            createdAt = text.createdAt,
            updatedAt = text.updatedAt,
            revision = text.revision,
        )
    }
}

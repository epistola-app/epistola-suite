// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextDataType
import app.epistola.catalog.protocol.TextResource
import app.epistola.suite.catalog.revisions.ProducerMetadata
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import java.time.OffsetDateTime

/**
 * A standard text of one catalog version (ADR 0059): rich text with placeholders
 * (`richtext-block-v2`), written against a data type, with its wording per language, which a
 * template offers for a rich-text field. [resource] is its released form, as stored (ADR 0033).
 */
data class Text(
    val id: TextId,
    val resource: TextResource,
    val revision: Long,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
) {
    val key: TextKey get() = id.key
    val name: String get() = resource.name
    val description: String? get() = resource.description

    /** The data type its placeholders' paths are into, as a reference (`epistola:dataType/case`); null for none. */
    val dataType: String? get() = resource.dataType?.ref
    val alternatives: List<TextAlternative> get() = resource.alternatives
}

/** What a text says: everything its content holds but its key. */
data class TextContent(
    val name: String,
    val description: String? = null,
    val tags: List<String> = emptyList(),
    /** The data type, as a reference (`epistola:dataType/case`); null for a text without placeholders. */
    val dataType: String? = null,
    val alternatives: List<TextAlternative>,
    /** Producer metadata to store (contract `CatalogResource.metadata`); null keeps what the draft holds, empty clears it. */
    val metadata: ProducerMetadata? = null,
) {
    /** Text [key] as it is released. */
    fun resource(key: String): TextResource = TextResource(
        key = key,
        name = name,
        description = description,
        tags = tags,
        dataType = dataType?.let(::TextDataType),
        alternatives = alternatives,
    )
}

/** Thrown when a text is not there. */
class TextNotFoundException(val textId: TextKey) : RuntimeException("Text not found: $textId")

/** Thrown when deleting a text a template still offers. */
class TextInUseException(val textId: TextKey, reason: String) : RuntimeException("Cannot delete text $textId: $reason")

/**
 * The catalog of an offer's source (`x-epistola-texts.sources[].catalog`) that stands for the
 * template's own catalog and every catalog it declares, at the versions it pins (ADR 0059, rule 2).
 */
const val ANY_TEXT_CATALOG: String = "*"

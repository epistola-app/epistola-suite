// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextPlaceholder
import app.epistola.catalog.protocol.TextResource
import app.epistola.catalog.protocol.TextRole
import app.epistola.suite.catalog.revisions.ProducerMetadata
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import java.time.OffsetDateTime

/**
 * A standard text of one catalog version (ADR 0059): wording with placeholders, about the roles it
 * names, with its wording per set of attributes, which a template offers for a rich-text field.
 * [resource] is its released form, as stored (ADR 0033).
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

    /** What it is about, by role name. */
    val roles: Map<String, TextRole> get() = resource.roles
    val placeholders: List<TextPlaceholder> get() = resource.placeholders
    val alternatives: List<TextAlternative> get() = resource.alternatives

    /** The languages it is written in, once each, in the order of its wording. */
    val languages: List<String> get() = alternatives.mapNotNull { it.language }.distinct()
}

/** What a text says: everything its content holds but its key. */
data class TextContent(
    val name: String,
    val description: String? = null,
    val tags: List<String> = emptyList(),
    /** What it is about, by role name; empty for a text of words and blanks only. */
    val roles: Map<String, TextRole> = emptyMap(),
    /** Its placeholders, each id once. */
    val placeholders: List<TextPlaceholder> = emptyList(),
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
        roles = roles,
        placeholders = placeholders,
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

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextResource
import app.epistola.suite.catalog.commands.InstallStatus
import app.epistola.suite.catalog.releases.ChangeKind
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.revisions.ContentReference
import app.epistola.suite.catalog.types.Arrival
import app.epistola.suite.catalog.types.ChangeContext
import app.epistola.suite.catalog.types.ResourceChange
import app.epistola.suite.catalog.types.ResourceType
import app.epistola.suite.datatypes.DataTypeReferences
import app.epistola.suite.mediator.execute
import app.epistola.suite.texts.commands.ImportText
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode

/**
 * A standard text as a catalog resource type (ADR 0039, ADR 0059): one content, naming the data type
 * it is written against. Received after the data types it names, and before the templates that
 * offer it by key in their data contracts.
 */
@Component
class TextResourceType : ResourceType<TextResource> {
    override val name = TextStore.TEXT
    override val wireClass = TextResource::class.java
    override val installedAfter = setOf("dataType")

    override fun receive(at: ContentVersion, resource: TextResource, arrival: Arrival): InstallStatus = ImportText(
        catalog = at.catalog,
        catalogVersion = at.ref,
        key = resource.key,
        text = TextContent(
            name = resource.name,
            description = resource.description,
            tags = resource.tags,
            dataType = resource.dataType?.ref,
            alternatives = resource.alternatives,
            // As received: none clears what the draft held.
            metadata = resource.metadata.orEmpty(),
        ),
    ).execute()

    /**
     * What changes where a client sees the text offered: another data type changes which templates
     * offer it, and a language removed stops it being offered in letters of that language, both
     * breaking; a language added offers it in more letters. A change of wording is a fix. Its tags
     * changing changes which fields offer it, so a tag removed is breaking and one added additive.
     */
    override fun changes(old: TextResource, new: TextResource, context: ChangeContext): List<ResourceChange> = buildList {
        if (old.dataType != new.dataType) add(ResourceChange(ChangeKind.BREAKING, "its data type changed from ${old.dataType?.ref ?: "none"} to ${new.dataType?.ref ?: "none"}, so other templates offer it"))
        val oldLanguages = old.alternatives.map { it.language.lowercase() }.toSet()
        val newLanguages = new.alternatives.map { it.language.lowercase() }.toSet()
        (oldLanguages - newLanguages).sorted().forEach { add(ResourceChange(ChangeKind.BREAKING, "its wording in '$it' was removed")) }
        (newLanguages - oldLanguages).sorted().forEach { add(ResourceChange(ChangeKind.ADDITIVE, "it is worded in '$it' too")) }
        (old.tags.toSet() - new.tags.toSet()).sorted().forEach { add(ResourceChange(ChangeKind.BREAKING, "tag '$it' removed, so fields offering it no longer offer the text")) }
        (new.tags.toSet() - old.tags.toSet()).sorted().forEach { add(ResourceChange(ChangeKind.ADDITIVE, "tag '$it' added")) }
    }

    /** The data type it is written against. */
    override fun references(resource: JsonNode): Set<ContentReference> = TextReferences.ofText(resource)

    /** Its data type's reference, when the data type moves (ADR 0042). */
    override fun repoint(resource: ObjectNode, to: (ContentReference) -> ContentReference?): Boolean = DataTypeReferences.repointSchema(resource.get("dataType"), to)
}

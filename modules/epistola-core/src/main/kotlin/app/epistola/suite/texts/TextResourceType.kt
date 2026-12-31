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
import app.epistola.suite.mediator.execute
import app.epistola.suite.texts.commands.ImportText
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode

/**
 * A standard text as a catalog resource type (ADR 0039, ADR 0059): one content, naming the data types
 * of its roles. Received after those data types, and before the templates that offer it by key in
 * their data contracts.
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
            roles = resource.roles,
            placeholders = resource.placeholders,
            alternatives = resource.alternatives,
            // As received: none clears what the draft held.
            metadata = resource.metadata.orEmpty(),
        ),
    ).execute()

    /**
     * What changes where a letter uses the text, or a client sees it offered (ADR 0059, "Changing this
     * later"). A role removed, renamed or given another type, and a placeholder removed, reading
     * another role or another expression, or now required, break what letters print or the bindings
     * templates made. A role or placeholder added is additive: no letter names it yet, and a field
     * that does not bind a new role shows its placeholders as blanks. A wording (an alternative's attributes) removed stops the text being
     * offered in those letters, and one added offers it in more. Other changes of wording are a fix.
     * A tag removed changes which fields offer it, so it is breaking, and one added additive.
     */
    override fun changes(old: TextResource, new: TextResource, context: ChangeContext): List<ResourceChange> = buildList {
        (old.roles.keys - new.roles.keys).sorted().forEach { add(ResourceChange(ChangeKind.BREAKING, "role '$it' was removed, so templates that bind it read nothing for it")) }
        (new.roles.keys - old.roles.keys).sorted().forEach { add(ResourceChange(ChangeKind.ADDITIVE, "role '$it' was added; templates that do not bind it show its placeholders as blanks")) }
        old.roles.forEach { (name, role) ->
            val now = new.roles[name] ?: return@forEach
            if (now.type != role.type) add(ResourceChange(ChangeKind.BREAKING, "role '$name' is now of ${now.type.ref}, not ${role.type.ref}"))
        }
        val before = old.placeholders.associateBy { it.id }
        val after = new.placeholders.associateBy { it.id }
        (before.keys - after.keys).sorted().forEach { add(ResourceChange(ChangeKind.BREAKING, "placeholder '$it' was removed")) }
        after.values.sortedBy { it.id }.forEach { placeholder ->
            val id = placeholder.id
            val was = before[id]
            val required = !placeholder.isBlank && placeholder.optional != true
            // Letter data names a placeholder only once it was offered, so one added cannot be named yet.
            when {
                was == null -> add(ResourceChange(ChangeKind.ADDITIVE, "placeholder '$id' was added"))
                was.role != placeholder.role || was.expression != placeholder.expression -> add(ResourceChange(ChangeKind.BREAKING, "placeholder '$id' changed meaning"))
                was.optional == true && required -> add(ResourceChange(ChangeKind.BREAKING, "placeholder '$id' must now give a value"))
            }
        }
        val oldWordings = old.alternatives.map { it.attributes }.toSet()
        val newWordings = new.alternatives.map { it.attributes }.toSet()
        (oldWordings - newWordings).forEach { add(ResourceChange(ChangeKind.BREAKING, "its wording for ${describe(it)} was removed")) }
        (newWordings - oldWordings).forEach { add(ResourceChange(ChangeKind.ADDITIVE, "it is worded for ${describe(it)} too")) }
        (old.tags.toSet() - new.tags.toSet()).sorted().forEach { add(ResourceChange(ChangeKind.BREAKING, "tag '$it' removed, so fields offering it no longer offer the text")) }
        (new.tags.toSet() - old.tags.toSet()).sorted().forEach { add(ResourceChange(ChangeKind.ADDITIVE, "tag '$it' added")) }
    }

    private fun describe(attributes: Map<String, String>): String = attributes.entries.sortedBy { it.key }.joinToString(", ") { "${it.key}=${it.value}" }

    /** The data types of its roles. */
    override fun references(resource: JsonNode): Set<ContentReference> = TextReferences.ofText(resource)

    /** Its roles' data type references, when a data type moves (ADR 0042). */
    override fun repoint(resource: ObjectNode, to: (ContentReference) -> ContentReference?): Boolean = TextReferences.repointRoles(resource, to)
}

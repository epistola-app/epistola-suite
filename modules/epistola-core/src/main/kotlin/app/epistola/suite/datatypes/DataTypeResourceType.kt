// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.suite.catalog.commands.InstallStatus
import app.epistola.suite.catalog.releases.ChangeKind
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.revisions.ContentReference
import app.epistola.suite.catalog.types.Arrival
import app.epistola.suite.catalog.types.ChangeContext
import app.epistola.suite.catalog.types.ResourceChange
import app.epistola.suite.catalog.types.ResourceType
import app.epistola.suite.datatypes.commands.ImportDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * A data type as a catalog resource type (ADR 0039, ADR 0061): one content, its schema and examples
 * naming other data types by reference. Data types are received before what includes them, and
 * among themselves in any order: the reference guard judges a transaction when it commits.
 */
@Component
class DataTypeResourceType(private val objectMapper: ObjectMapper) : ResourceType<DataTypeResource> {
    override val name = DataTypeStore.DATA_TYPE
    override val wireClass = DataTypeResource::class.java

    override fun receive(at: ContentVersion, resource: DataTypeResource, arrival: Arrival): InstallStatus = ImportDataType(
        catalog = at.catalog,
        catalogVersion = at.ref,
        slug = resource.key,
        fields = DataTypeFields(
            name = resource.name,
            description = resource.description,
            tags = resource.tags,
            schema = resource.schema,
            dataExamples = resource.dataExamples.orEmpty(),
            // As received: none clears what the draft held.
            metadata = resource.metadata.orEmpty(),
        ),
    ).execute()

    /**
     * Its schema, judged as a template's data contract is ([SchemaCompatibilityChecker]), but for a
     * value of any kind, since a data type need not be an object: one that rejects data it accepted before is breaking, one that accepts more additive. Its examples by
     * key: another catalog's examples take values from them, so one removed is breaking, one added
     * additive; its data is illustration, not a promise, so changing it is a fix. Its schema is
     * judged as each side resolves it (ADR 0061 section 7), so a data type it includes that changed
     * reaches it: a catalog using only this one is told too.
     */
    override fun changes(old: DataTypeResource, new: DataTypeResource, context: ChangeContext): List<ResourceChange> = buildList {
        fun reason(kind: ChangeKind, text: String) = add(ResourceChange(kind, text))
        val oldSchema = objectMapper.valueToTree<ObjectNode>(context.before(old.schema))
        val newSchema = objectMapper.valueToTree<ObjectNode>(context.after(new.schema))
        val through = DataTypeReferences.through(old.schema, new.schema)
        if (oldSchema != newSchema) {
            val result = schemas.checkCompatibility(oldSchema, newSchema, data = false)
            if (result.compatible) {
                reason(ChangeKind.ADDITIVE, "its schema accepts more data$through")
            } else {
                result.breakingChanges.forEach { change ->
                    val path = change.path.takeIf { it.isNotEmpty() && !change.description.contains(it) }?.let { " ($it)" } ?: ""
                    reason(ChangeKind.BREAKING, "schema: " + change.description + path + (if (change.certain) "" else ", counted to be safe") + through)
                }
            }
        }
        val oldExamples = old.dataExamples.orEmpty().map { it.key }.toSet()
        val newExamples = new.dataExamples.orEmpty().map { it.key }.toSet()
        (oldExamples - newExamples).sorted().forEach { reason(ChangeKind.BREAKING, "example '$it' removed") }
        (newExamples - oldExamples).sorted().forEach { reason(ChangeKind.ADDITIVE, "example '$it' added") }
    }

    /** The data types its schema includes and its examples take values from. */
    override fun references(resource: JsonNode): Set<ContentReference> = DataTypeReferences.inSchema(resource.get("schema")) + DataTypeReferences.inExamples(resource.get("dataExamples"))

    /** Its schema's references and its examples' (ADR 0042). */
    private val schemas = SchemaCompatibilityChecker()

    override fun repoint(resource: ObjectNode, to: (ContentReference) -> ContentReference?): Boolean {
        val schema = DataTypeReferences.repointSchema(resource.get("schema"), to)
        val examples = DataTypeReferences.repointExamples(resource.get("dataExamples"), to)
        return schema || examples
    }
}

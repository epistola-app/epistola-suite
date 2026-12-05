// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.suite.catalog.commands.InstallStatus
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.revisions.ContentReference
import app.epistola.suite.catalog.types.Arrival
import app.epistola.suite.catalog.types.ResourceType
import app.epistola.suite.datatypes.commands.ImportDataType
import app.epistola.suite.mediator.execute
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode

/**
 * A data type as a catalog resource type (ADR 0039, ADR 0061): one content, its schema and examples
 * naming other data types by reference. Data types are received before what includes them, and
 * among themselves in any order: the reference guard judges a transaction when it commits.
 */
@Component
class DataTypeResourceType : ResourceType<DataTypeResource> {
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

    /** The data types its schema includes and its examples take values from. */
    override fun references(resource: JsonNode): Set<ContentReference> = DataTypeReferences.inSchema(resource.get("schema")) + DataTypeReferences.inExamples(resource.get("dataExamples"))

    /** Its schema's references and its examples' (ADR 0042). */
    override fun repoint(resource: tools.jackson.databind.node.ObjectNode, to: (ContentReference) -> ContentReference?): Boolean {
        val schema = DataTypeReferences.repointSchema(resource.get("schema"), to)
        val examples = DataTypeReferences.repointExamples(resource.get("dataExamples"), to)
        return schema || examples
    }
}

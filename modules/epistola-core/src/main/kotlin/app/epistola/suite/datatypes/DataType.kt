// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.suite.catalog.revisions.ProducerMetadata
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import java.time.OffsetDateTime

/**
 * A data type of one catalog version (contract ADR 0009): one reusable JSON Schema that data
 * contracts, stencil parameter schemas and other data types include by reference
 * (`epistola:dataType/[alias/]key`), with examples of data it accepts. [resource] is its released
 * form, as stored (ADR 0033), references as written.
 */
data class DataType(
    val id: DataTypeId,
    val resource: DataTypeResource,
    val revision: Long,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
) {
    val key: DataTypeKey get() = id.key
    val name: String get() = resource.name
    val description: String? get() = resource.description
    val schema: Map<String, Any?> get() = resource.schema
    val dataExamples: List<DataTypeExampleEntry> get() = resource.dataExamples.orEmpty()
}

/** What a data type says: everything its content holds but its key. */
data class DataTypeFields(
    val name: String,
    val description: String? = null,
    val tags: List<String> = emptyList(),
    val schema: Map<String, Any?>,
    val dataExamples: List<DataTypeExampleEntry> = emptyList(),
    /** Producer metadata to store (contract `CatalogResource.metadata`); null keeps what the draft holds, empty clears it. */
    val metadata: ProducerMetadata? = null,
) {
    /** Data type [key] as it is released. */
    fun resource(key: String): DataTypeResource = DataTypeResource(
        key = key,
        name = name,
        description = description,
        tags = tags,
        schema = schema,
        dataExamples = dataExamples.takeIf { it.isNotEmpty() },
    )
}

/** Thrown when a data type is not there. */
class DataTypeNotFoundException(val dataTypeId: DataTypeKey) : RuntimeException("Data type not found: $dataTypeId")

/** Thrown when deleting a data type something still uses. */
class DataTypeInUseException(val dataTypeId: DataTypeKey, reason: String) : RuntimeException("Cannot delete data type $dataTypeId: $reason")

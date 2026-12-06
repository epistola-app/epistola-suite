// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp.dto

import app.epistola.suite.datatypes.DataType
import app.epistola.suite.datatypes.queries.DataTypeUsage
import java.time.OffsetDateTime

/**
 * A data type: one reusable JSON Schema a catalog holds (contract ADR 0009), such as an address,
 * that data contracts, stencil parameter schemas and other data types include by reference,
 * `{"$ref": "epistola:dataType/address"}`. Its schema and examples are as stored, references kept.
 */
data class DataTypeInfo(
    val id: String,
    val catalogId: String,
    val name: String,
    val description: String?,
    val tags: List<String>,
    /** The JSON Schema 2020-12 the data type is; its formats are always checked. */
    val schema: Map<String, Any?>,
    /** Examples of data it accepts, each `{key, name, data}`; a template example takes one with `{"$epistolaExample": "epistola:dataType/address#key"}`. */
    val dataExamples: List<DataTypeExampleInfo>,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
    /** Pass back as `expectedRevision` when updating: the update is refused if someone changed it since. */
    val revision: Long,
) {
    companion object {
        fun from(dataType: DataType): DataTypeInfo = DataTypeInfo(
            id = dataType.key.value,
            catalogId = dataType.id.catalogKey.value,
            name = dataType.name,
            description = dataType.description,
            tags = dataType.resource.tags.orEmpty(),
            schema = dataType.schema,
            dataExamples = dataType.dataExamples.map { DataTypeExampleInfo(it.key, it.name, it.data) },
            createdAt = dataType.createdAt,
            updatedAt = dataType.updatedAt,
            revision = dataType.revision,
        )
    }
}

/** One example of data a data type accepts; [data] is any JSON value, as the data type's root may be any type. */
data class DataTypeExampleInfo(
    val key: String,
    val name: String,
    val data: Any?,
)

/** A resource that includes a data type, and whether one of its uses narrows it with keywords beside the reference. */
data class DataTypeUsageInfo(
    val resourceType: String,
    val resourceId: String,
    val resourceName: String,
    val narrowed: Boolean,
) {
    companion object {
        fun from(usage: DataTypeUsage): DataTypeUsageInfo = DataTypeUsageInfo(usage.resourceType, usage.resourceKey, usage.resourceName, usage.narrowed)
    }
}

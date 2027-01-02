// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes.commands

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.catalog.requireCatalogEditable
import app.epistola.suite.catalog.revisions.DraftResources
import app.epistola.suite.common.Revisions
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.datatypes.DataType
import app.epistola.suite.datatypes.DataTypeChecks
import app.epistola.suite.datatypes.DataTypeExampleUse
import app.epistola.suite.datatypes.DataTypeFields
import app.epistola.suite.datatypes.DataTypeStore
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.security.currentUserIdOrNull
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * Changes what a data type of a catalog's draft says, checked as saving one is ([DataTypeChecks]);
 * null when the draft holds no such data type. A member left null keeps what is stored when the
 * change is made, so two changes to different members both stay. Its metadata is kept. An example
 * another resource of the draft takes a value from is not removed ([DataTypeExampleUse]).
 */
data class UpdateDataType(
    val id: DataTypeId,
    val name: String? = null,
    /** The new description; null keeps the current one, blank removes it. */
    val description: String? = null,
    val tags: List<String>? = null,
    val schema: Map<String, Any?>? = null,
    val dataExamples: List<DataTypeExampleEntry>? = null,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
    /** The revision the change was made on; null applies it to whatever is there. */
    val expectedRevision: Long? = null,
) : CatalogReleaseScoped,
    Command<DataType?>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_EDIT
    override val tenantKey get() = id.tenantKey

    init {
        validateDataTypeFields(name, description, tags)
    }
}

@Component
class UpdateDataTypeHandler(
    private val jdbi: Jdbi,
    private val dataTypes: DataTypeStore,
    private val checks: DataTypeChecks,
    private val examples: DataTypeExampleUse,
) : CommandHandler<UpdateDataType, DataType?> {
    override fun handle(command: UpdateDataType): DataType? {
        requireCatalogEditable(command.id.catalogId)
        return jdbi.withHandle<DataType?, Exception> { handle ->
            val at = handle.versionOf(command.id.catalogId, command)
            // Locked, so the change is applied to what is there, and two writers do not race.
            val revision = DraftResources.lockRevision(handle, at, DataTypeStore.DATA_TYPE, command.id.key.value) ?: return@withHandle null
            Revisions.refuse("Data type '${command.id.key.value}'", command.expectedRevision, revision)
            val current = checkNotNull(dataTypes.get(handle, at, command.id)) { "Data type ${command.id.key.value} is locked, so it is there" }
            val fields = command.applyTo(current)
            checks.requireValid(handle, at, command.id.key.value, fields)
            examples.requireKept(handle, at, command.id, fields.dataExamples.map { it.key }.toSet())
            dataTypes.save(handle, at, command.id, fields, currentUserIdOrNull()?.value)
        }
    }

    /** [current] with this update's changes: only the members it names. */
    private fun UpdateDataType.applyTo(current: DataType) = DataTypeFields(
        name = name ?: current.name,
        description = if (description == null) current.description else description.ifBlank { null },
        tags = tags ?: current.resource.tags.orEmpty(),
        schema = schema ?: current.schema,
        dataExamples = dataExamples ?: current.dataExamples,
    )
}

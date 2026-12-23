// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes.commands

import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.ready.ReadyMarks
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.catalog.requireCatalogEditable
import app.epistola.suite.catalog.revisions.DraftResources
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.datatypes.DataTypeNotFoundException
import app.epistola.suite.datatypes.DataTypeStore
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Records that the data type's current content is reviewed and may be released (contract
 * `markDataTypeReady`). What includes it uses it by reference, so nothing else is held back.
 *
 * @throws DataTypeNotFoundException when the draft holds no such data type
 */
data class MarkDataTypeReady(
    val id: DataTypeId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : CatalogReleaseScoped,
    Command<Unit>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_EDIT
    override val tenantKey get() = id.tenantKey
}

@Component
class MarkDataTypeReadyHandler(
    private val jdbi: Jdbi,
    private val readyMarks: ReadyMarks,
) : CommandHandler<MarkDataTypeReady, Unit> {
    override fun handle(command: MarkDataTypeReady) {
        requireCatalogEditable(command.id.catalogId)
        jdbi.useTransaction<Exception> { handle ->
            val at = handle.versionOf(command.id.catalogId, command)
            // Locked, so the mark records the content that is there, not one a writer is replacing.
            DraftResources.lockRevision(handle, at, DataTypeStore.DATA_TYPE, command.id.key.value)
                ?: throw DataTypeNotFoundException(command.id.key)
            val resourceId = handle.createQuery("SELECT resource_id FROM version_data_types WHERE tenant_key = :t AND version_id = :v AND id = :k")
                .bind("t", command.id.tenantKey)
                .bindVersion("v", at.versionId)
                .bind("k", command.id.key.value)
                .mapTo(UUID::class.java)
                .findOne()
                .orElseThrow { DataTypeNotFoundException(command.id.key) }
            readyMarks.mark(handle, at, resourceId)
        }
    }
}

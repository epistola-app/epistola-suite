// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes.commands

import app.epistola.suite.catalog.commands.InstallStatus
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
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
 * Puts a data type as a release brings it into a catalog's draft: created, or replaced when the draft
 * holds it. Not checked again here: the archive it came in was validated as a whole when it arrived.
 */
data class ImportDataType(
    val catalog: CatalogId,
    /** The draft this writes into (ADR 0049); null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
    val slug: String,
    val fields: DataTypeFields,
) : CatalogReleaseScoped,
    Command<InstallStatus>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_EDIT
    override val tenantKey get() = catalog.tenantKey
}

@Component
class ImportDataTypeHandler(
    private val jdbi: Jdbi,
    private val dataTypes: DataTypeStore,
) : CommandHandler<ImportDataType, InstallStatus> {
    override fun handle(command: ImportDataType): InstallStatus = jdbi.withHandle<InstallStatus, Exception> { handle ->
        val at = handle.versionOf(command.catalog, command)
        val existed = dataTypes.put(handle, at, DataTypeId(DataTypeKey.of(command.slug), command.catalog), command.fields, currentUserIdOrNull()?.value)
        if (existed) InstallStatus.UPDATED else InstallStatus.INSTALLED
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts.commands

import app.epistola.suite.catalog.commands.InstallStatus
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.security.currentUserIdOrNull
import app.epistola.suite.texts.TextContent
import app.epistola.suite.texts.TextStore
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * Puts a standard text as a release brings it into a catalog's draft: created, or replaced when the
 * draft holds it. Not checked again here: the archive it came in was validated as a whole.
 */
data class ImportText(
    val catalog: CatalogId,
    /** The draft this writes into (ADR 0049); null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
    val key: String,
    val text: TextContent,
) : CatalogReleaseScoped,
    Command<InstallStatus>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_EDIT
    override val tenantKey get() = catalog.tenantKey
}

@Component
class ImportTextHandler(
    private val jdbi: Jdbi,
    private val texts: TextStore,
) : CommandHandler<ImportText, InstallStatus> {
    override fun handle(command: ImportText): InstallStatus = jdbi.withHandle<InstallStatus, Exception> { handle ->
        val at = handle.versionOf(command.catalog, command)
        val existed = texts.put(handle, at, TextId(TextKey.of(command.key), command.catalog), command.text, currentUserIdOrNull()?.value)
        if (existed) InstallStatus.UPDATED else InstallStatus.INSTALLED
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts.commands

import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.inVersionOrNext
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.addressedVersion
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.catalog.requireCatalogEditable
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.texts.TextInUseException
import app.epistola.suite.texts.TextStore
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * Removes a standard text from a catalog's draft; false when the draft holds none. Refused while a
 * template of the same version offers it (ADR 0038). Only a template of its own catalog can offer
 * a text, so no other catalog can use one.
 */
data class DeleteText(
    val id: TextId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : CatalogReleaseScoped,
    Command<Boolean>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_EDIT
    override val tenantKey get() = id.tenantKey
}

@Component
class DeleteTextHandler(
    private val jdbi: Jdbi,
    private val texts: TextStore,
) : CommandHandler<DeleteText, Boolean> {
    override fun handle(command: DeleteText): Boolean {
        requireCatalogEditable(command.id.catalogId)
        return jdbi.withHandle<Boolean, Exception> { handle ->
            val at = handle.versionOf(command.id.catalogId, command)
            val users = handle.createQuery(
                """
                SELECT x.resource_type || ' ' || x.resource_key FROM version_references x
                WHERE x.tenant_key = :t AND x.ref_type = 'text' AND ${inVersionOrNext("x", "version")}
                  AND x.ref_catalog_id = ${catalogAt("t", "c")} AND x.ref_key = CAST(:key AS TEXT)
                ORDER BY 1
                """,
            )
                .bind("t", command.id.tenantKey)
                .bindCatalog("c", command.id.catalogId)
                .bind("key", command.id.key.value)
                .bindVersion("version", handle.addressedVersion(command))
                .mapTo(String::class.java)
                .list()
                .distinct()
            if (users.isNotEmpty()) {
                throw TextInUseException(command.id.key, "a template's data example in this version names it: " + users.take(5).joinToString() + if (users.size > 5) ", and ${users.size - 5} more" else "")
            }
            texts.delete(handle, at, command.id)
        }
    }
}

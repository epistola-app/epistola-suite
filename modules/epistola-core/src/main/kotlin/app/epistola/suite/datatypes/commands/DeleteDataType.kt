// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes.commands

import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.inVersionOrNext
import app.epistola.suite.catalog.queries.FindResourceUsages
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.addressedVersion
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.catalog.requireCatalogEditable
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.datatypes.DataTypeInUseException
import app.epistola.suite.datatypes.DataTypeStore
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * Removes a data type from a catalog's draft; false when the draft holds none. Refused while anything
 * includes it (ADR 0038): in its own version, a contract, a parameter schema, another data type or an
 * example taking a value from it; in another catalog, by the resource graph ([FindResourceUsages]).
 */
data class DeleteDataType(
    val id: DataTypeId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : CatalogReleaseScoped,
    Command<Boolean>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_EDIT
    override val tenantKey get() = id.tenantKey
}

@Component
class DeleteDataTypeHandler(
    private val jdbi: Jdbi,
    private val dataTypes: DataTypeStore,
) : CommandHandler<DeleteDataType, Boolean> {
    override fun handle(command: DeleteDataType): Boolean {
        requireCatalogEditable(command.id.catalogId)
        return jdbi.withHandle<Boolean, Exception> { handle ->
            val at = handle.versionOf(command.id.catalogId, command)
            // What of this version includes it, by alias and key resolved through the one alias resolver
            // (ADR 0033); its own examples taking values from each other are not a use.
            val users = handle.createQuery(
                """
                SELECT x.resource_type || ' ' || x.resource_key FROM version_references x
                WHERE x.tenant_key = :t AND x.ref_type = 'dataType' AND ${inVersionOrNext("x", "version")}
                  AND x.ref_catalog_id = ${catalogAt("t", "c")} AND x.ref_key = CAST(:key AS TEXT)
                  AND NOT (x.resource_type = 'dataType' AND x.resource_key = CAST(:key AS TEXT) AND x.catalog_id = x.ref_catalog_id)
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
            if (users.isNotEmpty()) throw DataTypeInUseException(command.id.key, "this version still uses it: " + listed(users))
            val elsewhere = FindResourceUsages(command.id.catalogId, command.catalogVersion).query()["dataType:${command.id.key.value}"].orEmpty()
                .map { "${it.referenceType} ${it.referencedByName} (catalog ${it.referencedByCatalog})" }
            if (elsewhere.isNotEmpty()) throw DataTypeInUseException(command.id.key, "other catalogs use it: " + listed(elsewhere))
            dataTypes.delete(handle, at, command.id)
        }
    }

    private fun listed(users: List<String>) = users.take(5).joinToString() + if (users.size > 5) ", and ${users.size - 5} more" else ""
}

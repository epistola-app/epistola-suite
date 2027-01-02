// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.applications.commands

import app.epistola.suite.common.ids.ApplicationKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.documents.interactive.Origins
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.validation.validate
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * Sets whose pages may show the forms of an application's interactive generation requests in a frame
 * (#1746): origins (`scheme://host[:port]`), such as `https://cases.example.org`. Without any, its
 * forms open only as a page of their own. It says nothing about the signed-in UI, which follows
 * `epistola.embedding.*`. The whole list is replaced; entries are stored normalised.
 *
 * An origin and not the start of a URL, as [SetApplicationReturnUrls] takes: a browser tells a framed
 * page, and holds `frame-ancestors` to, no more than the origin around it.
 *
 * Returns false when the tenant has no such application.
 */
data class SetApplicationEmbedOrigins(
    override val tenantKey: TenantKey,
    val id: ApplicationKey,
    val origins: List<String>,
) : Command<Boolean>,
    RequiresPermission {
    override val permission get() = Permission.CREDENTIALS_MANAGE

    init {
        validate("origins", origins.size <= MAX_ORIGINS) { "At most $MAX_ORIGINS addresses" }
        origins.forEachIndexed { i, origin ->
            validate("origins[$i]", origin.length <= MAX_ORIGIN_LENGTH && Origins.normalise(origin) != null) {
                "$origin is not an address that can show a form: give the scheme, host and port of an http(s) address, without a path, such as https://cases.example.org"
            }
        }
    }

    /** The entries as they are stored and compared. */
    val normalised: List<String> get() = origins.mapNotNull(Origins::normalise).distinct().sorted()

    companion object {
        const val MAX_ORIGINS = 20
        const val MAX_ORIGIN_LENGTH = 300
    }
}

@Component
class SetApplicationEmbedOriginsHandler(
    private val jdbi: Jdbi,
) : CommandHandler<SetApplicationEmbedOrigins, Boolean> {
    override fun handle(command: SetApplicationEmbedOrigins): Boolean = jdbi.withHandle<Boolean, Exception> { handle ->
        handle.createUpdate("UPDATE applications SET allowed_embed_origins = :origins WHERE id = :id AND tenant_key = :tenantKey")
            .bind("id", command.id)
            .bind("tenantKey", command.tenantKey)
            .bindArray("origins", String::class.java, *command.normalised.toTypedArray())
            .execute() > 0
    }
}

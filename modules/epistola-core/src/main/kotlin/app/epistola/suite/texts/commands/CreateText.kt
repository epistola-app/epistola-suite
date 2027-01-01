// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts.commands

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextPlaceholder
import app.epistola.catalog.protocol.TextRole
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.catalog.requireCatalogEditable
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.security.currentUserIdOrNull
import app.epistola.suite.texts.Text
import app.epistola.suite.texts.TextChecks
import app.epistola.suite.texts.TextContent
import app.epistola.suite.texts.TextStore
import app.epistola.suite.validation.executeOrThrowDuplicate
import app.epistola.suite.validation.validateResourceKey
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/** Adds a standard text to a catalog's draft, checked as saving one is ([TextChecks]). */
data class CreateText(
    val id: TextId,
    val name: String,
    val description: String? = null,
    val tags: List<String> = emptyList(),
    /** What it is about, by role name. */
    val roles: Map<String, TextRole> = emptyMap(),
    /** Its placeholders, each id once: an expression over a role, or a blank. */
    val placeholders: List<TextPlaceholder> = emptyList(),
    /** Its wording per set of attributes. */
    val alternatives: List<TextAlternative>,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : CatalogReleaseScoped,
    Command<Text>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_EDIT
    override val tenantKey get() = id.tenantKey

    init {
        validateResourceKey("Text", id.key)
        validateTextFields(name, description, tags, roles)
    }
}

@Component
class CreateTextHandler(
    private val jdbi: Jdbi,
    private val texts: TextStore,
    private val checks: TextChecks,
) : CommandHandler<CreateText, Text> {
    override fun handle(command: CreateText): Text {
        requireCatalogEditable(command.id.catalogId)
        val text = TextContent(command.name, command.description, command.tags, command.roles, command.placeholders, command.alternatives)
        return executeOrThrowDuplicate("text", command.id.key.value) {
            jdbi.withHandle<Text, Exception> { handle ->
                val at = handle.versionOf(command.id.catalogId, command)
                checks.requireValid(handle, at, command.id.key.value, text)
                texts.create(handle, at, command.id, text, currentUserIdOrNull()?.value)
            }
        }
    }
}

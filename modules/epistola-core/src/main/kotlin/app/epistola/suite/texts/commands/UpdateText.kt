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
import app.epistola.suite.catalog.revisions.DraftResources
import app.epistola.suite.common.Revisions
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
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * Replaces what a standard text of a catalog's draft says, checked as saving one is ([TextChecks]);
 * null when the draft holds no such text. Its metadata is kept.
 */
data class UpdateText(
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
    /** The revision the change was made on; null applies it to whatever is there. */
    val expectedRevision: Long? = null,
) : CatalogReleaseScoped,
    Command<Text?>,
    RequiresPermission {
    override val permission get() = Permission.REFERENCE_EDIT
    override val tenantKey get() = id.tenantKey

    init {
        validateTextFields(name, description, tags, roles)
    }
}

@Component
class UpdateTextHandler(
    private val jdbi: Jdbi,
    private val texts: TextStore,
    private val checks: TextChecks,
) : CommandHandler<UpdateText, Text?> {
    override fun handle(command: UpdateText): Text? {
        requireCatalogEditable(command.id.catalogId)
        return jdbi.withHandle<Text?, Exception> { handle ->
            val at = handle.versionOf(command.id.catalogId, command)
            // Locked, so the change is applied to what is there, and two writers do not race.
            val revision = DraftResources.lockRevision(handle, at, TextStore.TEXT, command.id.key.value) ?: return@withHandle null
            Revisions.refuse("Text '${command.id.key.value}'", command.expectedRevision, revision)
            val text = TextContent(command.name, command.description, command.tags, command.roles, command.placeholders, command.alternatives)
            checks.requireValid(handle, at, command.id.key.value, text)
            texts.save(handle, at, command.id, text, currentUserIdOrNull()?.value)
        }
    }
}

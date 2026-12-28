// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes.commands

import app.epistola.catalog.protocol.CatalogThemeRef
import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.commands.InstallStatus
import app.epistola.suite.catalog.inVersionOrNext
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.security.currentUserIdOrNull
import app.epistola.suite.templates.model.DocumentStyles
import app.epistola.suite.templates.model.PageSettings
import app.epistola.suite.themes.BlockStylePresets
import app.epistola.suite.themes.ThemeFields
import app.epistola.suite.themes.ThemeStore
import app.epistola.suite.validation.FieldLimits.MAX_NAME_COLUMN_LENGTH
import app.epistola.suite.validation.validate
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

data class ImportTheme(
    val catalog: CatalogId,
    /** The draft this writes into (ADR 0049); null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
    val slug: String,
    val name: String,
    val description: String? = null,
    val documentStyles: DocumentStyles = emptyMap(),
    val pageSettings: PageSettings? = null,
    val blockStylePresets: BlockStylePresets? = null,
    val spacingUnit: Float? = null,
    /** The theme's baseline block margins (contract `defaultBlockStyles`). */
    val defaultBlockStyles: Map<String, Any?>? = null,
    /** Producer metadata (contract `CatalogResource.metadata`), as received; null keeps what the draft holds. */
    val metadata: app.epistola.suite.catalog.revisions.ProducerMetadata? = null,
    /** The themes it inherits from (contract `inheritsFrom`). */
    val inheritsFrom: List<CatalogThemeRef> = emptyList(),
) : CatalogReleaseScoped,
    Command<InstallStatus>,
    RequiresPermission {
    val tenantId: TenantId get() = catalog.tenantId
    val catalogKey: CatalogKey get() = catalog.key
    override val permission get() = Permission.THEME_EDIT
    override val tenantKey: TenantKey get() = tenantId.key

    init {
        // Column ceiling (#692), not the tighter interactive MAX_NAME_LENGTH: imported
        // content that fits themes.name VARCHAR(255) must keep importing.
        validate("name", name.length <= MAX_NAME_COLUMN_LENGTH) { "Name must be $MAX_NAME_COLUMN_LENGTH characters or less" }
    }
}

@Component
class ImportThemeHandler(
    private val jdbi: Jdbi,
    private val themes: ThemeStore,
) : CommandHandler<ImportTheme, InstallStatus> {

    override fun handle(command: ImportTheme): InstallStatus {
        val themeKey = ThemeKey.of(command.slug)
        val auditUser = currentUserIdOrNull()?.value

        val at = jdbi.withHandle<ContentVersion, Exception> { it.versionOf(command.catalog, command) }
        val exists = jdbi.withHandle<Boolean, Exception> { handle ->
            handle.createQuery("SELECT COUNT(*) > 0 FROM version_themes th WHERE th.id = :id AND th.tenant_key = :tenantKey AND ${inVersionOrNext("th", "v")}")
                .bind("id", themeKey.value)
                .bind("tenantKey", command.tenantKey)
                .bindVersion("v", at.versionId)
                .mapTo(Boolean::class.java)
                .one()
        }

        jdbi.useHandle<Exception> { handle ->
            themes.put(
                handle,
                at,
                ThemeId(themeKey, command.catalog),
                ThemeFields(command.name, command.description, command.documentStyles, command.pageSettings, command.blockStylePresets, command.spacingUnit, command.defaultBlockStyles, command.metadata, command.inheritsFrom),
                auditUser,
            )
        }

        return if (exists) InstallStatus.UPDATED else InstallStatus.INSTALLED
    }
}

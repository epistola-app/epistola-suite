// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.catalog.protocol.ThemeResource
import app.epistola.suite.catalog.commands.InstallStatus
import app.epistola.suite.catalog.releases.ChangeKind
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.types.Arrival
import app.epistola.suite.catalog.types.ChangeContext
import app.epistola.suite.catalog.types.ResourceChange
import app.epistola.suite.catalog.types.ResourceType
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.mediator.execute
import app.epistola.suite.themes.commands.ImportTheme
import org.springframework.stereotype.Component

/** A theme as a catalog resource type (ADR 0039): its styles name fonts and images. */
@Component
class ThemeResourceType : ResourceType<ThemeResource> {
    override val name = ThemeStore.THEME
    override val wireClass = ThemeResource::class.java
    override val installedAfter = setOf("font", "image")

    override fun receive(at: ContentVersion, resource: ThemeResource, arrival: Arrival): InstallStatus = ImportTheme(
        catalog = at.catalog,
        catalogVersion = at.ref,
        slug = resource.key,
        name = resource.name,
        description = resource.description,
        // The wire's styles allow nulls; a theme stores only the styles it sets.
        documentStyles = resource.documentStyles?.filterValues { it != null }?.mapValues { (_, v) -> v!! } ?: emptyMap(),
        pageSettings = resource.pageSettings,
        blockStylePresets = resource.blockStylePresets?.let(::BlockStylePresets),
        spacingUnit = resource.spacingUnit,
        defaultBlockStyles = resource.defaultBlockStyles,
        // As received: none clears what the draft held.
        metadata = resource.metadata.orEmpty(),
        inheritsFrom = resource.inheritsFrom.orEmpty(),
    ).execute()

    /** Other bases, or another order of them, can restyle everything the theme is used for (contract ADR 0015); its own values are fixes. */
    override fun changes(old: ThemeResource, new: ThemeResource, context: ChangeContext): List<ResourceChange> = when {
        old.inheritsFrom.orEmpty() == new.inheritsFrom.orEmpty() -> emptyList()
        new.inheritsFrom.isNullOrEmpty() -> listOf(ResourceChange(ChangeKind.ADDITIVE, "no longer inherits from ${named(old)}"))
        else -> listOf(ResourceChange(ChangeKind.ADDITIVE, "inherits from ${named(new)}"))
    }

    private fun named(theme: ThemeResource) = theme.inheritsFrom.orEmpty().joinToString(", ") { "theme '${it.key}'" }
}

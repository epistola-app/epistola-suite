// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp.dto

import app.epistola.suite.themes.Theme
import java.time.OffsetDateTime

/**
 * Lightweight theme record for list views.
 */
data class ThemeSummaryInfo(
    val id: String,
    val catalogId: String,
    val name: String,
    val description: String?,
) {
    companion object {
        fun from(theme: Theme): ThemeSummaryInfo = ThemeSummaryInfo(
            id = theme.id.value,
            catalogId = theme.catalogKey.value,
            name = theme.name,
            description = theme.description,
        )
    }
}

/**
 * Full theme record — styling rules a template can apply.
 *
 * `documentStyles` carries document-level defaults (font, color, alignment),
 * `pageSettings` describes page format/margins, and `blockStylePresets` is a
 * map of named presets that can be applied to individual blocks.
 */
data class ThemeInfo(
    val id: String,
    val catalogId: String,
    val name: String,
    val description: String?,
    val documentStyles: Any,
    val pageSettings: Any?,
    val blockStylePresets: Any?,
    /** Spacing base unit in points (default 4pt when null). */
    val spacingUnit: Float?,
    /** Baseline margins of every flow block (`marginTop`/`marginBottom`); null when the renderer's fallback applies. */
    val defaultBlockStyles: Any? = null,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
    /** Pass back as `expectedRevision` when updating: the update is refused if someone changed it since. */
    val revision: Long? = null,
    /** The theme it is based on, `catalogKey/themeKey`; null for none. The styling is then only what differs. */
    val basedOn: String? = null,
) {
    companion object {
        fun from(theme: Theme): ThemeInfo = ThemeInfo(
            id = theme.id.value,
            catalogId = theme.catalogKey.value,
            name = theme.name,
            description = theme.description,
            documentStyles = theme.documentStyles,
            pageSettings = theme.pageSettings,
            blockStylePresets = theme.blockStylePresets,
            spacingUnit = theme.spacingUnit,
            defaultBlockStyles = theme.defaultBlockStyles,
            createdAt = theme.createdAt,
            updatedAt = theme.updatedAt,
            revision = theme.revision,
            basedOn = theme.basedOn?.let { "${it.catalogKey ?: theme.catalogKey.value}/${it.key}" },
        )
    }
}

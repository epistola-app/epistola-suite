// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.suite.common.ids.ThemeKey

/**
 * Thrown when a requested theme does not exist.
 */
class ThemeNotFoundException(
    val themeId: ThemeKey,
) : RuntimeException("Theme not found: $themeId")

/**
 * Thrown when attempting to delete a theme that is in use.
 * This includes being set as a tenant's default theme or referenced by templates.
 */
class ThemeInUseException(
    val themeId: ThemeKey,
    reason: String,
) : RuntimeException("Cannot delete theme $themeId: $reason")

/** Thrown when a theme is asked for with what it inherits, and a theme it inherits from cannot be read (contract ADR 0015). */
class ThemeBasesUnresolvedException(
    val themeId: ThemeKey,
    reason: String,
) : RuntimeException("Theme $themeId cannot be resolved with its bases: $reason")

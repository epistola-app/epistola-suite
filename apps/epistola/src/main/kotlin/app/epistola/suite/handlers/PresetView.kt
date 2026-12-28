// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.catalog.releases.AvailablePreset
import app.epistola.suite.common.ids.CatalogId

/** A preset the theme editor lists; [catalog] is the dependency that declares it, null for the theme's own catalog. */
data class PresetView(val key: String, val name: String, val description: String?, val catalog: String?) {
    companion object {
        fun of(presets: List<AvailablePreset>, own: CatalogId): List<PresetView> = presets.map { PresetView(it.key, it.name, it.description, it.catalogKey.value.takeUnless { _ -> it.catalog == own }) }
    }
}

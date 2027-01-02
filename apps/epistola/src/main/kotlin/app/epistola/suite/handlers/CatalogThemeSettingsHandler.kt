// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.queries.IsCatalogEditable
import app.epistola.suite.catalog.releases.CatalogDefaultTheme
import app.epistola.suite.catalog.releases.CatalogPreset
import app.epistola.suite.catalog.releases.DeclareCatalogPreset
import app.epistola.suite.catalog.releases.GetCatalogThemeSettings
import app.epistola.suite.catalog.releases.GetPresetUsage
import app.epistola.suite.catalog.releases.SetCatalogDefaultTheme
import app.epistola.suite.catalog.releases.SetCatalogPresets
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.htmx.CatalogSegment
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalogNamed
import app.epistola.suite.htmx.catalogSegment
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.redirect
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.requirePermission
import app.epistola.suite.validation.ValidationException
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import tools.jackson.databind.ObjectMapper

/**
 * A catalog version's theme settings on its Themes page (contract ADR 0007): the default theme its
 * templates that name none render with, and the block style presets it declares. Loaded into the page
 * after it, and saved in place.
 */
@Component
class CatalogThemeSettingsHandler(private val objectMapper: ObjectMapper) {

    /**
     * A theme the default can be: one of the catalog's own, or of a catalog it depends on. [declares]
     * names the catalog of one it does not depend on yet (offered only where declaring can land),
     * which choosing it asks to declare first.
     */
    data class ThemeOption(val value: String, val label: String, val declares: String? = null, val declaresName: String? = null)

    fun show(request: ServerRequest): ServerResponse = section(request, saved = false, error = null)

    fun save(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.TEMPLATE_EDIT)
        val segment = request.catalogSegment()
        val form = request.params()
        val error = try {
            // "[namespace/]catalog/theme" (ADR 0034, section 9).
            val theme = form.getFirst("defaultTheme")?.takeIf { it.contains('/') }?.let {
                CatalogDefaultTheme(ThemeKey.of(it.substringAfterLast('/')), requireNotNull(catalogNamed(tenantId, it.substringBeforeLast('/'))) { "No catalog ${it.substringBeforeLast('/')}" })
            }
            val keys = form["presetKey"].orEmpty()
            val names = form["presetName"].orEmpty()
            val descriptions = form["presetDescription"].orEmpty()
            val removed = form["presetRemove"].orEmpty().toSet()
            val presets = keys.indices
                .filter { keys[it].isNotBlank() && keys[it] !in removed }
                .map { CatalogPreset(keys[it].trim(), names.getOrNull(it)?.trim().orEmpty().ifBlank { keys[it].trim() }, descriptions.getOrNull(it)?.trim()?.ifBlank { null }) }
            // Made first: presets that are refused leave the default theme as it was too.
            val setPresets = SetCatalogPresets(segment.catalogIn(tenantId.key), presets, catalogVersion = segment.ref(tenantId.key))
            SetCatalogDefaultTheme(segment.catalogIn(tenantId.key), theme, catalogVersion = segment.ref(tenantId.key)).execute()
            setPresets.execute()
            null
        } catch (e: ValidationException) {
            UiText.error(e)
        }
        return section(request, saved = error == null, error = error)
    }

    /** A preset made in the theme editor: declared by the catalog, so every theme and template of it has it. */
    data class NewPreset(val key: String, val name: String)

    fun declarePreset(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val segment = request.catalogSegment()
        val catalog = segment.catalogIn(tenantId.key)
        val preset = objectMapper.readValue(request.body(String::class.java), NewPreset::class.java)
        val available = try {
            DeclareCatalogPreset(catalog, CatalogPreset(preset.key.trim(), preset.name.trim()), catalogVersion = segment.ref(tenantId.key)).execute()
        } catch (e: ValidationException) {
            return ServerResponse.unprocessableContent().contentType(MediaType.APPLICATION_JSON).body(mapOf("error" to e.message))
        }
        return ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).body(PresetView.of(available, catalog))
    }

    private fun section(request: ServerRequest, saved: Boolean, error: UiText?): ServerResponse {
        val tenantId = request.tenantId()
        val segment = request.catalogSegment()
        val catalog = GetCatalog(segment.catalogIn(tenantId.key)).query() ?: return ServerResponse.notFound().build()
        val settings = GetCatalogThemeSettings(segment.catalogIn(tenantId.key), catalogVersion = segment.ref(tenantId.key)).query()
        return request.htmx {
            fragment("catalogs/theme-settings", "section") {
                "tenantId" to tenantId.key
                "segmentValue" to segment.value
                "editable" to IsCatalogEditable(catalog.catalogId).query()
                "settings" to settings
                "presetUsage" to GetPresetUsage(segment.catalogIn(tenantId.key), catalogVersion = segment.ref(tenantId.key)).query().mapValues { (_, users) -> users.map { it.name }.distinct() }
                "defaultThemeValue" to settings.defaultTheme?.let { "${it.catalogKey.value}/${it.themeKey.value}" }
                "themeOptions" to themeOptions(tenantId.key, segment)
                "declareUrl" to declareUrl(tenantId.key, segment)
                "saved" to saved
                "error" to error
            }
            onFullPage { redirect("/tenants/${tenantId.key}/catalogs/${segment.value}/themes") }
        }
    }

    private fun themeOptions(tenantKey: app.epistola.suite.common.ids.TenantKey, segment: CatalogSegment): List<ThemeOption> {
        val picker = ThemePicker.of(segment.catalogIn(tenantKey), segment.ref(tenantKey), segment)
        val usable = picker.themes.map { ThemeOption("${it.catalogId.address}/${it.id.value}", "${it.name} (${it.catalogKey.value})") }
        val others = picker.otherThemeCatalogs.values.flatten().map {
            ThemeOption("${it.catalogId.address}/${it.id.value}", "${it.name} (${it.catalogKey.value}, adds a dependency)", it.catalogId.address, it.catalogKey.value)
        }
        return usable + others
    }
}

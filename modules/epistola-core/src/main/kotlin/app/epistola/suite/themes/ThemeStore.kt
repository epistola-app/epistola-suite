// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.catalog.protocol.CatalogThemeRef
import app.epistola.catalog.protocol.ThemeResource
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.revisions.DraftResources
import app.epistola.suite.catalog.revisions.ResourceContentStore
import app.epistola.suite.catalog.revisions.ResourceMetadata
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.templates.model.DocumentStyles
import app.epistola.suite.templates.model.PageSettings
import org.jdbi.v3.core.Handle
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

/** What a theme says: everything its content holds but its key. */
data class ThemeFields(
    val name: String,
    val description: String?,
    val documentStyles: DocumentStyles,
    val pageSettings: PageSettings?,
    val blockStylePresets: BlockStylePresets?,
    val spacingUnit: Float?,
    /** The baseline margins of every flow block (contract `defaultBlockStyles`); null or empty for none. */
    val defaultBlockStyles: Map<String, Any?>? = null,
    /** Producer metadata to store (contract `CatalogResource.metadata`); null keeps what the draft holds, empty clears it. */
    val metadata: app.epistola.suite.catalog.revisions.ProducerMetadata? = null,
    /** The themes this one inherits from (contract `inheritsFrom`), a later one winning; empty for none. */
    val inheritsFrom: List<CatalogThemeRef> = emptyList(),
)

/** What [this] theme says. */
fun Theme.fields(): ThemeFields = ThemeFields(name, description, documentStyles, pageSettings, blockStylePresets, spacingUnit, defaultBlockStyles = defaultBlockStyles, inheritsFrom = inheritsFrom)

/**
 * Writes the themes of a draft (ADR 0033): its content, the theme's wire form (`ThemeResource`), to
 * `resource_contents`, and the draft's row naming it ([DraftResources]). Read back through
 * [ThemeReads], which maps the same JSON for a draft and a release.
 */
@Component
class ThemeStore(
    private val objectMapper: ObjectMapper,
    private val contents: ResourceContentStore,
) {

    /**
     * The content of theme [key] of catalog [catalogKey]: its wire form, as a release stores it too,
     * a reference into its own catalog relative (as a stencil's and a template's are; wire v8 never
     * names the catalog itself). Reads qualify it again ([ThemeContent]). The spacing unit keeps the
     * two decimals it always had (the `NUMERIC(6, 2)` it was stored in before).
     */
    fun payload(key: String, catalogKey: String, fields: ThemeFields): JsonNode = objectMapper.createObjectNode().set(
        "resource",
        app.epistola.suite.catalog.CatalogContentBuilder.Outbound(catalogKey).content(objectMapper.valueToTree<JsonNode>(resource(key, fields))),
    )

    /** Theme [key] as it is released: its wire form, `resource` in its content. */
    fun resource(key: String, fields: ThemeFields): ThemeResource = ThemeResource(
        key = key,
        name = fields.name,
        description = fields.description,
        documentStyles = fields.documentStyles,
        pageSettings = fields.pageSettings,
        blockStylePresets = fields.blockStylePresets?.toMap(),
        spacingUnit = fields.spacingUnit?.let(::stored),
        defaultBlockStyles = fields.defaultBlockStyles?.filterValues { it != null }?.takeIf { it.isNotEmpty() },
        inheritsFrom = fields.inheritsFrom.takeIf { it.isNotEmpty() },
    )

    /** The spacing unit as stored: two decimals. */
    private fun stored(spacingUnit: Float): Float = BigDecimal(spacingUnit.toString()).setScale(2, RoundingMode.HALF_UP).toFloat()

    /** Stores [fields] as theme [key] of version [at] and returns its content hash; its references relative to its catalog. */
    fun store(handle: Handle, at: ContentVersion, key: String, fields: ThemeFields): String = contents.store(handle, at.tenantKey, THEME, ResourceMetadata.carried(handle, at, THEME, key, payload(key, at.catalog.key.value, fields), fields.metadata, objectMapper))

    /** Adds theme [id] to draft [at]; a theme already there is a unique violation. */
    fun create(handle: Handle, at: ContentVersion, id: ThemeId, fields: ThemeFields, actor: UUID?): Theme {
        DraftResources.insert(handle, at, THEME, id.key.value, store(handle, at, id.key.value, fields), fields.name, fields.description, actor)
        return checkNotNull(ThemeReads.get(handle, objectMapper, at, id.key)) { "Theme ${id.key.value} was just written" }
    }

    /**
     * Saves [fields] as theme [current] of draft [at], which the caller read (and locked) in this
     * transaction; null when the draft no longer holds it.
     */
    fun save(handle: Handle, at: ContentVersion, current: Theme, fields: ThemeFields, actor: UUID?): Theme? {
        val id = ThemeId(current.id, current.catalogId)
        val hash = store(handle, at, id.key.value, fields)
        val updated = DraftResources.update(handle, at, THEME, id.key.value, hash, fields.name, fields.description, actor) ?: return null
        // What it says now, without reading it back: the content just written, the row's new bookkeeping.
        return current.copy(
            name = fields.name,
            description = fields.description,
            documentStyles = fields.documentStyles,
            pageSettings = fields.pageSettings,
            blockStylePresets = fields.blockStylePresets,
            spacingUnit = fields.spacingUnit?.let(::stored),
            defaultBlockStyles = fields.defaultBlockStyles?.filterValues { it != null }?.takeIf { it.isNotEmpty() },
            // As a read gives it: its own catalog by its key.
            inheritsFrom = fields.inheritsFrom.map { it.copy(catalogKey = it.catalogKey ?: current.catalogKey.value) },
            revision = updated.revision,
            updatedAt = updated.updatedAt,
            updatedBy = actor?.let(app.epistola.suite.common.ids.UserKey::of),
        )
    }

    /** Creates or replaces theme [id] in draft [at]; true when it was there already. */
    fun put(handle: Handle, at: ContentVersion, id: ThemeId, fields: ThemeFields, actor: UUID?): Boolean {
        val hash = store(handle, at, id.key.value, fields)
        if (DraftResources.update(handle, at, THEME, id.key.value, hash, fields.name, fields.description, actor) != null) return true
        DraftResources.insert(handle, at, THEME, id.key.value, hash, fields.name, fields.description, actor)
        return false
    }

    /** Removes theme [id] from draft [at]; false when it held none. */
    fun delete(handle: Handle, at: ContentVersion, id: ThemeId): Boolean = DraftResources.delete(handle, at, THEME, id.key.value)

    companion object {
        /** The resource type, and content kind, of a theme. */
        const val THEME = "theme"
    }
}

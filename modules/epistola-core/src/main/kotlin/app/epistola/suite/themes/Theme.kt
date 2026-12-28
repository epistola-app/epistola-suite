// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.catalog.protocol.CatalogThemeRef
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.templates.model.DocumentStyles
import app.epistola.suite.templates.model.PageSettings
import org.jdbi.v3.json.Json
import tools.jackson.core.JsonGenerator
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.ValueSerializer
import tools.jackson.databind.annotation.JsonDeserialize
import tools.jackson.databind.annotation.JsonSerialize
import java.time.OffsetDateTime

/** Compatibility name for the portable catalog-owned preset model. */
typealias BlockStylePreset = app.epistola.template.model.BlockStylePreset

/**
 * Wrapper type for a map of [BlockStylePreset] to work around Java type erasure.
 *
 * When Jackson deserializes a generic `Map<String, BlockStylePreset>` from JSON, type erasure
 * causes it to produce `Map<String, LinkedHashMap>` instead. This wrapper class provides
 * explicit type information that Jackson can use for proper deserialization.
 *
 * The database stores this as a JSON object `{"presetName": {...}, ...}`, and this class
 * serializes/deserializes directly from/to that format using custom serializers.
 *
 * @see app.epistola.suite.templates.model.DataExamples for the same pattern applied to lists
 */
@JsonDeserialize(using = BlockStylePresetsDeserializer::class)
@JsonSerialize(using = BlockStylePresetsSerializer::class)
data class BlockStylePresets(
    private val presets: Map<String, BlockStylePreset> = emptyMap(),
) : Map<String, BlockStylePreset> by presets {
    companion object {
        val EMPTY = BlockStylePresets(emptyMap())

        fun of(vararg pairs: Pair<String, BlockStylePreset>) = BlockStylePresets(mapOf(*pairs))
    }
}

class BlockStylePresetsDeserializer : ValueDeserializer<BlockStylePresets>() {
    override fun deserialize(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): BlockStylePresets {
        val mapType = ctxt.typeFactory.constructMapType(
            Map::class.java,
            String::class.java,
            BlockStylePreset::class.java,
        )
        val items: Map<String, BlockStylePreset> = ctxt.readValue(p, mapType)
        return BlockStylePresets(items)
    }
}

class BlockStylePresetsSerializer : ValueSerializer<BlockStylePresets>() {
    override fun serialize(
        value: BlockStylePresets,
        gen: JsonGenerator,
        ctxt: SerializationContext,
    ) {
        gen.writeStartObject()
        for ((key, preset) in value) {
            gen.writeName(key)
            ctxt.writeValue(gen, preset)
        }
        gen.writeEndObject()
    }
}

/**
 * A theme defines reusable styling that can be applied across multiple templates.
 *
 * Themes provide:
 * - Document-level styles (font, color, alignment defaults)
 * - Optional page settings (format, orientation, margins)
 * - Named block style presets (like CSS classes for blocks)
 *
 * Templates reference a theme via themeRef in TemplateDocument. Style cascade order:
 * 1. Theme document styles (lowest priority)
 * 2. Template document styles (override theme)
 * 3. Theme block preset (when block has stylePreset)
 * 4. Block inline styles (highest priority)
 */
data class Theme(
    val id: ThemeKey,
    val tenantKey: TenantKey,
    val catalogKey: CatalogKey,
    val name: String,
    val description: String?,
    @Json val documentStyles: DocumentStyles,
    @Json val pageSettings: PageSettings?,
    @Json val blockStylePresets: BlockStylePresets?,
    /** Spacing base unit in points (see [app.epistola.generation.pdf.SpacingScale]). Null means default (4pt). */
    val spacingUnit: Float?,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
    val createdBy: UserKey? = null,
    val updatedBy: UserKey? = null,
    /** Raised by every change; see [app.epistola.suite.common.Revisions]. */
    val revision: Long = 1,
    /** The namespace of its catalog: with the catalog key, its address (ADR 0034, section 9). */
    val namespace: String = "",
    /**
     * The baseline margins of every flow block (`marginTop`/`marginBottom` only; contract
     * `ThemeResource.defaultBlockStyles`), applied from rendering defaults V7. Null or empty: the
     * renderer's own fallback.
     */
    @Json val defaultBlockStyles: Map<String, Any?>? = null,
    /**
     * The themes this one inherits from (contract ADR 0015), a later one winning, each catalog by alias, its own catalog's key
     * included. The other members then hold only what this theme sets itself ([ThemeInheritance]).
     */
    @Json val inheritsFrom: List<CatalogThemeRef> = emptyList(),
) {
    /** Its catalog, by its address. */
    val catalogId: app.epistola.suite.common.ids.CatalogId get() = app.epistola.suite.common.ids.CatalogId(namespace, catalogKey, app.epistola.suite.common.ids.TenantId(tenantKey))
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextFields
import app.epistola.catalog.protocol.TextResource
import app.epistola.catalog.schema.DataContracts
import app.epistola.generation.PlaceholderField
import app.epistola.generation.PlaceholderFields
import app.epistola.generation.StandardTextFilling
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.revisions.DraftResources
import app.epistola.suite.catalog.revisions.ResourceContentStore
import app.epistola.suite.catalog.revisions.ResourceMetadata
import app.epistola.suite.catalog.revisions.StoredContent
import app.epistola.suite.common.PageRequest
import app.epistola.suite.common.Paging
import app.epistola.suite.common.ResultPage
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.datatypes.DataTypeScopes
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.mapper.RowMapper
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Writes and reads the standard texts of a catalog version (ADR 0033): one content per text,
 * `{ "resource": <its wire form> }`, stored by hash in `resource_contents`, and the version's row
 * naming it ([DraftResources]). Read back through `version_texts`, the same for a draft and a
 * release.
 */
@Component
class TextStore(
    private val objectMapper: ObjectMapper,
    private val contents: ResourceContentStore,
    private val scopes: DataTypeScopes,
) {
    /** The content of text [key]. */
    fun payload(key: String, text: TextContent): JsonNode = objectMapper.createObjectNode().set("resource", objectMapper.valueToTree<JsonNode>(text.resource(key)))

    /** Stores [text] as text [key] of version [at] and returns its content hash. */
    fun store(handle: Handle, at: ContentVersion, key: String, text: TextContent): String = contents.store(handle, at.tenantKey, TEXT, ResourceMetadata.carried(handle, at, TEXT, key, payload(key, text), text.metadata, objectMapper))

    /** Adds text [id] to draft [at]; one already there is a unique violation. */
    fun create(handle: Handle, at: ContentVersion, id: TextId, text: TextContent, actor: UUID?): Text {
        DraftResources.insert(handle, at, TEXT, id.key.value, store(handle, at, id.key.value, text), text.name, text.description, actor)
        return checkNotNull(get(handle, at, id)) { "Text ${id.key.value} was just written" }
    }

    /**
     * Saves [text] as text [id] of draft [at], when its revision is still [expectedRevision] (null:
     * whatever it is); null when the draft holds no such text, or it moved on.
     */
    fun save(handle: Handle, at: ContentVersion, id: TextId, text: TextContent, actor: UUID?, expectedRevision: Long? = null): Text? {
        val hash = store(handle, at, id.key.value, text)
        DraftResources.update(handle, at, TEXT, id.key.value, hash, text.name, text.description, actor, expectedRevision) ?: return null
        return get(handle, at, id)
    }

    /** Creates or replaces text [id] in draft [at]; true when it was there already. */
    fun put(handle: Handle, at: ContentVersion, id: TextId, text: TextContent, actor: UUID?): Boolean {
        val hash = store(handle, at, id.key.value, text)
        if (DraftResources.update(handle, at, TEXT, id.key.value, hash, text.name, text.description, actor) != null) return true
        DraftResources.insert(handle, at, TEXT, id.key.value, hash, text.name, text.description, actor)
        return false
    }

    /** Removes text [id] from draft [at]; false when it held none. */
    fun delete(handle: Handle, at: ContentVersion, id: TextId): Boolean = DraftResources.delete(handle, at, TEXT, id.key.value)

    /** Text [id] as version [at] holds it, or null. */
    fun get(handle: Handle, at: ContentVersion, id: TextId): Text? = handle
        .createQuery("SELECT $COLUMNS FROM version_texts t WHERE t.tenant_key = :t AND t.version_id = :v AND t.id = :key")
        .bind("t", id.tenantKey)
        .bindVersion("v", at.versionId)
        .bind("key", id.key.value)
        .map { rs, _ -> row(rs, at.catalog, handle) }
        .findOne()
        .orElse(null)

    /** Every text version [at] holds, by name. */
    fun list(handle: Handle, at: ContentVersion): List<Text> = handle
        .createQuery("SELECT $COLUMNS FROM version_texts t WHERE t.tenant_key = :t AND t.version_id = :v ORDER BY t.display_name, t.id")
        .bind("t", at.tenantKey)
        .bindVersion("v", at.versionId)
        .map { rs, _ -> row(rs, at.catalog, handle) }
        .list()

    /** The texts with [keys] version [at] holds, by key; a key it does not hold is left out. */
    fun byKeys(handle: Handle, at: ContentVersion, keys: Collection<String>): Map<String, Text> {
        if (keys.isEmpty()) return emptyMap()
        return handle
            .createQuery("SELECT $COLUMNS FROM version_texts t WHERE t.tenant_key = :t AND t.version_id = :v AND t.id = ANY(:keys)")
            .bind("t", at.tenantKey)
            .bindVersion("v", at.versionId)
            .bind("keys", keys.distinct().toTypedArray())
            .map { rs, _ -> row(rs, at.catalog, handle) }
            .list()
            .associateBy { it.key.value }
    }

    /**
     * One [page] of the texts version [at] holds, by name, paged in SQL: those whose name or
     * description contains [searchTerm] and that carry [tag], each when given.
     */
    fun page(handle: Handle, at: ContentVersion, searchTerm: String?, tag: String?, page: PageRequest): ResultPage<Text> = Paging.read(page, RowMapper { rs, _ -> row(rs, at.catalog, handle) }) {
        val sql = buildString {
            append("SELECT $COLUMNS, ${Paging.TOTAL} FROM version_texts t WHERE t.tenant_key = :t AND t.version_id = :v")
            if (!searchTerm.isNullOrBlank()) append(" AND (t.display_name ILIKE :search OR t.description ILIKE :search)")
            // Bound as a value, so a tag with a quote is a tag, not broken JSON.
            if (!tag.isNullOrBlank()) append(" AND COALESCE(t.resource -> 'tags', '[]'::jsonb) @> jsonb_build_array(CAST(:tag AS TEXT))")
            append(" ORDER BY t.display_name, t.id ${Paging.LIMIT_OFFSET}")
        }
        handle.createQuery(sql)
            .bind("t", at.tenantKey)
            .bindVersion("v", at.versionId)
            .also { q -> if (!searchTerm.isNullOrBlank()) q.bind("search", "%$searchTerm%") }
            .also { q -> if (!tag.isNullOrBlank()) q.bind("tag", tag) }
    }

    /**
     * The texts [versions] hold (each a catalog version by its id) that one of [selections] takes,
     * that carry every one of [everyTag] and hold [words] in their name or description when given;
     * by name, the versions' order breaking a tie, filtered and sorted in SQL. Each text of a version
     * comes once, whichever selections take it. What a field's offer is read from (ADR 0059, rule 2).
     */
    fun offered(handle: Handle, tenantKey: TenantKey, versions: Map<UUID, CatalogId>, selections: List<TextSelection>, everyTag: List<String>, words: String?): List<Text> {
        val taking = selections.filter { it.versions.isNotEmpty() }
        if (versions.isEmpty() || taking.isEmpty()) return emptyList()
        val sql = buildString {
            append("SELECT $COLUMNS FROM version_texts t WHERE t.tenant_key = :t AND t.version_id = ANY(:versions) AND (")
            taking.forEachIndexed { i, selection ->
                if (i > 0) append(" OR ")
                append("(t.version_id = ANY(:in$i)")
                val selectors = buildList {
                    if (selection.keys.isNotEmpty()) add("t.id = ANY(:keys$i)")
                    if (selection.tags.isNotEmpty()) add("jsonb_exists_any(COALESCE(t.resource -> 'tags', '[]'::jsonb), CAST(:tags$i AS TEXT[]))")
                }
                // A source with neither keys nor tags takes every text of its catalogs.
                if (selectors.isNotEmpty()) append(selectors.joinToString(" OR ", prefix = " AND (", postfix = ")"))
                append(")")
            }
            append(")")
            if (everyTag.isNotEmpty()) append(" AND jsonb_exists_all(COALESCE(t.resource -> 'tags', '[]'::jsonb), CAST(:everyTag AS TEXT[]))")
            if (!words.isNullOrBlank()) append(" AND (t.display_name ILIKE :search OR t.description ILIKE :search)")
            append(" ORDER BY t.display_name, t.id, array_position(:versions, t.version_id)")
        }
        return handle.createQuery(sql)
            .bind("t", tenantKey)
            .bindArray("versions", UUID::class.java, versions.keys.toList())
            .also { q ->
                taking.forEachIndexed { i, selection ->
                    q.bindArray("in$i", UUID::class.java, selection.versions)
                    if (selection.keys.isNotEmpty()) q.bindArray("keys$i", String::class.java, selection.keys)
                    if (selection.tags.isNotEmpty()) q.bindArray("tags$i", String::class.java, selection.tags)
                }
            }
            .also { q -> if (everyTag.isNotEmpty()) q.bindArray("everyTag", String::class.java, everyTag) }
            .also { q -> if (!words.isNullOrBlank()) q.bind("search", "%${escapeLike(words.trim())}%") }
            .map { rs, _ -> row(rs, versions.getValue(rs.getObject("version_id", UUID::class.java)), handle) }
            .list()
    }

    private fun escapeLike(words: String): String = words.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun row(rs: ResultSet, catalog: CatalogId, handle: Handle): Text = Text(
        id = TextId(TextKey.of(rs.getString("id")), catalog),
        resource = resourceOf(rs.getString("payload"), handle, ContentVersion(catalog, rs.getObject("version_id", UUID::class.java))),
        revision = rs.getLong("revision"),
        createdAt = rs.getObject("created_at", OffsetDateTime::class.java),
        updatedAt = rs.getObject("updated_at", OffsetDateTime::class.java),
    )

    private fun resourceOf(payload: String, handle: Handle, at: ContentVersion): TextResource {
        val raw = StoredContent.resourceOf(objectMapper.readTree(payload))
        val text = objectMapper.treeToValue(raw, TextResource::class.java)
        fun legacy(node: JsonNode): Boolean = (node.isObject && node.get("type")?.asString() == "field" && node.get("attrs")?.has("path") == true) || ((node.isObject || node.isArray) && node.any(::legacy))
        if (!legacy(raw)) return text
        val fields = text.dataType?.let {
            val view = DataContracts.fieldView(mapOf("\$ref" to it.ref), scopes.of(handle, at))
            PlaceholderFields(TextFields.simpleFields(view, throughLists = false).associate { field -> field.path to PlaceholderField(field.type, field.format, field.required, field.label) })
        } ?: PlaceholderFields.NONE
        return text.copy(alternatives = text.alternatives.map { it.copy(content = StandardTextFilling.upgradeLegacyContent(it.content, fields)) })
    }

    companion object {
        /** The resource type, and content kind, of a standard text. */
        const val TEXT = "text"

        private const val COLUMNS = "t.id, t.version_id, t.payload::text AS payload, t.revision, t.created_at, t.updated_at"
    }
}

/**
 * What one source of a field's offer takes (ADR 0059, rule 2): in the catalog [versions] (by id), the
 * texts with one of [keys] or carrying one of [tags]; every text of them when it names neither.
 */
data class TextSelection(val versions: List<UUID>, val keys: List<String>, val tags: List<String>)

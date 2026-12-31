// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.common.ids

import com.fasterxml.jackson.annotation.JsonValue
import java.util.UUID

abstract class EntityIdBase(private val parent: EntityIdBase?) {

    /** Most-specific id type name, used in the URN (e.g. "tenant", "user", "variant") */
    protected abstract val type: String

    /** One segment for this id in the hierarchical path */
    protected abstract fun segment(): String

    /** Path without type prefix, e.g. tenantA/email/v1 */
    fun path(): String = "$type:" + generateSequence(this) { it.parent }
        .toList()
        .asReversed()
        .joinToString("/") { it.segment() }

    /** Full URN, e.g. urn:epistola:variant:tenantA/email/v1 */
    fun toUrn(nid: String = "epistola"): String = "urn:$nid:${path()}"

    @JsonValue
    override fun toString() = path()
}

abstract class EntityId<T : EntityKey<T, V>, V : Any, P : EntityIdBase?>(
    open val key: T,
    parent: P,
) : EntityIdBase(parent) {
    override fun segment(): String = key.value.toString()
}

data class TenantId(override val key: TenantKey) : EntityId<TenantKey, String, Nothing?>(key, null) {
    override val type = "tenant"
}

/**
 * A catalog of a tenant, by its full address within the tenant: its [namespace] and [key] (ADR 0034,
 * section 9). Every address names one catalog, since a catalog is unique by namespace and key in its
 * tenant. Part of the address chain: TenantId → CatalogId → the resource's own id (TemplateId,
 * ThemeId, StencilId, ...).
 *
 * This chain is a resource's *address*, which moves. Its immutable identity is a separate value,
 * [app.epistola.suite.common.ids.ResourceIdentity]; tables store a catalog's `catalog_id`.
 */
data class CatalogId(
    val namespace: String,
    override val key: CatalogKey,
    val tenantId: TenantId,
) : EntityId<CatalogKey, String, TenantId>(key, tenantId) {
    override val type = "catalog"
    val tenantKey get() = tenantId.key

    init {
        require(namespace.isNotBlank()) { "A catalog is named by its namespace and key: ${key.value} has no namespace" }
    }

    /** Its segment of a resource's path names it in full, `namespace/key`, as two catalogs may share a key. */
    override fun segment(): String = "$namespace/${key.value}"

    /** `namespace/key`, as a catalog's pages and tools address it. */
    val address: String get() = "$namespace/${key.value}"

    companion object {
        /** The catalog [address] (`namespace/key`, as [CatalogId.address] writes it) names in [tenantId]. */
        fun of(address: String, tenantId: TenantId): CatalogId {
            require('/' in address) { "A catalog address is namespace/key: $address" }
            return CatalogId(address.substringBefore('/'), CatalogKey.of(address.substringAfter('/')), tenantId)
        }
    }
}

class UserId(key: UserKey, tenantId: TenantId) : EntityId<UserKey, UUID, TenantId>(key, tenantId) {
    override val type = "user"
    val tenantKey = tenantId.key
}

data class TemplateId(
    override val key: TemplateKey,
    val catalogId: CatalogId,
) : EntityId<TemplateKey, String, CatalogId>(key, catalogId) {
    override val type = "template"
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
}

class VariantId(key: VariantKey, val templateId: TemplateId) : EntityId<VariantKey, String, TemplateId>(key, templateId) {
    override val type = "variant"
    val catalogId get() = templateId.catalogId
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
    val templateKey = templateId.key
}

class VersionId(key: VersionKey, val variantId: VariantId) : EntityId<VersionKey, Int, VariantId>(key, variantId) {
    override val type = "version"

    val catalogId get() = variantId.catalogId
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
    val templateKey = variantId.templateKey
    val variantKey = variantId.key
}

data class StencilId(
    override val key: StencilKey,
    val catalogId: CatalogId,
) : EntityId<StencilKey, String, CatalogId>(key, catalogId) {
    override val type = "stencil"
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
}

class ContractVersionId(key: VersionKey, val templateId: TemplateId) : EntityId<VersionKey, Int, TemplateId>(key, templateId) {
    override val type = "contract-version"
    val catalogId get() = templateId.catalogId
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
    val templateKey get() = templateId.key
}

class StencilVersionId(key: VersionKey, val stencilId: StencilId) : EntityId<VersionKey, Int, StencilId>(key, stencilId) {
    override val type = "stencil-version"
    val catalogId get() = stencilId.catalogId
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
    val stencilKey = stencilId.key
}

class ThemeId(
    key: ThemeKey,
    val catalogId: CatalogId,
) : EntityId<ThemeKey, String, CatalogId>(key, catalogId) {
    override val type = "theme"
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
}

class DataTypeId(
    key: DataTypeKey,
    val catalogId: CatalogId,
) : EntityId<DataTypeKey, String, CatalogId>(key, catalogId) {
    override val type = "data-type"
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
}

/** A standard text of a catalog (rich text a template offers for one of its fields). */
class TextId(
    key: TextKey,
    val catalogId: CatalogId,
) : EntityId<TextKey, String, CatalogId>(key, catalogId) {
    override val type = "text"
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
}

class EnvironmentId(key: EnvironmentKey, tenantId: TenantId) : EntityId<EnvironmentKey, String, TenantId>(key, tenantId) {
    override val type = "environment"
    val tenantKey = tenantId.key
}

class AttributeId(
    key: AttributeKey,
    val catalogId: CatalogId,
) : EntityId<AttributeKey, String, CatalogId>(key, catalogId) {
    override val type = "attribute"
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
}

data class CodeListId(
    override val key: CodeListKey,
    val catalogId: CatalogId,
) : EntityId<CodeListKey, String, CatalogId>(key, catalogId) {
    override val type = "code-list"
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
}

data class FontId(
    override val key: FontKey,
    val catalogId: CatalogId,
) : EntityId<FontKey, String, CatalogId>(key, catalogId) {
    override val type = "font"
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
}

class AssetId(
    key: AssetKey,
    val catalogId: CatalogId,
) : EntityId<AssetKey, String, CatalogId>(key, catalogId) {
    override val type = "asset"
    val tenantId get() = catalogId.tenantId
    val tenantKey get() = catalogId.tenantKey
    val catalogKey get() = catalogId.key
}

class DocumentId(key: DocumentKey, tenantId: TenantId) : EntityId<DocumentKey, UUID, TenantId>(key, tenantId) {
    override val type = "document"
}

class GenerationRequestId(key: GenerationRequestKey, tenantId: TenantId) : EntityId<GenerationRequestKey, UUID, TenantId>(key, tenantId) {
    override val type = "generation-request"
    val tenantKey = tenantId.key
}

class BatchId(key: BatchKey, tenantId: TenantId) : EntityId<BatchKey, UUID, TenantId>(key, tenantId) {
    override val type = "batch"
    val tenantKey = tenantId.key
}

class ApiKeyId(key: ApiKeyKey, tenantId: TenantId) : EntityId<ApiKeyKey, UUID, TenantId>(key, tenantId) {
    override val type = "api-key"
    val tenantKey = tenantId.key
}

class SupportRequestId(key: SupportRequestKey, tenantId: TenantId) : EntityId<SupportRequestKey, UUID, TenantId>(key, tenantId) {
    override val type = "feedback"
    val tenantKey = tenantId.key
}

class SupportRequestCommentId(key: SupportRequestCommentKey, supportRequestId: SupportRequestId) : EntityId<SupportRequestCommentKey, UUID, SupportRequestId>(key, supportRequestId) {
    override val type = "feedback-comment"
    val supportRequestKey = supportRequestId.key
    val tenantKey = supportRequestId.tenantKey
}

class QualityFindingId(key: QualityFindingKey, tenantId: TenantId) : EntityId<QualityFindingKey, UUID, TenantId>(key, tenantId) {
    override val type = "quality-finding"
    val tenantKey = tenantId.key
}

class QualityFindingCommentId(
    key: QualityFindingCommentKey,
    findingId: QualityFindingId,
) : EntityId<QualityFindingCommentKey, UUID, QualityFindingId>(key, findingId) {
    override val type = "quality-finding-comment"
    val findingKey = findingId.key
    val tenantKey = findingId.tenantKey
}

class SupportRequestAssetId(key: SupportRequestAssetKey, supportRequestId: SupportRequestId) : EntityId<SupportRequestAssetKey, UUID, SupportRequestId>(key, supportRequestId) {
    override val type = "feedback-asset"
    val supportRequestKey = supportRequestId.key
    val tenantKey = supportRequestId.tenantKey
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.common.ids

import app.epistola.catalog.protocol.CatalogKeys
import app.epistola.suite.common.UUIDv7
import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonValue
import java.io.Serializable
import java.util.UUID

/**
 * Base interface for all typed entity IDs.
 * Provides compile-time type safety to prevent accidental misuse of IDs
 * (e.g., passing a TemplateKey where a TenantKey is expected).
 *
 * Generic over both the concrete key type (T) and the value type (V).
 * Extends [Serializable] so keys can be stored in JDBC-backed HTTP sessions
 * (e.g., as part of [EpistolaPrincipal] in the Spring Security context).
 */
interface EntityKey<T : EntityKey<T, V>, V : Any> : Serializable {
    val value: V
}

/** Marker interface for slug-based keys (String value). */
interface SlugKey<T : SlugKey<T>> : EntityKey<T, String>

/** Marker interface for numeric keys like incrementing numbers. */
interface NumericKey<T : NumericKey<T>> : EntityKey<T, Int>

/** Marker interface for UUID-based keys. */
interface UuidKey<T : UuidKey<T>> : EntityKey<T, UUID>

/**
 * What a resource key chosen in this suite must be: one rule for every resource type.
 *
 * Its format is the contract's (`CatalogKeys.RESOURCE`): 3 to 50 lowercase letters and digits in
 * hyphen-separated parts, so whatever is created here can be released. On top of that come the
 * suite's own reserved words: its pages put `…/new` beside `…/{key}`, and `null` or `undefined` is
 * what a script sends for a missing value.
 *
 * The rule holds where an author chooses a key — every create command, through
 * [app.epistola.suite.validation.validateResourceKey], and the create forms — never where one is
 * read: the key types accept every key the contract does, and every key stored before, so a key
 * kept from an earlier version, or arriving in a catalog import, still reads. Fonts have no create
 * command of their own (`ImportFont` also installs catalogs), so their upload form and MCP tool
 * check it. Tenant keys keep their own rule in [TenantKey]; a catalog's key is not a resource key.
 */
object NewResourceKeys {
    val RESERVED_WORDS: Set<String> = setOf("admin", "api", "www", "system", "internal", "null", "undefined", "new", "create", "edit", "delete")

    fun fitsFormat(key: String): Boolean = CatalogKeys.isValid(key)

    fun isReserved(key: String): Boolean = key in RESERVED_WORDS

    /** The refusal for a new [kind] ("Theme", "Code list") whose key breaks the format. */
    fun formatRefusal(kind: String): String = "$kind ID must be ${CatalogKeys.MIN_LENGTH} to ${CatalogKeys.MAX_LENGTH} characters: lowercase letters and digits in hyphen-separated parts"

    /** The refusal for a new [kind] keyed with the reserved word [key]. */
    fun reservedRefusal(kind: String, key: String): String = "$kind ID '$key' is reserved and cannot be used"

    /** Why [key] cannot name a new [kind], or null when it can. */
    fun refusal(kind: String, key: String): String? = when {
        !fitsFormat(key) -> formatRefusal(kind)
        isReserved(key) -> reservedRefusal(kind, key)
        else -> null
    }
}

/**
 * Typed key for Tenant entities.
 */
@JvmInline
value class TenantKey(@JsonValue override val value: String) : SlugKey<TenantKey> {
    init {
        require(value.length in 3..63) {
            "Tenant ID must be 3-63 characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Tenant ID must match pattern: start with letter, contain only lowercase letters, numbers, and non-consecutive hyphens, and not end with hyphen"
        }
        require(value !in RESERVED_WORDS) {
            "Tenant ID '$value' is reserved and cannot be used"
        }
    }

    companion object {
        private val SLUG_PATTERN = Regex("^[a-z][a-z0-9]*(-[a-z0-9]+)*$")
        private val RESERVED_WORDS = setOf(
            "admin",
            "api",
            "www",
            "system",
            "internal",
            "null",
            "undefined",
            "tenants",
            "global",
            "platform",
        )

        fun of(value: String): TenantKey = TenantKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): TenantKey = TenantKey(value)

        fun validateOrNull(value: String): TenantKey? = runCatching { TenantKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for VariantAttributeDefinition entities.
 */
@JvmInline
value class AttributeKey(@JsonValue override val value: String) : SlugKey<AttributeKey> {
    init {
        require(value.length in 3..50) {
            "Attribute ID must be 3-50 characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Attribute ID must be lowercase letters and digits in hyphen-separated parts"
        }
    }

    companion object {
        /** The contract's resource-key pattern; a leading digit is allowed. */
        private val SLUG_PATTERN = Regex(CatalogKeys.PATTERN)

        fun of(value: String): AttributeKey = AttributeKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): AttributeKey = AttributeKey(value)

        fun validateOrNull(value: String): AttributeKey? = runCatching { AttributeKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for DocumentTemplate entities.
 */
@JvmInline
value class TemplateKey(@JsonValue override val value: String) : SlugKey<TemplateKey> {
    init {
        require(value.length in 3..50) {
            "Template ID must be 3-50 characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Template ID must be lowercase letters and digits in hyphen-separated parts"
        }
    }

    companion object {
        /** The contract's resource-key pattern; a leading digit is allowed. */
        private val SLUG_PATTERN = Regex(CatalogKeys.PATTERN)

        fun of(value: String): TemplateKey = TemplateKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): TemplateKey = TemplateKey(value)

        fun validateOrNull(value: String): TemplateKey? = runCatching { TemplateKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for TemplateVariant entities.
 */
@JvmInline
value class VariantKey(@JsonValue override val value: String) : SlugKey<VariantKey> {
    init {
        require(value.length in 3..50) {
            "Variant ID must be 3-50 characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Variant ID must be lowercase letters and digits in hyphen-separated parts"
        }
    }

    companion object {
        /** The contract's resource-key pattern; a leading digit is allowed. */
        private val SLUG_PATTERN = Regex(CatalogKeys.PATTERN)

        /**
         * Id of the default variant auto-created with every template. A fixed,
         * role-neutral provenance slug (the variant the template was created with) —
         * NOT the mutable `is_default` role, which can be reassigned to, or removed
         * from, any variant. Scoped per template by the variant PK
         * `(tenant_key, template_resource_id, id)`, so it never collides.
         */
        val INITIAL = VariantKey("initial")

        fun of(value: String): VariantKey = VariantKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): VariantKey = VariantKey(value)

        fun validateOrNull(value: String): VariantKey? = runCatching { VariantKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for TemplateVersion entities (auto-incrementing ints per variant).
 */
@JvmInline
value class VersionKey(@JsonValue override val value: Int) : NumericKey<VersionKey> {
    init {
        require(value in MIN_VERSION..MAX_VERSION) {
            "Version ID must be between $MIN_VERSION and $MAX_VERSION, got $value"
        }
    }

    companion object {
        const val MIN_VERSION = 1
        const val MAX_VERSION = 200

        fun of(value: Int): VersionKey = VersionKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: Int): VersionKey = VersionKey(value)
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for Environment entities.
 */
@JvmInline
value class EnvironmentKey(@JsonValue override val value: String) : SlugKey<EnvironmentKey> {
    init {
        require(value.length in 3..30) {
            "Environment ID must be 3-30 characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Environment ID must match pattern: start with letter, contain only lowercase letters, numbers, and non-consecutive hyphens, and not end with hyphen"
        }
    }

    companion object {
        private val SLUG_PATTERN = Regex("^[a-z][a-z0-9]*(-[a-z0-9]+)*$")

        fun of(value: String): EnvironmentKey = EnvironmentKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): EnvironmentKey = EnvironmentKey(value)

        fun validateOrNull(value: String): EnvironmentKey? = runCatching { EnvironmentKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for Theme entities.
 */
@JvmInline
value class ThemeKey(@JsonValue override val value: String) : SlugKey<ThemeKey> {
    init {
        require(value.length in 3..50) {
            "Theme ID must be 3-50 characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Theme ID must be lowercase letters and digits in hyphen-separated parts"
        }
    }

    companion object {
        /** The contract's resource-key pattern; a leading digit is allowed. */
        private val SLUG_PATTERN = Regex(CatalogKeys.PATTERN)

        fun of(value: String): ThemeKey = ThemeKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): ThemeKey = ThemeKey(value)

        fun validateOrNull(value: String): ThemeKey? = runCatching { ThemeKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for Stencil entities.
 */
@JvmInline
value class StencilKey(@JsonValue override val value: String) : SlugKey<StencilKey> {
    init {
        require(value.length in 3..50) {
            "Stencil ID must be 3-50 characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Stencil ID must be lowercase letters and digits in hyphen-separated parts"
        }
    }

    companion object {
        /** The contract's resource-key pattern; a leading digit is allowed. */
        private val SLUG_PATTERN = Regex(CatalogKeys.PATTERN)

        fun of(value: String): StencilKey = StencilKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): StencilKey = StencilKey(value)

        fun validateOrNull(value: String): StencilKey? = runCatching { StencilKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for Asset entities: the asset's **public** key, not its identity.
 *
 * Text, like every other resource's key. It was a UUID until assets were the only resource type
 * addressed by a machine identifier, which made a catalog naming its assets readably impossible to
 * install — the importer parsed the slug straight back into a UUID. The stable internal identity is
 * `ResourceIdentity` on the resource row, and that is still a UUID.
 *
 * The pattern is deliberately looser than [SlugKey]s like [StencilKey]: it allows a leading digit,
 * because every asset created before this change is keyed by a UUID string and those must keep
 * working. [generate] still mints one, so a newly uploaded asset behaves exactly as it did; naming
 * an asset is a separate change.
 */
@JvmInline
value class AssetKey(@JsonValue override val value: String) : SlugKey<AssetKey> {
    init {
        require(value.length in 1..50) {
            "Asset key must be 1-50 characters, got ${value.length}"
        }
        require(KEY_PATTERN.matches(value)) {
            "Asset key must contain only lowercase letters, numbers and non-consecutive hyphens, and not start or end with a hyphen"
        }
    }

    companion object {
        /** Admits a UUID string (leading digit, hex segments) as well as a readable slug. */
        private val KEY_PATTERN = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")

        /**
         * Mints a key for a newly created asset.
         *
         * Still a UUID string: nothing in the product asks a person to name an asset yet, and
         * deriving one from a filename raises collision and rename questions this change does not
         * answer. What changed is which keys can be *read*, not which are written.
         */
        fun generate(): AssetKey = AssetKey(UUIDv7.generate().toString())
        fun of(value: UUID): AssetKey = AssetKey(value.toString())
        fun of(value: String): AssetKey = AssetKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): AssetKey = AssetKey(value)

        fun validateOrNull(value: String): AssetKey? = runCatching { AssetKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for Document entities.
 */
@JvmInline
value class DocumentKey(@JsonValue override val value: UUID) : UuidKey<DocumentKey> {
    companion object {
        fun generate(): DocumentKey = DocumentKey(UUIDv7.generate())
        fun of(value: UUID): DocumentKey = DocumentKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): DocumentKey = DocumentKey(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for DocumentGenerationRequest entities.
 */
@JvmInline
value class GenerationRequestKey(@JsonValue override val value: UUID) : UuidKey<GenerationRequestKey> {
    companion object {
        fun generate(): GenerationRequestKey = GenerationRequestKey(UUIDv7.generate())
        fun of(value: UUID): GenerationRequestKey = GenerationRequestKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): GenerationRequestKey = GenerationRequestKey(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for DocumentGenerationBatch entities.
 */
@JvmInline
value class BatchKey(@JsonValue override val value: UUID) : UuidKey<BatchKey> {
    companion object {
        fun generate(): BatchKey = BatchKey(UUIDv7.generate())
        fun of(value: UUID): BatchKey = BatchKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): BatchKey = BatchKey(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for API key entities.
 */
@JvmInline
value class ApiKeyKey(@JsonValue override val value: UUID) : UuidKey<ApiKeyKey> {
    companion object {
        fun generate(): ApiKeyKey = ApiKeyKey(UUIDv7.generate())
        fun of(value: UUID): ApiKeyKey = ApiKeyKey(value)
        fun of(value: String): ApiKeyKey = ApiKeyKey(UUID.fromString(value))

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): ApiKeyKey = ApiKeyKey(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for an application: a calling system in one tenant (ADR 0054). UUIDv7, never reused.
 */
@JvmInline
value class ApplicationKey(@JsonValue override val value: UUID) : UuidKey<ApplicationKey> {
    companion object {
        fun generate(): ApplicationKey = ApplicationKey(UUIDv7.generate())
        fun of(value: UUID): ApplicationKey = ApplicationKey(value)
        fun of(value: String): ApplicationKey = ApplicationKey(UUID.fromString(value))

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): ApplicationKey = ApplicationKey(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for User entities.
 */
@JvmInline
value class UserKey(@JsonValue override val value: UUID) : UuidKey<UserKey> {
    companion object {
        fun generate(): UserKey = UserKey(UUIDv7.generate())
        fun of(value: UUID): UserKey = UserKey(value)
        fun of(value: String): UserKey = UserKey(UUID.fromString(value))

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): UserKey = UserKey(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for Feedback entities.
 */
@JvmInline
value class SupportRequestKey(@JsonValue override val value: UUID) : UuidKey<SupportRequestKey> {
    companion object {
        fun generate(): SupportRequestKey = SupportRequestKey(UUIDv7.generate())
        fun of(value: UUID): SupportRequestKey = SupportRequestKey(value)
        fun of(value: String): SupportRequestKey = SupportRequestKey(UUID.fromString(value))

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): SupportRequestKey = SupportRequestKey(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for SupportRequestComment entities.
 */
@JvmInline
value class SupportRequestCommentKey(@JsonValue override val value: UUID) : UuidKey<SupportRequestCommentKey> {
    companion object {
        fun generate(): SupportRequestCommentKey = SupportRequestCommentKey(UUIDv7.generate())
        fun of(value: UUID): SupportRequestCommentKey = SupportRequestCommentKey(value)
        fun of(value: String): SupportRequestCommentKey = SupportRequestCommentKey(UUID.fromString(value))

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): SupportRequestCommentKey = SupportRequestCommentKey(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for QualityFinding entities.
 *
 * A finding's key is minted once, when a source first reports its fingerprint, and is then
 * **stable for the life of that fingerprint** — reconciliation reopens the existing row rather
 * than inserting a new one, so comments hang off a key that survives a resolve/resurface cycle.
 */
@JvmInline
value class QualityFindingKey(@JsonValue override val value: UUID) : UuidKey<QualityFindingKey> {
    companion object {
        fun generate(): QualityFindingKey = QualityFindingKey(UUIDv7.generate())
        fun of(value: UUID): QualityFindingKey = QualityFindingKey(value)
        fun of(value: String): QualityFindingKey = QualityFindingKey(UUID.fromString(value))

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): QualityFindingKey = QualityFindingKey(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for QualityFindingComment entities.
 */
@JvmInline
value class QualityFindingCommentKey(@JsonValue override val value: UUID) : UuidKey<QualityFindingCommentKey> {
    companion object {
        fun generate(): QualityFindingCommentKey = QualityFindingCommentKey(UUIDv7.generate())
        fun of(value: UUID): QualityFindingCommentKey = QualityFindingCommentKey(value)
        fun of(value: String): QualityFindingCommentKey = QualityFindingCommentKey(UUID.fromString(value))

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): QualityFindingCommentKey = QualityFindingCommentKey(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for SupportRequestAsset entities.
 */
@JvmInline
value class SupportRequestAssetKey(@JsonValue override val value: UUID) : UuidKey<SupportRequestAssetKey> {
    companion object {
        fun generate(): SupportRequestAssetKey = SupportRequestAssetKey(UUIDv7.generate())
        fun of(value: UUID): SupportRequestAssetKey = SupportRequestAssetKey(value)
        fun of(value: String): SupportRequestAssetKey = SupportRequestAssetKey(UUID.fromString(value))

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): SupportRequestAssetKey = SupportRequestAssetKey(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

/**
 * Typed key for data types (contract ADR 0009): the contract's resource key.
 */
@JvmInline
value class DataTypeKey(@JsonValue override val value: String) : SlugKey<DataTypeKey> {
    init {
        require(value.length in CatalogKeys.MIN_LENGTH..CatalogKeys.MAX_LENGTH) {
            "Data type ID must be ${CatalogKeys.MIN_LENGTH}-${CatalogKeys.MAX_LENGTH} characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Data type ID must be lowercase letters and digits in hyphen-separated parts"
        }
    }

    companion object {
        /** The contract's resource-key pattern; a leading digit is allowed. */
        private val SLUG_PATTERN = Regex(CatalogKeys.PATTERN)

        fun of(value: String): DataTypeKey = DataTypeKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): DataTypeKey = DataTypeKey(value)

        fun validateOrNull(value: String): DataTypeKey? = runCatching { DataTypeKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for standard texts: the contract's resource key.
 */
@JvmInline
value class TextKey(@JsonValue override val value: String) : SlugKey<TextKey> {
    init {
        require(value.length in CatalogKeys.MIN_LENGTH..CatalogKeys.MAX_LENGTH) {
            "Text ID must be ${CatalogKeys.MIN_LENGTH}-${CatalogKeys.MAX_LENGTH} characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Text ID must be lowercase letters and digits in hyphen-separated parts"
        }
    }

    companion object {
        /** The contract's resource-key pattern; a leading digit is allowed. */
        private val SLUG_PATTERN = Regex(CatalogKeys.PATTERN)

        fun of(value: String): TextKey = TextKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): TextKey = TextKey(value)

        fun validateOrNull(value: String): TextKey? = runCatching { TextKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for CodeList entities.
 */
@JvmInline
value class CodeListKey(@JsonValue override val value: String) : SlugKey<CodeListKey> {
    init {
        require(value.length in 3..64) {
            "Code list ID must be 3-64 characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Code list ID must be lowercase letters and digits in hyphen-separated parts"
        }
    }

    companion object {
        /** The contract's resource-key pattern; a leading digit is allowed. */
        private val SLUG_PATTERN = Regex(CatalogKeys.PATTERN)

        fun of(value: String): CodeListKey = CodeListKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): CodeListKey = CodeListKey(value)

        fun validateOrNull(value: String): CodeListKey? = runCatching { CodeListKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key (slug) for Font families.
 */
@JvmInline
value class FontKey(@JsonValue override val value: String) : SlugKey<FontKey> {
    init {
        require(value.length in 2..64) {
            "Font slug must be 2-64 characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Font slug must be lowercase letters and digits in hyphen-separated parts"
        }
    }

    companion object {
        /** The contract's resource-key pattern; a leading digit is allowed. */
        private val SLUG_PATTERN = Regex(CatalogKeys.PATTERN)

        fun of(value: String): FontKey = FontKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): FontKey = FontKey(value)

        fun validateOrNull(value: String): FontKey? = runCatching { FontKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for Catalog entities.
 */
@JvmInline
value class CatalogKey(@JsonValue override val value: String) : SlugKey<CatalogKey> {
    init {
        require(value.length in 3..50) {
            "Catalog ID must be 3-50 characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Catalog ID must match pattern: start with letter, contain only lowercase letters, numbers, and non-consecutive hyphens, and not end with hyphen"
        }
    }

    companion object {
        private val SLUG_PATTERN = Regex("^[a-z][a-z0-9]*(-[a-z0-9]+)*$")

        /**
         * The key of the default catalog every tenant is provisioned with. This is a
         * real, permanent domain constant — not a request-path fallback: production
         * REST/UI/MCP callers always carry an explicit catalog. Use it only to name
         * the default catalog itself (seeding, tests, the tenant-bootstrap path).
         */
        val DEFAULT = CatalogKey("default")

        fun of(value: String): CatalogKey = CatalogKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): CatalogKey = CatalogKey(value)

        fun validateOrNull(value: String): CatalogKey? = runCatching { CatalogKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * Typed key for Feature toggle entries.
 */
@JvmInline
value class FeatureKey(@JsonValue override val value: String) : SlugKey<FeatureKey> {
    init {
        require(value.length in 3..50) {
            "Feature key must be 3-50 characters, got ${value.length}"
        }
        require(SLUG_PATTERN.matches(value)) {
            "Feature key must match pattern: start with letter, contain only lowercase letters, numbers, and non-consecutive hyphens, and not end with hyphen"
        }
    }

    companion object {
        private val SLUG_PATTERN = Regex("^[a-z][a-z0-9]*(-[a-z0-9]+)*$")

        fun of(value: String): FeatureKey = FeatureKey(value)

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): FeatureKey = FeatureKey(value)

        fun validateOrNull(value: String): FeatureKey? = runCatching { FeatureKey(value) }.getOrNull()
    }

    override fun toString(): String = value
}

/**
 * A catalog resource's stable identity — the `resource_id` every one of the seven resource tables
 * is keyed by, and the thing every dependant row points at.
 *
 * Deliberately **not** named `ResourceId`: in this package `TemplateId`, `ThemeId` and friends are
 * [EntityId] chains naming *where* a resource lives, which is the one thing an identity is defined
 * not to be. `ResourceKey` would be worse still — `resource_key` is the address key in
 * `catalog_resources`.
 *
 * Opaque on purpose. The readable handle for a resource is its address (see [EntityIdBase.toUrn]),
 * which says what the thing is and where it lives; this value only has to be unique and never
 * change. Do not surface it as a name, and do not put it on a public wire contract.
 */
@JvmInline
value class ResourceIdentity(@JsonValue override val value: UUID) : UuidKey<ResourceIdentity> {
    companion object {
        fun generate(): ResourceIdentity = ResourceIdentity(UUIDv7.generate())
        fun of(value: UUID): ResourceIdentity = ResourceIdentity(value)
        fun of(value: String): ResourceIdentity = ResourceIdentity(UUID.fromString(value))

        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): ResourceIdentity = ResourceIdentity(UUID.fromString(value))
    }

    override fun toString(): String = value.toString()
}

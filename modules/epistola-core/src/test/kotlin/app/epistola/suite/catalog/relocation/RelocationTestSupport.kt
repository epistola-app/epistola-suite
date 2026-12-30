// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.relocation

import app.epistola.suite.assets.AssetMediaType
import app.epistola.suite.assets.commands.UploadAsset
import app.epistola.suite.attributes.codelists.commands.CreateCodeList
import app.epistola.suite.attributes.codelists.model.CodeListEntry
import app.epistola.suite.attributes.codelists.model.CodeListSource
import app.epistola.suite.attributes.commands.CreateAttributeDefinition
import app.epistola.suite.catalog.CatalogKey
import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.dependencies.MissingDependencyDeclarer
import app.epistola.suite.catalog.graph.CatalogResourceType
import app.epistola.suite.catalog.graph.ResourceAddress
import app.epistola.suite.common.ids.AssetKey
import app.epistola.suite.common.ids.AttributeId
import app.epistola.suite.common.ids.AttributeKey
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CodeListId
import app.epistola.suite.common.ids.CodeListKey
import app.epistola.suite.common.ids.ResourceIdentity
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.common.ids.VersionId
import app.epistola.suite.common.ids.VersionKey
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.fonts.commands.ImportFont
import app.epistola.suite.fonts.commands.ImportFontVariant
import app.epistola.suite.fonts.model.FontKind
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.commands.CreateStencil
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.MarkVariantReady
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.model.Node
import app.epistola.suite.templates.model.Slot
import app.epistola.suite.templates.model.TemplateDocument
import app.epistola.suite.templates.model.ThemeRef
import app.epistola.suite.templates.queries.variants.GetVariantContent
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestImages
import app.epistola.suite.testing.declaresUsed
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testAddress
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withRequiredDataExample
import app.epistola.suite.themes.commands.CreateTheme
import app.epistola.template.model.ThemeRefOverride
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ResourceLoader
import tools.jackson.databind.ObjectMapper

/**
 * What the relocation tests share: a tenant with a few authored catalogs, a way to create a
 * resource of any movable type at a chosen address, and the preview/move round trip.
 *
 * Every piece of state is created through production commands, as the ADR requires of relocation
 * tests; the SQL here only reads.
 */
abstract class RelocationTestSupport : IntegrationTestBase() {
    @Autowired
    protected lateinit var jdbi: Jdbi

    @Autowired
    protected lateinit var objectMapper: ObjectMapper

    @Autowired
    private lateinit var resourceLoader: ResourceLoader

    @Autowired
    private lateinit var dependencyDeclarer: MissingDependencyDeclarer

    protected val letters: CatalogKey = CatalogKey.of("letters")
    protected val shared: CatalogKey = CatalogKey.of("shared")
    protected val archive: CatalogKey = CatalogKey.of("archive")

    /** A fresh tenant that has [catalogs] as authored catalogs besides `default`. */
    protected fun tenantWith(name: String, catalogs: List<CatalogKey> = listOf(letters, shared)): TenantKey {
        val tenant = createTenant(name).id
        withMediator { catalogs.forEach { CreateCatalog(tenant, it, it.value.replaceFirstChar(Char::uppercase)).execute() } }
        createdCatalogs[tenant] = catalogs
        return tenant
    }

    protected fun catalogId(tenant: TenantKey, catalog: CatalogKey) = testCatalog(TenantId(tenant), catalog)

    /** The catalogs [tenantWith] created for [tenant], in the order it created them. */
    protected fun catalogsOf(tenant: TenantKey): List<CatalogKey> = createdCatalogs.getValue(tenant)

    private val createdCatalogs = mutableMapOf<TenantKey, List<CatalogKey>>()

    protected fun preview(tenant: TenantKey, vararg relocations: ResourceRelocation): CatalogResourceMovePreview = preview(tenant, relocations.toList())

    protected fun preview(tenant: TenantKey, relocations: List<ResourceRelocation>): CatalogResourceMovePreview = withMediator { PreviewCatalogResourceMove(tenant, relocations, catalogVersion = null).query() }

    /** Previews [relocations], requires the plan to be executable, and applies it. */
    protected fun move(tenant: TenantKey, vararg relocations: ResourceRelocation): CatalogResourceMovePreview = move(tenant, relocations.toList())

    protected fun move(tenant: TenantKey, relocations: List<ResourceRelocation>): CatalogResourceMovePreview {
        val plan = preview(tenant, relocations)
        assertThat(plan.blockers).describedAs("blockers for %s", relocations.map { it.source.id }).isEmpty()
        return withMediator { MoveCatalogResources(tenant, relocations, plan.planFingerprint, catalogVersion = null).execute() }
    }

    /**
     * The identity registered at [address] right now, or null when nothing occupies it. A move leaves
     * nothing behind, so the old address answers null.
     */
    protected fun identityAt(tenant: TenantKey, address: ResourceAddress): ResourceIdentity? = jdbi.withHandle<ResourceIdentity?, Exception> { handle ->
        handle.createQuery(
            """
            SELECT resource_id FROM catalog_resources
            WHERE tenant_key = :tenantKey AND resource_type = :resourceType
              AND catalog_id = ${catalogAt("tenantKey", "catalogKey")} AND resource_key = :resourceKey
            """,
        )
            .bind("tenantKey", tenant)
            .bind("resourceType", address.type.wireName)
            .bindCatalog("catalogKey", testCatalog(tenant, address.catalogKey))
            .bind("resourceKey", address.key)
            .map { rs, _ -> ResourceIdentity.of(rs.getString("resource_id")) }
            .findOne()
            .orElse(null)
    }

    /**
     * Creates a resource of [movable]'s type at [catalog]/[key] and returns its address. An image's
     * key is the one given, uploaded with an explicit id, so every type can be placed exactly.
     */
    protected fun create(tenant: TenantKey, movable: MovableResource, catalog: CatalogKey, key: String): ResourceAddress = withMediator {
        val catalogId = catalogId(tenant, catalog)
        when (movable) {
            MovableResource.STENCIL -> CreateStencil(StencilId(StencilKey.of(key), catalogId), "Stencil $key", catalogVersion = null).execute()

            MovableResource.ATTRIBUTE -> CreateAttributeDefinition(AttributeId(AttributeKey.of(key), catalogId), "Attribute $key", catalogVersion = null).execute()

            MovableResource.TEMPLATE -> CreateDocumentTemplate(TemplateId(TemplateKey.of(key), catalogId), "Template $key", catalogVersion = null).execute()

            MovableResource.CODE_LIST -> CreateCodeList(
                CodeListId(CodeListKey.of(key), catalogId),
                displayName = "Code list $key",
                sourceType = CodeListSource.INLINE,
                // An inline code list must have at least one entry.
                entries = listOf(CodeListEntry("nl", "Nederlands"), CodeListEntry("en", "English")),
                catalogVersion = null,
            ).execute()

            MovableResource.ASSET -> uploadPng(tenant, catalog, key)

            MovableResource.FONT -> importFont(tenant, catalog, key)

            MovableResource.THEME -> CreateTheme(ThemeId(ThemeKey.of(key), catalogId), "Theme $key", catalogVersion = null).execute()

            MovableResource.DATA_TYPE -> app.epistola.suite.datatypes.commands.CreateDataType(
                app.epistola.suite.common.ids.DataTypeId(app.epistola.suite.common.ids.DataTypeKey.of(key), catalogId),
                "Data type $key",
                schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string"))),
                dataExamples = listOf(app.epistola.catalog.protocol.DataTypeExampleEntry("utrecht", "Utrecht", mapOf("city" to "Utrecht"))),
                catalogVersion = null,
            ).execute()

            MovableResource.TEXT -> app.epistola.suite.texts.commands.CreateText(
                app.epistola.suite.common.ids.TextId(app.epistola.suite.common.ids.TextKey.of(key), catalogId),
                "Text $key",
                alternatives = listOf(
                    app.epistola.catalog.protocol.TextAlternative(mapOf("system.locale" to "nl"), mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph")))),
                    app.epistola.catalog.protocol.TextAlternative(mapOf("system.locale" to "en"), mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph")))),
                ),
                catalogVersion = null,
            ).execute()
        }
        testAddress(tenant, movable.type, catalog.value, key)
    }

    protected fun uploadPng(tenant: TenantKey, catalog: CatalogKey, key: String? = null, content: ByteArray = PNG_1X1): AssetKey = withMediator {
        UploadAsset(
            catalog = testCatalog(tenant, catalog),
            name = "${key ?: "image"}.png",
            mediaType = AssetMediaType.PNG,
            content = content,
            width = 1,
            height = 1,
            id = key?.let(AssetKey::of),
            catalogVersion = null,
        ).execute().id
    }

    /** A one-face font family at [catalog]/[slug], its face backed by an asset in the same catalog. */
    protected fun importFont(tenant: TenantKey, catalog: CatalogKey, slug: String) = withMediator {
        ImportFont(
            catalog = testCatalog(TenantId(tenant), catalog),
            slug = slug,
            name = "Font $slug",
            kind = FontKind.SANS.wire,
            variants = listOf(ImportFontVariant(400, false, "font/ttf", ttfBytes())),
            catalogVersion = null,
        ).execute()
    }

    protected fun ttfBytes(): ByteArray = resourceLoader.getResource("classpath:epistola/catalogs/system/binaries/fonts/inter/inter-Regular.ttf").contentAsByteArray

    /** A template model inserting stencil [stencilKey], qualified with [catalogKey] when given. */
    protected fun templateEmbedding(stencilKey: String, catalogKey: String? = null, nodeId: String = "stencil-instance"): TemplateDocument = templateEmbedding(listOf(Triple(nodeId, stencilKey, catalogKey)))

    /** A template model inserting every `(nodeId, stencilKey, catalogKey)` in [stencils]. */
    protected fun templateEmbedding(stencils: List<Triple<String, String, String?>>): TemplateDocument = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf("root" to Node(id = "root", type = "root", slots = listOf("children"))) +
            stencils.associate { (nodeId, stencilKey, catalogKey) ->
                nodeId to Node(
                    id = nodeId,
                    type = "stencil",
                    props = buildMap {
                        put("stencilKey", stencilKey)
                        catalogKey?.let { put("catalogKey", it) }
                    },
                )
            },
        slots = mapOf("children" to Slot(id = "children", nodeId = "root", name = "children", children = stencils.map { it.first })),
        themeRef = ThemeRef.Inherit,
    )

    /** The default variant of template [key] in [catalog]. */
    protected fun templateVariant(tenant: TenantKey, catalog: CatalogKey, key: String = "invoice") = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of(key), catalogId(tenant, catalog)))

    /**
     * Creates template [key] in [catalog], runs [setup] with its id, then sets [model] as its
     * content and marks the variant ready.
     */
    protected fun publishTemplate(
        tenant: TenantKey,
        catalog: CatalogKey,
        model: TemplateDocument,
        key: String = "invoice",
        setup: (TemplateId) -> Unit = {},
    ) {
        val variant = templateVariant(tenant, catalog, key)
        withMediator {
            CreateDocumentTemplate(variant.templateId, "Template $key", catalogVersion = null).execute().withRequiredDataExample()
            setup(variant.templateId)
            declaresUsed(variant.templateId.catalogId, model)
            UpdateVariantContent(variant, model, catalogVersion = null).execute()
            MarkVariantReady(variant, catalogVersion = null).execute()
        }
    }

    /**
     * Renders template [key] from the latest release of [catalog] through the preview path: the real
     * renderer. Integration tests wire a fake generation executor, so the generation pipeline would
     * render nothing.
     */
    protected fun assertPreviewRenders(tenant: TenantKey, catalog: CatalogKey, key: String = "invoice") {
        val pdf = withMediator {
            PreviewDocument(
                catalog = testCatalog(tenant, catalog),
                templateId = TemplateKey.of(key),
                data = objectMapper.createObjectNode(),
                variantId = VariantKey.INITIAL,
                catalogVersion = null,
            ).query()
        }
        assertThat(pdf.take(4).toByteArray()).describedAs("a PDF").isEqualTo("%PDF".toByteArray())
    }

    /**
     * Releases every catalog of [tenant], each after the catalogs it uses: a release pins the
     * release of every other catalog it uses, so those must exist first. Each catalog first declares
     * the catalogs its content uses, as its author would.
     */
    protected fun releaseAll(tenant: TenantKey, catalogs: List<CatalogKey>) {
        withMediator { dependencyDeclarer.declareMissingInTenant(tenant, ref = null) }
        val pending = catalogs.toMutableList()
        while (pending.isNotEmpty()) {
            val released = pending.filter { catalog ->
                runCatching { withMediator { mediator.releaseNext(catalogId(tenant, catalog)) } }.isSuccess
            }
            check(released.isNotEmpty()) { "No catalog of $pending could be released" }
            pending -= released.toSet()
        }
    }

    /** Styles naming font [slug], in [catalog] or relatively when it is null. */
    protected fun fontStyle(slug: String, catalog: String?): Map<String, Any> = mapOf(
        "fontFamily" to buildMap {
            put("key", slug)
            catalog?.let { put("catalogKey", it) }
        },
    )

    /** A template holding one text node, rendering with [themeRef]. */
    protected fun textModel(themeRef: ThemeRef = ThemeRef.Inherit): TemplateDocument = singleNodeModel(Node(id = "title", type = "text"), themeRef)

    /** A template holding just [node]. */
    protected fun singleNodeModel(node: Node, themeRef: ThemeRef = ThemeRef.Inherit): TemplateDocument = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf("root" to Node(id = "root", type = "root", slots = listOf("children")), node.id to node),
        slots = mapOf("children" to Slot(id = "children", nodeId = "root", name = "children", children = listOf(node.id))),
        themeRef = themeRef,
    )

    protected fun unzipText(bytes: ByteArray): Map<String, String> = buildMap {
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) put(entry.name, String(zip.readAllBytes(), Charsets.UTF_8))
                entry = zip.nextEntry
            }
        }
    }

    protected fun usesTheme(themeKey: String, catalogKey: String): TemplateDocument = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf("root" to Node(id = "root", type = "root")),
        slots = emptyMap(),
        themeRef = ThemeRefOverride(themeKey = themeKey, catalogKey = catalogKey),
    )

    protected fun emptyTemplate(): TemplateDocument = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf("root" to Node(id = "root", type = "root")),
        slots = emptyMap(),
        themeRef = ThemeRef.Inherit,
    )

    protected companion object {
        /** The PNG signature: enough for an asset row, never decoded. */
        val PNG_1X1 = TestImages.png()

        /** A real, decodable 1x1 PNG, for content a render has to draw. */
        fun renderablePng(): ByteArray = java.io.ByteArrayOutputStream().also { out ->
            javax.imageio.ImageIO.write(java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", out)
        }.toByteArray()

        fun address(tenant: app.epistola.suite.common.ids.TenantKey, type: CatalogResourceType, catalog: CatalogKey, key: String) = testAddress(tenant, type, catalog.value, key)
    }
}

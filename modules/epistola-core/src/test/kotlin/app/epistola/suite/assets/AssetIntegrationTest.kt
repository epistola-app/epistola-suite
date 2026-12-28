// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.assets

import app.epistola.suite.assets.commands.DeleteAsset
import app.epistola.suite.assets.commands.UploadAsset
import app.epistola.suite.assets.queries.FindAssetUsages
import app.epistola.suite.assets.queries.GetAsset
import app.epistola.suite.assets.queries.GetAssetContent
import app.epistola.suite.assets.queries.ListAssets
import app.epistola.suite.common.ids.AssetKey
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.model.Node
import app.epistola.suite.templates.model.Slot
import app.epistola.suite.templates.model.TemplateDocument
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.default
import app.epistola.suite.testing.testCatalog
import app.epistola.template.model.ThemeRef
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class AssetIntegrationTest : IntegrationTestBase() {

    private val testPngBytes = createMinimalPng()

    @Test
    fun `upload and retrieve asset`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")

        val asset = UploadAsset(
            catalog = testCatalog(tenant.id, CatalogKey.DEFAULT),
            name = "logo.png",
            mediaType = AssetMediaType.PNG,
            content = testPngBytes,
            width = 1,
            height = 1,
            catalogVersion = null,
        ).execute()

        assertThat(asset.id).isNotNull()
        assertThat(asset.name).isEqualTo("logo.png")
        assertThat(asset.mediaType).isEqualTo(AssetMediaType.PNG)
        assertThat(asset.sizeBytes).isEqualTo(testPngBytes.size.toLong())
        assertThat(asset.width).isEqualTo(1)
        assertThat(asset.height).isEqualTo(1)
    }

    @Test
    fun `list assets returns uploaded assets in reverse chronological order`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")

        UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "first.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()
        // The frozen test clock would give both uploads the same created_at and tie the ordering.
        testClock.advanceBy(java.time.Duration.ofSeconds(1))
        UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "second.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()

        // Scope to the authored catalog: every tenant also subscribes to the
        // shared `system` catalog, which seeds its own asset (the System Badge).
        val assets = ListAssets(tenantId = tenant.id, catalog = testCatalog(tenant.id, CatalogKey.DEFAULT), catalogVersion = null).query()

        assertThat(assets).hasSize(2)
        assertThat(assets[0].name).isEqualTo("second.png")
        assertThat(assets[1].name).isEqualTo("first.png")
    }

    @Test
    fun `list assets with search filter`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")

        UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "logo.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()
        UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "banner.jpeg", AssetMediaType.JPEG, testPngBytes, 1, 1, catalogVersion = null).execute()

        val results = ListAssets(tenantId = tenant.id, searchTerm = "logo", catalogVersion = null).query()

        assertThat(results).hasSize(1)
        assertThat(results[0].name).isEqualTo("logo.png")
    }

    @Test
    fun `get asset metadata`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")
        val uploaded = UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "test.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()

        val asset = GetAsset(tenantId = tenant.id, assetId = uploaded.id, catalogVersion = null).query()

        assertThat(asset).isNotNull
        assertThat(asset!!.name).isEqualTo("test.png")
        assertThat(asset.mediaType).isEqualTo(AssetMediaType.PNG)
    }

    @Test
    fun `get asset content`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")
        val uploaded = UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "test.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()

        val content = GetAssetContent(tenantId = tenant.id, assetId = uploaded.id, catalogVersion = null).query()

        assertThat(content).isNotNull
        assertThat(content!!.content).isEqualTo(testPngBytes)
        assertThat(content.mediaType).isEqualTo(AssetMediaType.PNG)
    }

    @Test
    fun `get asset content filters by catalog key when provided`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")
        val uploaded = UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "logo.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()

        // Matching catalog → resolves
        assertThat(GetAssetContent(tenantId = tenant.id, assetId = uploaded.id, catalog = testCatalog(tenant.id, CatalogKey.DEFAULT), catalogVersion = null).query())
            .isNotNull
        // Different catalog → not found (cross-catalog identity is respected)
        assertThat(GetAssetContent(tenantId = tenant.id, assetId = uploaded.id, catalog = testCatalog(tenant.id, CatalogKey.of("other-catalog")), catalogVersion = null).query())
            .isNull()
        // No catalog supplied → assetId-only fallback still resolves
        assertThat(GetAssetContent(tenantId = tenant.id, assetId = uploaded.id, catalogVersion = null).query())
            .isNotNull
    }

    @Test
    fun `get asset returns null for non-existent asset`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")

        val asset = GetAsset(tenantId = tenant.id, assetId = AssetKey.generate(), catalogVersion = null).query()

        assertThat(asset).isNull()
    }

    @Test
    fun `delete asset`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")
        val uploaded = UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "test.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()

        val deleted = DeleteAsset(tenantId = tenant.id, assetId = uploaded.id, catalogVersion = null).execute()
        assertThat(deleted).isTrue()

        val asset = GetAsset(tenantId = tenant.id, assetId = uploaded.id, catalogVersion = null).query()
        assertThat(asset).isNull()
    }

    @Test
    fun `delete returns false for non-existent asset`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")

        val deleted = DeleteAsset(tenantId = tenant.id, assetId = AssetKey.generate(), catalogVersion = null).execute()

        assertThat(deleted).isFalse()
    }

    @Test
    fun `tenant isolation - cannot see other tenant assets`(): Unit = withMediator {
        val tenant1 = createTenant("Tenant 1")
        val tenant2 = createTenant("Tenant 2")

        UploadAsset(testCatalog(tenant1.id, CatalogKey.DEFAULT), "tenant1-logo.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()
        UploadAsset(testCatalog(tenant2.id, CatalogKey.DEFAULT), "tenant2-logo.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()

        // Scope to the authored catalog: the shared `system` catalog every
        // tenant subscribes to seeds its own asset (the System Badge), which is
        // not a cross-tenant leak.
        val tenant1Assets = ListAssets(tenantId = tenant1.id, catalog = testCatalog(tenant1.id, CatalogKey.DEFAULT), catalogVersion = null).query()
        val tenant2Assets = ListAssets(tenantId = tenant2.id, catalog = testCatalog(tenant2.id, CatalogKey.DEFAULT), catalogVersion = null).query()

        assertThat(tenant1Assets).hasSize(1)
        assertThat(tenant1Assets[0].name).isEqualTo("tenant1-logo.png")
        assertThat(tenant2Assets).hasSize(1)
        assertThat(tenant2Assets[0].name).isEqualTo("tenant2-logo.png")
    }

    @Test
    fun `tenant isolation - cannot get other tenant asset content`(): Unit = withMediator {
        val tenant1 = createTenant("Tenant 1")
        val tenant2 = createTenant("Tenant 2")

        val uploaded = UploadAsset(testCatalog(tenant1.id, CatalogKey.DEFAULT), "secret.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()

        val content = GetAssetContent(tenantId = tenant2.id, assetId = uploaded.id, catalogVersion = null).query()

        assertThat(content).isNull()
    }

    @Test
    fun `upload rejects asset exceeding size limit`() {
        withMediator {
            val tenant = createTenant("Test Tenant")
            // A real PNG padded past 5 MB: the size is refused, not the bytes (an unreadable image is, too).
            val oversizedContent = testPngBytes.copyOf(5 * 1024 * 1024 + 1)

            assertThatThrownBy {
                UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "huge.png", AssetMediaType.PNG, oversizedContent, 100, 100, catalogVersion = null).execute()
            }.isInstanceOf(AssetTooLargeException::class.java)
        }
    }

    @Test
    fun `upload rejects blank name`() {
        withMediator {
            val tenant = createTenant("Test Tenant")

            assertThatThrownBy {
                UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "  ", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()
            }.isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `upload SVG with null dimensions`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")
        val svgBytes = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"100\" height=\"100\"><rect fill=\"red\" width=\"100\" height=\"100\"/></svg>".toByteArray()

        val asset = UploadAsset(
            catalog = testCatalog(tenant.id, CatalogKey.DEFAULT),
            name = "icon.svg",
            mediaType = AssetMediaType.SVG,
            content = svgBytes,
            width = null,
            height = null,
            catalogVersion = null,
        ).execute()

        assertThat(asset.width).isNull()
        assertThat(asset.height).isNull()
        assertThat(asset.mediaType).isEqualTo(AssetMediaType.SVG)
    }

    @Test
    fun `delete asset blocked when used in draft template version`() {
        withMediator {
            val tenant = createTenant("Test Tenant")
            val tenantId = TenantId(tenant.id)
            val asset = UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "header.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()

            val templateKey = TestIdHelpers.nextTemplateId()
            val templateId = TemplateId(templateKey, CatalogId.default(tenantId))
            CreateDocumentTemplate(id = templateId, name = "Invoice", catalogVersion = null).execute()
            val variantKey = VariantKey.INITIAL
            val variantId = VariantId(variantKey, templateId)
            UpdateVariantContent(
                variantId = variantId,
                templateModel = buildTemplateModelWithAsset(asset.id),
                catalogVersion = null,
            ).execute()

            assertThatThrownBy {
                DeleteAsset(tenantId = tenant.id, assetId = asset.id, catalogVersion = null).execute()
            }.isInstanceOf(AssetInUseException::class.java)
                .hasMessageContaining("Invoice")
        }
    }

    @Test
    fun `find asset usages returns template info for referenced asset`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")
        val tenantId = TenantId(tenant.id)
        val asset = UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "logo.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()

        val templateKey = TestIdHelpers.nextTemplateId()
        val templateId = TemplateId(templateKey, CatalogId.default(tenantId))
        CreateDocumentTemplate(id = templateId, name = "Welcome Letter", catalogVersion = null).execute()
        val variantKey = VariantKey.INITIAL
        val variantId = VariantId(variantKey, templateId)
        UpdateVariantContent(
            variantId = variantId,
            templateModel = buildTemplateModelWithAsset(asset.id),
            catalogVersion = null,
        ).execute()

        val usages = FindAssetUsages(tenantId = tenant.id, assetId = asset.id, catalogVersion = null).query()

        assertThat(usages).hasSize(1)
        assertThat(usages[0].templateName).isEqualTo("Welcome Letter")
    }

    @Test
    fun `an image a stencil uses cannot be deleted`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")
        val catalog = testCatalog(tenant.id, CatalogKey.DEFAULT)
        val asset = UploadAsset(catalog, "logo.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()
        val stencilId = app.epistola.suite.common.ids.StencilId(app.epistola.suite.common.ids.StencilKey.of("header"), catalog)
        app.epistola.suite.stencils.commands.CreateStencil(stencilId, "Header", content = buildTemplateModelWithAsset(asset.id), catalogVersion = null).execute()

        assertThat(FindAssetUsages(tenantId = tenant.id, assetId = asset.id, catalogVersion = null).query().map { it.templateName }).containsExactly("Stencil: Header")
        assertThatThrownBy { DeleteAsset(tenantId = tenant.id, assetId = asset.id, catalogVersion = null).execute() }.isInstanceOf(AssetInUseException::class.java)
    }

    @Test
    fun `find asset usages returns empty for unused asset`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")
        val asset = UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "unused.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()

        val usages = FindAssetUsages(tenantId = tenant.id, assetId = asset.id, catalogVersion = null).query()

        assertThat(usages).isEmpty()
    }

    @Test
    fun `delete asset succeeds when asset removed from template`(): Unit = withMediator {
        val tenant = createTenant("Test Tenant")
        val tenantId = TenantId(tenant.id)
        val asset = UploadAsset(testCatalog(tenant.id, CatalogKey.DEFAULT), "temp.png", AssetMediaType.PNG, testPngBytes, 1, 1, catalogVersion = null).execute()

        val templateKey = TestIdHelpers.nextTemplateId()
        val templateId = TemplateId(templateKey, CatalogId.default(tenantId))
        CreateDocumentTemplate(id = templateId, name = "Receipt", catalogVersion = null).execute()
        val variantKey = VariantKey.INITIAL
        val variantId = VariantId(variantKey, templateId)
        UpdateVariantContent(
            variantId = variantId,
            templateModel = buildTemplateModelWithAsset(asset.id),
            catalogVersion = null,
        ).execute()

        // Remove asset from template by updating with empty model
        UpdateVariantContent(
            variantId = variantId,
            templateModel = buildEmptyTemplateModel(),
            catalogVersion = null,
        ).execute()

        val deleted = DeleteAsset(tenantId = tenant.id, assetId = asset.id, catalogVersion = null).execute()
        assertThat(deleted).isTrue()
    }

    private fun buildTemplateModelWithAsset(assetId: AssetKey): TemplateDocument {
        val rootId = "root-1"
        val slotId = "slot-1"
        val imageNodeId = "image-1"
        return TemplateDocument(
            modelVersion = 1,
            root = rootId,
            nodes = mapOf(
                rootId to Node(
                    id = rootId,
                    type = "root",
                    slots = listOf(slotId),
                ),
                imageNodeId to Node(
                    id = imageNodeId,
                    type = "image",
                    props = mapOf("imageKey" to assetId.value),
                ),
            ),
            slots = mapOf(
                slotId to Slot(
                    id = slotId,
                    nodeId = rootId,
                    name = "children",
                    children = listOf(imageNodeId),
                ),
            ),
            themeRef = ThemeRef.Inherit,
        )
    }

    private fun buildEmptyTemplateModel(): TemplateDocument {
        val rootId = "root-1"
        val slotId = "slot-1"
        return TemplateDocument(
            modelVersion = 1,
            root = rootId,
            nodes = mapOf(
                rootId to Node(
                    id = rootId,
                    type = "root",
                    slots = listOf(slotId),
                ),
            ),
            slots = mapOf(
                slotId to Slot(
                    id = slotId,
                    nodeId = rootId,
                    name = "children",
                    children = emptyList(),
                ),
            ),
            themeRef = ThemeRef.Inherit,
        )
    }

    companion object {
        /** Minimal valid 1x1 PNG (67 bytes). */
        fun createMinimalPng(): ByteArray {
            val header = byteArrayOf(
                0x89.toByte(),
                0x50,
                0x4E,
                0x47,
                0x0D,
                0x0A,
                0x1A,
                0x0A, // PNG signature
            )
            val ihdr = byteArrayOf(
                0x00, 0x00, 0x00, 0x0D, // chunk length: 13
                0x49, 0x48, 0x44, 0x52, // "IHDR"
                0x00, 0x00, 0x00, 0x01, // width: 1
                0x00, 0x00, 0x00, 0x01, // height: 1
                0x08, 0x02, // bit depth: 8, color type: 2 (RGB)
                0x00, 0x00, 0x00, // compression, filter, interlace
                0x90.toByte(), 0x77, 0x53, 0xDE.toByte(), // CRC
            )
            val idat = byteArrayOf(
                0x00, 0x00, 0x00, 0x0C, // chunk length: 12
                0x49, 0x44, 0x41, 0x54, // "IDAT"
                0x08, 0xD7.toByte(), 0x63, 0xF8.toByte(),
                0xCF.toByte(), 0xC0.toByte(), 0x00, 0x00,
                0x00, 0x02, 0x00, 0x01, // compressed data
                0xE2.toByte(), 0x21, 0xBC.toByte(), 0x33, // CRC
            )
            val iend = byteArrayOf(
                0x00, 0x00, 0x00, 0x00, // chunk length: 0
                0x49, 0x45, 0x4E, 0x44, // "IEND"
                0xAE.toByte(), 0x42, 0x60, 0x82.toByte(), // CRC
            )
            return header + ihdr + idat + iend
        }
    }
}

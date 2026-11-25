// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp

import app.epistola.suite.assets.AssetMediaType
import app.epistola.suite.assets.commands.UploadAsset
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.mcp.tools.ImageMcpTools
import app.epistola.suite.mediator.MediatorContext
import app.epistola.suite.mediator.execute
import app.epistola.suite.security.EpistolaPrincipal
import app.epistola.suite.security.PlatformRole
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.TenantRole
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestImages
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.Base64
import java.util.UUID

class ImageMcpToolsIntegrationTest : IntegrationTestBase() {

    @Autowired
    private lateinit var imageMcpTools: ImageMcpTools

    private fun <T> runAsApiKey(tenantId: TenantId, block: () -> T): T = MediatorContext.runWithMediator(mediator) {
        val principal = EpistolaPrincipal(
            userId = UserKey.of(UUID.randomUUID()),
            externalId = "apikey-test",
            email = "test@apikey.example",
            displayName = "Test API Key",
            tenantMemberships = mapOf(tenantId.key to TenantRole.entries.toSet()),
            globalRoles = emptySet(),
            platformRoles = setOf(PlatformRole.TENANT_MANAGER),
            currentTenantId = tenantId.key,
        )
        SecurityContext.runWithPrincipal(principal, block)
    }

    @Test
    fun `list_images returns only images and get_image resolves exact metadata`() {
        val tenant = createTenant("MCP Image Tenant")
        val tenantId = TenantId(tenant.id)
        val image = withMediator {
            val uploaded = UploadAsset(
                catalog = testCatalog(tenant.id, CatalogKey.DEFAULT),
                name = "letterhead-logo.png",
                mediaType = AssetMediaType.PNG,
                content = TestImages.png(),
                width = 320,
                height = 80,
                catalogVersion = null,
            ).execute()
            UploadAsset(
                catalog = testCatalog(tenant.id, CatalogKey.DEFAULT),
                name = "letterhead-font.ttf",
                mediaType = AssetMediaType.TTF,
                content = byteArrayOf(4, 5, 6),
                width = null,
                height = null,
                catalogVersion = null,
            ).execute()
            uploaded
        }

        val listed = runAsApiKey(tenantId) {
            imageMcpTools.listImages(catalogId = "default", search = "letterhead")
        }
        assertThat(listed).hasSize(1)
        assertThat(listed.single().id).isEqualTo(image.id.value)
        assertThat(listed.single().name).isEqualTo("letterhead-logo.png")

        val resolved = runAsApiKey(tenantId) {
            imageMcpTools.getImage(catalogId = "default", imageId = image.id.value)
        }
        assertThat(resolved).isNotNull
        assertThat(resolved!!.mediaType).isEqualTo("image/png")
        assertThat(resolved.width).isEqualTo(320)
        assertThat(resolved.height).isEqualTo(80)

        val wrongCatalog = runAsApiKey(tenantId) {
            imageMcpTools.getImage(catalogId = "system", imageId = image.id.value)
        }
        assertThat(wrongCatalog).isNull()
    }

    @Test
    fun `upload_image refuses an SVG that references an external resource`() {
        val tenant = createTenant("MCP Unsafe SVG Tenant")
        val tenantId = TenantId(tenant.id)
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><image href="http://example.com/a.png"/></svg>"""

        assertThatThrownBy {
            runAsApiKey(tenantId) {
                imageMcpTools.uploadImage(
                    catalogId = "default",
                    name = "logo.svg",
                    content = Base64.getEncoder().encodeToString(svg.toByteArray()),
                    mediaType = "image/svg+xml",
                    imageId = null,
                )
            }
        }.isInstanceOf(ValidationException::class.java).hasMessageContaining("SVG not accepted")
        assertThat(runAsApiKey(tenantId) { imageMcpTools.listImages(catalogId = "default", search = null) }).isEmpty()
    }

    @Test
    fun `image MCP surface can upload but never change or delete an image`() {
        val mcpToolMethods = ImageMcpTools::class.java.methods
            .filter { it.isAnnotationPresent(org.springframework.ai.mcp.annotation.McpTool::class.java) }
        assertThat(mcpToolMethods.map { it.name }).containsExactlyInAnyOrder("listImages", "getImage", "uploadImage")
    }
}

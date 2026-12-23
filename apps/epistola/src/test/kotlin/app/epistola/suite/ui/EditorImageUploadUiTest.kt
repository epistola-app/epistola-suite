// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.assets.queries.ListAssets
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.CreateVariant
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.default
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.FilePayload
import org.assertj.core.api.Assertions
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/**
 * An image uploaded from the template editor's image picker lands in the template's catalog. The
 * editor posted it to the tenant-wide `/tenants/{t}/images` after creates moved into their catalog,
 * which answered "Resource not found" and stored nothing.
 */
class EditorImageUploadUiTest : BasePlaywrightTest() {

    @Test
    fun `an image uploaded from the editor's picker lands in the template's catalog`() {
        val (editorUrl, tenantId) = withMediator { setupTemplate() }

        gotoAndReady(editorUrl)
        page.getByTestId("editor-container").waitFor()
        page.waitForSelector("epistola-editor")

        page.getByTestId("palette-item-image").click()
        page.locator("#asset-picker-file").setInputFiles(FilePayload("logo.png", "image/png", png()))

        // The uploaded image is selected in the grid, ready to insert; a refused upload shows its error.
        assertThat(page.locator(".asset-picker-btn.insert")).isEnabled()
        assertThat(page.locator("#asset-picker-upload-error")).isEmpty()

        val images = withMediator { ListAssets(tenantId = tenantId.key, catalog = CatalogId.default(tenantId), catalogVersion = null).query() }
        Assertions.assertThat(images.map { it.name }).containsExactly("logo.png")
    }

    private fun setupTemplate(): Pair<String, TenantId> {
        val tenant = TestNamespaces.createTenant(TenantKey.of("ui-editor-img-${System.nanoTime()}"), "Editor Image Upload UI Test").execute()
        val tenantId = TenantId(tenant.id)
        val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(tenantId))
        val template = CreateDocumentTemplate(id = templateId, name = "Letter", catalogVersion = null).execute()
        val variantId = VariantId(TestIdHelpers.nextVariantId(), templateId)
        val variant = CreateVariant(id = variantId, title = "Default", description = null, attributes = emptyMap(), catalogVersion = null).execute()!!
        return "/tenants/${tenant.id}/catalogs/default/templates/${template.id}/variants/${variant.id}/editor" to tenantId
    }

    private fun png(): ByteArray = ByteArrayOutputStream().use { out ->
        ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", out)
        out.toByteArray()
    }
}

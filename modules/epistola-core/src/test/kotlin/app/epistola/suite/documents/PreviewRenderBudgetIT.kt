// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents

import app.epistola.generation.pdf.RenderLimitExceededException
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.documents.queries.PreviewOutcome
import app.epistola.suite.documents.queries.PreviewVariant
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.LINE_PER_ITEM
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.default
import app.epistola.suite.testing.itemsOverRenderBudget
import app.epistola.suite.testing.releaseLinePerItemTemplate
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Duration

/**
 * A preview renders with the request's data, and anyone who may view the template may ask for
 * one. A template that loops over that data must not let a large array hold the node: the render
 * stops at its budget (EPIS-2026-009). Unbounded, 60,000 items take minutes.
 */
class PreviewRenderBudgetIT : IntegrationTestBase() {

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    private fun preview(items: Int): ByteArray = withMediator {
        val tenant = createTenant("Preview Budget")
        val templateKey = TestIdHelpers.nextTemplateId()
        CreateDocumentTemplate(id = TemplateId(templateKey, CatalogId.default(TenantId(tenant.id))), name = "Lines", catalogVersion = null).execute()
        val data = objectMapper.createObjectNode().also { node -> node.putArray("items").apply { repeat(items) { add("x$it") } } }
        PreviewVariant(
            catalog = testCatalog(tenant.id, CatalogKey.DEFAULT),
            templateId = templateKey,
            variantId = VariantKey.INITIAL,
            data = data,
            templateModel = LINE_PER_ITEM,
            catalogVersion = null,
        ).query()
    }

    @Test
    fun `a preview of a loop over a huge data array stops at the render budget`() {
        assertThatThrownBy { assertTimeoutPreemptively(Duration.ofSeconds(60)) { preview(60_000) } }
            .isInstanceOf(RenderLimitExceededException::class.java)
    }

    @Test
    fun `a document preview over the render budget says so instead of throwing`() {
        val outcome = withMediator {
            val tenant = createTenant("Preview Budget")
            val templateKey = TestIdHelpers.nextTemplateId()
            mediator.releaseLinePerItemTemplate(tenant.id, templateKey)
            PreviewDocument(
                catalog = testCatalog(tenant.id, CatalogKey.DEFAULT),
                templateId = templateKey,
                data = objectMapper.readValue(itemsOverRenderBudget(), ObjectNode::class.java),
                catalogVersion = null,
            ).query()
        }

        assertThat(outcome).isInstanceOfSatisfying(PreviewOutcome.OverBudget::class.java) {
            assertThat(it.reason).contains("too large to render")
        }
    }

    @Test
    fun `an ordinary preview still renders`() {
        assertThat(preview(200).decodeToString(0, 5)).startsWith("%PDF")
    }
}

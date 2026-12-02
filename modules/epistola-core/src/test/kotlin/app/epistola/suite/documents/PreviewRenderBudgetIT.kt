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
import app.epistola.suite.documents.queries.PreviewVariant
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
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
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import tools.jackson.databind.ObjectMapper
import java.time.Duration

/**
 * A preview renders with the request's data, and anyone who may view the template may ask for
 * one. A template that loops over that data must not let a large array hold the node: the render
 * stops at its budget (EPIS-2026-009). Unbounded, 60,000 items take minutes.
 *
 * The element cap is lowered here, so the loop stops after about a thousand items however busy the
 * machine is. At the default cap, 20,000 elements took over a minute to lay out on a busy CI
 * runner, and integration tests render with deadlines too long to stop it (#1490). The deadline
 * itself is covered by RenderBudgetTest.
 */
@TestPropertySource(properties = ["epistola.generation.render-limits.max-elements=2000"])
class PreviewRenderBudgetIT : IntegrationTestBase() {

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    private val loopOverItems = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf(
            "root" to Node(id = "root", type = "root", slots = listOf("root-slot")),
            "lines" to Node(id = "lines", type = "loop", slots = listOf("lines-slot"), props = mapOf("expression" to mapOf("raw" to "items", "language" to "simple_path"), "itemAlias" to "item")),
            "line" to Node(
                id = "line",
                type = "text",
                props = mapOf("content" to mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Line {{item}}")))))),
            ),
        ),
        slots = mapOf(
            "root-slot" to Slot(id = "root-slot", nodeId = "root", name = "children", children = listOf("lines")),
            "lines-slot" to Slot(id = "lines-slot", nodeId = "lines", name = "body", children = listOf("line")),
        ),
        themeRef = ThemeRef.Inherit,
    )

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
            templateModel = loopOverItems,
            catalogVersion = null,
        ).query()
    }

    @Test
    fun `a preview of a loop over a huge data array stops at the render budget`() {
        assertThatThrownBy { assertTimeoutPreemptively(Duration.ofSeconds(60)) { preview(60_000) } }
            .isInstanceOf(RenderLimitExceededException::class.java)
    }

    @Test
    fun `an ordinary preview still renders`() {
        assertThat(preview(200).decodeToString(0, 5)).startsWith("%PDF")
    }
}

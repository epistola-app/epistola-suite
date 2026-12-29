// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.documents.batch.DocumentGenerationExecutor
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.documents.model.RequestStatus
import app.epistola.suite.documents.queries.GetDocument
import app.epistola.suite.documents.queries.GetGenerationJob
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.documents.queries.PreviewVariant
import app.epistola.suite.fonts.FontByteCache
import app.epistola.suite.generation.GenerationService
import app.epistola.suite.i18n.TenantLocaleResolver
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.storage.ContentKey
import app.epistola.suite.storage.DocumentContentStore
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.testing.DocumentSetup
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.PdfText
import app.epistola.suite.testing.SuppliedRichText
import app.epistola.suite.testing.default
import app.epistola.suite.testing.testCatalog
import io.micrometer.core.instrument.MeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * Rich text a caller supplies is data (#1564): the `{{…}}` in it is printed, never evaluated against
 * the document's own data. Every route that renders it is pinned here: a preview of the draft, a
 * preview of a release, and a generated document.
 *
 * The REST and MCP surfaces reach the same renderer through these queries; they have their own tests
 * for what is theirs (the request's shape in, the PDF out).
 */
@Timeout(60)
class SuppliedRichTextIntegrationTest : IntegrationTestBase() {

    @Autowired private lateinit var jdbi: Jdbi

    @Autowired private lateinit var contentStore: DocumentContentStore

    @Autowired private lateinit var meterRegistry: MeterRegistry

    @Autowired private lateinit var generationService: GenerationService

    @Autowired private lateinit var schemaValidator: JsonSchemaValidator

    @Autowired private lateinit var localeResolver: TenantLocaleResolver

    @Autowired private lateinit var releaseRenderSource: app.epistola.suite.generation.release.ReleaseRenderSource

    @Autowired private lateinit var draftRenderer: app.epistola.suite.generation.DraftDocumentRenderer

    private val objectMapper = ObjectMapper()

    private val data: ObjectNode = objectMapper.readValue(SuppliedRichText.DATA, ObjectNode::class.java)

    private val realExecutor by lazy {
        DocumentGenerationExecutor(
            jdbi, generationService, mediator, objectMapper, schemaValidator, contentStore,
            meterRegistry, localeResolver, releaseRenderSource, draftRenderer,
            retentionDays = 7, maxDocumentSizeMb = 50,
        )
    }

    private fun assertPrintedAsTyped(pdfText: String) {
        assertThat(pdfText)
            .describedAs("the supplied text, rendered")
            .doesNotContain(SuppliedRichText.SECRET)
            .contains(SuppliedRichText.EXPECTED)
    }

    @Test
    fun `a preview of the draft prints supplied rich text as typed`() = scenario {
        given {
            val tenant = tenant("Test Tenant")
            val template = template(tenant.id, "Supplied")
            val compositeTemplateId = TemplateId(template.id, CatalogId.default(TenantId(tenant.id)))
            val variant = variant(compositeTemplateId, "Default")
            val version = version(VariantId(variant.id, compositeTemplateId), SuppliedRichText.template())
            DocumentSetup(tenant, template, variant, version)
        }.whenever { setup ->
            query(
                PreviewVariant(
                    catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                    templateId = setup.template.id,
                    variantId = setup.variant.id,
                    data = data,
                    catalogVersion = null,
                ),
            )
        }.then { _, pdf ->
            assertPrintedAsTyped(PdfText.of(pdf))
        }
    }

    @Test
    fun `a preview of a release prints supplied rich text as typed`() = scenario {
        given {
            val tenant = tenant("Test Tenant")
            val template = template(tenant.id, "Supplied")
            val compositeTemplateId = TemplateId(template.id, CatalogId.default(TenantId(tenant.id)))
            val variant = variant(compositeTemplateId, "Default")
            val version = released(VariantId(variant.id, compositeTemplateId), SuppliedRichText.template())
            DocumentSetup(tenant, template, variant, version)
        }.whenever { setup ->
            query(
                PreviewDocument(
                    catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                    templateId = setup.template.id,
                    variantId = setup.variant.id,
                    data = data,
                    catalogVersion = null,
                ),
            )
        }.then { _, pdf ->
            assertPrintedAsTyped(PdfText.of(pdf))
        }
    }

    @Test
    fun `a generated document prints supplied rich text as typed`() = scenario {
        given {
            val tenant = tenant("Test Tenant")
            val template = template(tenant.id, "Supplied")
            val compositeTemplateId = TemplateId(template.id, CatalogId.default(TenantId(tenant.id)))
            val variant = variant(compositeTemplateId, "Default")
            val version = released(VariantId(variant.id, compositeTemplateId), SuppliedRichText.template())
            DocumentSetup(tenant, template, variant, version)
        }.whenever { setup ->
            execute(
                GenerateDocument(
                    catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                    templateId = setup.template.id,
                    variantId = setup.variant.id,
                    environmentId = null,
                    data = data,
                    filename = "supplied.pdf",
                ),
            )
        }.then { setup, request ->
            // Integration tests wire a fake executor that never renders, so run the production one.
            realExecutor.execute(request)

            val job = mediator.query(GetGenerationJob(setup.tenant.id, request.id))!!
            assertThat(job.request.status).describedAs(job.request.errorMessage).isEqualTo(RequestStatus.COMPLETED)
            val document = mediator.query(GetDocument(setup.tenant.id, job.items.single().documentKey!!))!!
            val stored = contentStore.get(ContentKey.document(setup.tenant.id, document.id))!!
            assertPrintedAsTyped(PdfText.of(stored.content.readAllBytes()))
        }
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.generation.collect.domain.GenerationResultRow
import app.epistola.suite.generation.collect.domain.Partition
import app.epistola.suite.generation.collect.queries.FetchGenerationResults
import app.epistola.suite.tenants.commands.DeleteTenant
import app.epistola.suite.testing.DocumentSetup
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.ThenScope
import app.epistola.suite.testing.default
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * The caller's `context` on a result line while releases are mixed: a node of 2.2.2 or earlier renders
 * jobs next to upgraded nodes during a rolling upgrade, and emits a line without the context its
 * request has. Collect then takes it from the request, and only then.
 */
@Timeout(60)
class ContextOfMixedReleasesIT : IntegrationTestBase() {

    @Autowired
    private lateinit var jdbi: Jdbi

    @Test
    fun `a line emitted by a node that does not know the context still carries the request's`() = withRendered(mapOf("caseId" to "Z-1")) { request ->
        // Raw UPDATE on purpose: no command of this release leaves the line an earlier release's node writes.
        update("UPDATE generation_results SET context = NULL WHERE request_id = :id", request)

        assertThat(collected(request).context).isEqualTo(mapOf("caseId" to "Z-1"))
    }

    @Test
    fun `a line emitted by this release is complete, so its request is not read`() = withRendered(context = null) { request ->
        assertThat(collected(request).context).isNull()

        // Raw UPDATE on purpose: a request's context never changes, so this shows whether collect looks at it.
        update("UPDATE document_generation_requests SET context = '{\"caseId\": \"Z-2\"}' WHERE id = :id", request)

        assertThat(collected(request).context).isNull()
    }

    @Test
    fun `a deleted tenant's line has no context, whichever release emitted it`() = withRendered(mapOf("caseId" to "Z-3")) { request ->
        assertThat(collected(request).context).isEqualTo(mapOf("caseId" to "Z-3"))

        execute(DeleteTenant(request.tenantKey))

        assertThat(collected(request).context).isNull()
    }

    private fun withRendered(context: Map<String, String>?, block: ThenScope.(DocumentGenerationRequest) -> Unit) = scenario {
        given {
            val tenant = tenant("Mixed Releases")
            val template = template(tenant.id, "Letter")
            val templateId = TemplateId(template.id, CatalogId.default(TenantId(tenant.id)))
            val variant = variant(templateId, "Default")
            DocumentSetup(tenant, template, variant, released(VariantId(variant.id, templateId), TestTemplateBuilder.buildMinimal(name = "Letter")))
        }.whenever { setup ->
            execute(
                GenerateDocument(
                    catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                    templateId = setup.template.id,
                    variantId = setup.variant.id,
                    data = ObjectMapper().createObjectNode(),
                    filename = "letter.pdf",
                    context = context,
                ),
            )
        }.then { setup, request ->
            drainGenerationJobs(setup.tenant.id)
            block(request)
        }
    }

    private fun ThenScope.collected(request: DocumentGenerationRequest): GenerationResultRow = query(
        FetchGenerationResults(
            tenantId = request.tenantKey,
            consumerId = "consumer-${UUID.randomUUID()}",
            partitions = setOf(Partition.partitionFor(request.id.value.toString())),
            limit = 100,
        ),
    ).rows.single { it.requestId == request.id }

    private fun update(sql: String, request: DocumentGenerationRequest) {
        val rows = jdbi.withHandle<Int, Exception> { it.createUpdate(sql).bind("id", request.id.value).execute() }
        assertThat(rows).isEqualTo(1)
    }
}

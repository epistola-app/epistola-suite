// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.demo

import app.epistola.suite.catalog.commands.EnsureSubscribedCatalog
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.documents.queries.PreviewOutcome
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.queries.GetStencilParameters
import app.epistola.suite.templates.contracts.queries.ResolveDataContract
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.testCatalog
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream

/**
 * The demo demonstrates data types (#838): its simple letter's sender and recipient are the
 * catalog's Postal address data type, and the sample letter takes its sender from one of that data
 * type's examples, and the letter's recipient is drawn by a stencil whose parameters are that data
 * type (ADR 0062). Install the bundled catalog, resolve the letter's contract, and preview it.
 */
class DemoDataTypeIntegrationTest : IntegrationTestBase() {
    private val demoCatalog = CatalogKey.of("epistola-demo")

    @Test
    fun `the simple letter's addresses are the postal address data type, its sender one of its examples`() {
        val tenant = createTenant("Demo data types")
        withMediator { EnsureSubscribedCatalog(tenantKey = tenant.id, sourceUrl = "classpath:epistola/catalogs/demo/catalog.json").execute() }
        val catalog = testCatalog(TenantId(tenant.id), demoCatalog)

        val resolved = withMediator { ResolveDataContract(TemplateId(TemplateKey.of("simple-letter"), catalog), catalogVersion = null).query() }!!
        val sender = resolved.contract!!.fields.node.path("properties").path("sender")
        assertThat(sender.path("required").toList().map { it.asString() }).containsExactly("name", "city")
        assertThat(sender.path("properties").path("address").path("title").asString()).isEqualTo("Street and number")

        val data = resolved.dataExamples.single().data
        val taken = data.path("sender")
        assertThat(listOf("name", "address", "city").map { taken.path(it).asString() }).containsExactly("Jane Smith", "123 Main Street", "Amsterdam")

        val pdf = withMediator { (PreviewDocument(catalog = catalog, templateId = TemplateKey.of("simple-letter"), data = data, catalogVersion = null).query() as PreviewOutcome.Rendered).pdf }
        val text = PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { doc ->
            (1..doc.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(doc.getPage(it)) }
        }
        assertThat(text).contains("Jane Smith").contains("Amsterdam").contains("John Doe")
    }

    @Test
    fun `the postal address block takes its parameters from the data type, and draws the letter's recipient`() {
        val tenant = createTenant("Demo stencil parameters")
        withMediator { EnsureSubscribedCatalog(tenantKey = tenant.id, sourceUrl = "classpath:epistola/catalogs/demo/catalog.json").execute() }
        val catalog = testCatalog(TenantId(tenant.id), demoCatalog)

        val parameters = withMediator { GetStencilParameters(StencilId(StencilKey.of("postal-address-block"), catalog), catalogVersion = null).query() }!!
        assertThat(parameters.stored!!.path("\$ref").asString()).isEqualTo("epistola:dataType/postal-address")
        assertThat(parameters.parameters!!.path("properties").propertyNames()).containsExactlyInAnyOrder("name", "address", "city")
        assertThat(parameters.parameters!!.path("required").toList().map { it.asString() }).containsExactly("name", "city")

        val data = withMediator { ResolveDataContract(TemplateId(TemplateKey.of("simple-letter"), catalog), catalogVersion = null).query() }!!.dataExamples.single().data
        val pdf = withMediator { (PreviewDocument(catalog = catalog, templateId = TemplateKey.of("simple-letter"), data = data, catalogVersion = null).query() as PreviewOutcome.Rendered).pdf }
        val text = PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { doc ->
            (1..doc.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(doc.getPage(it)) }
        }
        val recipient = data.path("recipient")
        assertThat(text).contains(recipient.path("name").asString()).contains(recipient.path("address").asString()).contains(recipient.path("city").asString())
    }
}

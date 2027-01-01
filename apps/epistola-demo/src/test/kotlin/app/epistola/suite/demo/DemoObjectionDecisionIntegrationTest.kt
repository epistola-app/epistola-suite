// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.demo

import app.epistola.suite.catalog.commands.EnsureSubscribedCatalog
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.documents.preview.PreviewDataHandling
import app.epistola.suite.documents.queries.AnalyzeTemplateData
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.texts.PlaceholderStatus
import app.epistola.suite.texts.TextSummary
import app.epistola.suite.texts.queries.GetTextOptions
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayInputStream

/**
 * The demo's objection decision demonstrates interactive generation. A caller that sends its data
 * before the decision is written — the example without the motivation and the decision date — lacks
 * exactly those two required fields, so `trigger: incomplete` asks a person for them; and the letter
 * renders what the person fills in. (A catalog's data examples must be valid, so the example itself is
 * complete.) It fails if the contract starts asking for more or less than those two, or if the
 * template stops rendering what the form asks for. Its explanation shows standard texts (ADR 0059):
 * texts that read the objection case, which the field binds to its case, and one that reads nothing,
 * offered by tag and by key; the example's explanation was written from two of them, a blank written
 * over and its values left for Epistola to fill in.
 */
class DemoObjectionDecisionIntegrationTest : IntegrationTestBase() {
    private val demoUrl = "classpath:epistola/catalogs/demo/catalog.json"
    private val demoCatalog = CatalogKey.of("epistola-demo")
    private val template = TemplateKey.of("objection-decision")

    private fun installed(): TenantKey {
        val tenant = createTenant("Demo objection decision")
        withMediator { EnsureSubscribedCatalog(tenantKey = tenant.id, sourceUrl = demoUrl).execute() }
        return tenant.id
    }

    private fun example(tenant: TenantKey, key: String = "default"): ObjectNode = withMediator {
        GetDataContract(TemplateId(template, testCatalog(TenantId(tenant), demoCatalog)), catalogVersion = null).query()
    }!!.dataExamples.single { it.id == key }.data

    private fun textOf(pdf: ByteArray): String = PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { doc ->
        (1..doc.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(doc.getPage(it)) }
    }.replace(Regex("\\s+"), " ")

    @Test
    fun `sent before the decision is written, the data lacks exactly the motivation and the decision date`() {
        val tenant = installed()
        val beforeTheDecision = example(tenant).deepCopy().apply { remove(listOf("motivation", "decisionDate")) }

        val analysis = withMediator { AnalyzeTemplateData(testCatalog(tenant, demoCatalog), template, beforeTheDecision).query() }

        assertThat(analysis.valid).isFalse()
        assertThat(analysis.invalidFields).isEmpty()
        assertThat(analysis.missingFields.filter { it.required }.map { it.path }).containsExactlyInAnyOrder("/motivation", "/decisionDate")
    }

    @Test
    fun `sent before the decision is written, a preview shows the letter with both gaps marked`() {
        val tenant = installed()
        val beforeTheDecision = example(tenant).deepCopy().apply { remove(listOf("motivation", "decisionDate")) }

        val text = textOf(
            withMediator {
                PreviewDocument(testCatalog(tenant, demoCatalog), template, beforeTheDecision, dataHandling = PreviewDataHandling(markMissing = true, markUsed = true), catalogVersion = null).query()
            },
        )

        assertThat(text)
            .contains("Dear Jane Jansen,")
            .contains("missing: motivation")
            .contains("missing: decisionDate")
            .contains("value from data")
    }

    @Test
    fun `completed by a person, the letter renders what they filled in`() {
        val tenant = installed()
        val completed = example(tenant).deepCopy().apply {
            put("motivation", "Measured again, the floor area is 12 square metres smaller.")
            put("decisionDate", "2026-11-20")
        }

        val pdf = withMediator { PreviewDocument(catalog = testCatalog(tenant, demoCatalog), templateId = template, data = completed, catalogVersion = null).query() }
        val text = textOf(pdf)

        assertThat(text)
            .contains("Decision on your objection")
            .contains("Case reference: BZ-2026-0142")
            .contains("Dear Jane Jansen,")
            .contains("your objection is partly upheld.")
            .contains("The assessment used the wrong floor area; The notice arrived after the deadline")
            .contains("12 square metres smaller.")
            // The preview's watermark text can land inside a sentence, so the appeal line is checked in parts.
            .contains("You can appeal against this")
            .contains("within six weeks of")
            .doesNotContain("This decision is final.")
    }

    @Test
    fun `its explanation offers the texts tagged decision or hearing, filled in from the case`() {
        val tenant = installed()
        withMediator { SaveFeatureToggle(tenant, KnownFeatures.STANDARD_TEXTS, enabled = true).execute() }

        val options = withMediator {
            GetTextOptions(testCatalog(tenant, demoCatalog), template, "explanation", data = example(tenant).toMap()).query()
        }

        assertThat(options.texts.map { it.key }).containsExactlyInAnyOrder("objection-upheld", "objection-rejected", "objection-hearing")
        // The field binds the texts' role to its case: every value is found there.
        val upheld = options.texts.single { it.key == "objection-upheld" }
        assertThat(upheld.placeholders.map { Triple(it.id, it.status, it.value) }).containsExactly(
            Triple("reference", PlaceholderStatus.FOUND, "BZ-2026-0142"),
            Triple("applicant-name", PlaceholderStatus.FOUND, "Jane Jansen"),
            Triple("reference-in-capitals", PlaceholderStatus.FOUND, "BZ-2026-0142"),
        )
        assertThat(upheld.summary).isEqualTo(TextSummary(found = 3, missing = 0, blanks = 0))
        assertThat(upheld.content.toString()).contains("type=value, attrs={text=objection-upheld, id=reference, label=Case reference}")
        // Its blank is for the person writing the letter: the data cannot fill it.
        val rejected = options.texts.single { it.key == "objection-rejected" }
        assertThat(rejected.placeholders.filter { it.status == PlaceholderStatus.BLANK }.map { it.id }).containsExactly("checked")
        assertThat(rejected.summary.blanks).isEqualTo(1)
        assertThat(options.texts.single { it.key == "objection-hearing" }.placeholders).isEmpty()
    }

    @Test
    fun `its explanation, written from two standard texts, renders with the case's values`() {
        val tenant = installed()
        withMediator { SaveFeatureToggle(tenant, KnownFeatures.STANDARD_TEXTS, enabled = true).execute() }
        val withText = example(tenant, "standard-text")

        val pdf = withMediator { PreviewDocument(catalog = testCatalog(tenant, demoCatalog), templateId = template, data = withText, catalogVersion = null).query() }
        val text = PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { doc ->
            (1..doc.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(doc.getPage(it)) }
        }.replace(Regex("\\s+"), " ")

        assertThat(text)
            .contains("We received your objection on 2 October 2026.")
            .contains("we keep the assessment of case BZ-2026-0142 as it is.")
            .contains("The floor area was measured again and found correct.")
            .contains("You told your objection to the committee at a hearing.")
    }

    private fun ObjectNode.toMap(): Map<String, Any?> = JsonMapper.builder().build().convertValue(this, object : TypeReference<Map<String, Any?>>() {})
}

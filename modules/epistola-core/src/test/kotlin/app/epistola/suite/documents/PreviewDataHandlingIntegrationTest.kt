// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents

import app.epistola.generation.marking.DataFault
import app.epistola.generation.marking.DataMarking
import app.epistola.generation.pdf.ResolvedTheme
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.documents.preview.PreviewDataHandling
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.generation.GenerationService
import app.epistola.suite.generation.RenderPurpose
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.validation.TemplateDataInvalidException
import app.epistola.suite.testing.DocumentSetup
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.ThenScope
import app.epistola.suite.testing.default
import app.epistola.suite.testing.testCatalog
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRef
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * What `dataHandling` changes about a preview (contract ADR 0013), for a release and for the working
 * copy. How each marking looks is the renderer's (`DataMarkingRenderTest`), what counts as missing or
 * invalid the classification's (`TemplateDataFaultsTest`).
 */
@Timeout(60)
class PreviewDataHandlingIntegrationTest : IntegrationTestBase() {
    @Autowired
    private lateinit var generationService: GenerationService

    private val objectMapper = ObjectMapper()

    private fun json(text: String): ObjectNode = objectMapper.readValue(text, ObjectNode::class.java)

    private fun letter(): TemplateDocument {
        val expressions = listOf("name", "amount").flatMap {
            listOf(mapOf("type" to "text", "text" to "$it is "), mapOf("type" to "expression", "attrs" to mapOf("expression" to it)), mapOf("type" to "text", "text" to ". "))
        }
        val content = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to expressions)))
        return TemplateDocument(
            root = "root",
            nodes = mapOf("root" to Node(id = "root", type = "root", slots = listOf("s")), "text" to Node(id = "text", type = "text", props = mapOf("content" to content))),
            slots = mapOf("s" to Slot(id = "s", nodeId = "root", name = "children", children = listOf("text"))),
            themeRef = ThemeRef.Inherit,
        )
    }

    private fun withLetter(block: ThenScope.(DocumentSetup) -> Unit) = scenario {
        given {
            val tenant = tenant("Data Handling Tenant")
            val template = template(tenant.id, "Letter")
            val templateId = TemplateId(template.id, CatalogId.default(TenantId(tenant.id)))
            val variant = variant(templateId, "Default")
            UpdateDataContract(
                templateId = templateId,
                dataModel = json("""{"type": "object", "properties": {"name": {"type": "string"}, "amount": {"type": "number"}}, "required": ["name", "amount"]}"""),
                dataExamples = listOf(DataExample("example-1", "Example 1", json("""{"name": "Exampleperson", "amount": 1}"""))),
                catalogVersion = null,
            ).let(::execute)
            DocumentSetup(tenant, template, variant, released(VariantId(variant.id, templateId), letter()))
        }.whenever { it }.then { setup, _ -> block(setup) }
    }

    private fun ThenScope.preview(setup: DocumentSetup, workingCopy: Boolean, data: String, handling: PreviewDataHandling = PreviewDataHandling()): String {
        val pdf = query(
            PreviewDocument(
                catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                templateId = setup.template.id,
                variantId = setup.variant.id,
                data = json(data),
                workingCopy = workingCopy,
                dataHandling = handling,
                catalogVersion = null,
            ),
        )
        return PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { doc ->
            (1..doc.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(doc.getPage(it)) }
        }.replace(Regex("\\s+"), " ")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `missing data is marked where it is used, and what was supplied shows`(workingCopy: Boolean) = withLetter { setup ->
        val text = preview(setup, workingCopy, """{"name": "Ada"}""", PreviewDataHandling(markMissing = true))

        assertThat(text).contains("Ada").contains("missing: amount")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `empty data is taken as given, not replaced by the example`(workingCopy: Boolean) = withLetter { setup ->
        val text = preview(setup, workingCopy, "{}", PreviewDataHandling(markMissing = true))

        assertThat(text).contains("missing: name").contains("missing: amount").doesNotContain("Exampleperson")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `invalid data is marked and shown as supplied`(workingCopy: Boolean) = withLetter { setup ->
        val text = preview(setup, workingCopy, """{"name": "Ada", "amount": "plenty"}""", PreviewDataHandling(markInvalid = true))

        assertThat(text).contains("plenty").contains("invalid: amount")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `the kind left at refuse is still refused, naming only that`(workingCopy: Boolean) = withLetter { setup ->
        val both = """{"amount": "plenty"}"""

        val invalid = assertThrows<TemplateDataInvalidException> { preview(setup, workingCopy, both, PreviewDataHandling(markMissing = true)) }.analysis
        assertThat(invalid.missingFields).isEmpty()
        assertThat(invalid.invalidFields.map { it.path }).containsExactly("/amount")

        val missing = assertThrows<TemplateDataInvalidException> { preview(setup, workingCopy, both, PreviewDataHandling(markInvalid = true)) }.analysis
        assertThat(missing.missingFields.map { it.path }).containsExactly("/name")
        assertThat(missing.invalidFields).isEmpty()

        // The contract takes a null for a value not supplied, although the analysis lists it as a wrong one.
        val empty = assertThrows<TemplateDataInvalidException> { preview(setup, workingCopy, """{"name": "Ada", "amount": null}""", PreviewDataHandling(markInvalid = true)) }.analysis
        assertThat(empty.invalidFields.map { it.path }).containsExactly("/amount")

        assertThat(preview(setup, workingCopy, both, PreviewDataHandling(markMissing = true, markInvalid = true))).contains("missing: name").contains("invalid: amount")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `marking used data renders valid data with a legend, and refuses faults`(workingCopy: Boolean) = withLetter { setup ->
        val used = PreviewDataHandling(markUsed = true)

        assertThat(preview(setup, workingCopy, """{"name": "Ada", "amount": 2}""", used)).contains("Ada").contains("value from data")
        assertThrows<TemplateDataInvalidException> { preview(setup, workingCopy, """{"name": "Ada"}""", used) }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `without handling, nothing is marked and faults are refused as ever`(workingCopy: Boolean) = withLetter { setup ->
        assertThat(preview(setup, workingCopy, """{"name": "Ada", "amount": 2}""")).contains("Ada").doesNotContain("value from data")
        val refused = assertThrows<IllegalArgumentException> { preview(setup, workingCopy, """{"name": "Ada"}""") }
        assertThat(refused).hasMessageContaining("Data validation failed").hasMessageContaining("amount")
    }

    @Test
    fun `a release still previews its example when no data is sent and missing data is refused`() = withLetter { setup ->
        assertThat(preview(setup, workingCopy = false, "{}", PreviewDataHandling(markUsed = true))).contains("Exampleperson")
    }

    @Test
    fun `a render that is not a preview refuses to mark, whatever its data`() {
        for (marking in listOf(DataMarking(), DataMarking(markUsage = true), DataMarking(listOf(DataFault("/name", DataFault.Kind.MISSING))))) {
            val output = ByteArrayOutputStream()
            assertThrows<IllegalArgumentException> { generationService.renderPdf(letter(), emptyMap(), output, ResolvedTheme(), dataMarking = marking) }
            assertThat(output.size()).isZero()
        }
        val output = ByteArrayOutputStream()
        generationService.renderPdf(letter(), emptyMap(), output, ResolvedTheme(), purpose = RenderPurpose.PREVIEW, dataMarking = DataMarking())
        assertThat(output.size()).isPositive()
    }
}

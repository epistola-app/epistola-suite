// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.documents.batch.DocumentGenerationExecutor
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.documents.model.RequestStatus
import app.epistola.suite.documents.queries.GetGenerationJob
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.documents.queries.PreviewVariant
import app.epistola.suite.generation.DraftDocumentRenderer
import app.epistola.suite.generation.GenerationService
import app.epistola.suite.generation.release.ReleaseRenderSource
import app.epistola.suite.i18n.TenantLocaleResolver
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.storage.DocumentContentStore
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.default
import app.epistola.suite.testing.releaseNext
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRef
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import io.micrometer.core.instrument.MeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayInputStream

/**
 * Rich text supplied as data has its placeholders filled in by their paths into the data (ADR 0059),
 * written by the contract's types, from a draft and from a release alike, through a data type too. A
 * placeholder naming no field the rich text can use is refused before anything renders; a value its
 * field requires that is missing, and a blank, are marked in a preview and refuse a document.
 */
class RichTextFieldsRenderTest : IntegrationTestBase() {
    private val json = ObjectMapper()

    @Autowired private lateinit var jdbi: Jdbi

    @Autowired private lateinit var contentStore: DocumentContentStore

    @Autowired private lateinit var meterRegistry: MeterRegistry

    @Autowired private lateinit var generationService: GenerationService

    @Autowired private lateinit var schemaValidator: JsonSchemaValidator

    @Autowired private lateinit var localeResolver: TenantLocaleResolver

    @Autowired private lateinit var releaseRenderSource: ReleaseRenderSource

    @Autowired private lateinit var draftRenderer: DraftDocumentRenderer

    // Integration tests wire a fake executor that never renders, so run the production one.
    private val realExecutor by lazy {
        DocumentGenerationExecutor(
            jdbi, generationService, mediator, json, schemaValidator, contentStore,
            meterRegistry, localeResolver, releaseRenderSource, draftRenderer,
            retentionDays = 7, maxDocumentSizeMb = 50,
        )
    }

    /** Runs [block] with the mediator; a test returns nothing. */
    private fun test(block: () -> Unit) = withMediator(block)

    /** The applicant is a `person`, a data type: its fields are seen only through it. */
    private val contract = json.readTree(
        """
        {
          "type": "object",
          "properties": {
            "applicant": { "${"$"}ref": "epistola:dataType/person" },
            "letter": {
              "type": "object",
              "properties": { "body": { "${"$"}ref": "https://epistola.app/schemas/richtext-block-v2.json" } }
            }
          }
        }
        """.trimIndent(),
    ) as ObjectNode

    private val person = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "name" to mapOf("type" to "string", "title" to "Name"),
            "birthDate" to mapOf("type" to "string", "format" to "date"),
        ),
        "required" to listOf("name"),
    )

    private fun data(path: String, name: String? = "Jane Jansen", blank: Boolean = false): ObjectNode {
        // Without a name the applicant is left out: the contract requires a name only of an applicant.
        val applicant = if (name == null) "" else """"applicant": { "name": "$name", "birthDate": "1980-03-04" },"""
        val reason = if (blank) """, { "type": "field", "attrs": { "label": "Reason" } }""" else ""
        return json.readTree(
            """
            { $applicant
              "letter": { "body": { "type": "doc", "content": [ { "type": "paragraph", "content": [
                { "type": "text", "text": "Dear " }, { "type": "field", "attrs": { "path": "$path", "value": "not printed" } },
                { "type": "text", "text": ", born " }, { "type": "field", "attrs": { "path": "applicant.birthDate" } }$reason ] } ] } } }
            """.trimIndent(),
        ) as ObjectNode
    }

    /** A template printing `letter.body`, with the contract above and one example. */
    private fun letter(): VariantId {
        val tenant = createTenant("Rich text placeholders")
        val catalog = CatalogId.default(TenantId(tenant.id))
        val templateId = TemplateId(TestIdHelpers.nextTemplateId(), catalog)
        CreateDataType(DataTypeId(DataTypeKey.of("person"), catalog), "Person", schema = person, catalogVersion = null).execute()
        CreateDocumentTemplate(id = templateId, name = "Letter", catalogVersion = null).execute()
        UpdateDataContract(templateId, dataModel = contract, dataExamples = listOf(DataExample("e1", "Jane", data("applicant.name"))), catalogVersion = null).execute()
        val variantId = VariantId(VariantKey.INITIAL, templateId)
        val body = Node(id = "body", type = "richTextVariable", props = mapOf("binding" to "letter.body"))
        val root = Node(id = "root", type = "root", slots = listOf("root/children"))
        UpdateVariantContent(
            variantId = variantId,
            templateModel = TemplateDocument(
                modelVersion = 1,
                root = "root",
                nodes = mapOf("root" to root, "body" to body),
                slots = mapOf("root/children" to Slot(id = "root/children", nodeId = "root", name = "children", children = listOf("body"))),
                themeRef = ThemeRef.Inherit,
            ),
            catalogVersion = null,
        ).execute()
        return variantId
    }

    private fun draftPreview(variantId: VariantId, data: ObjectNode) = PreviewVariant(
        catalog = variantId.templateId.catalogId,
        templateId = variantId.templateId.key,
        variantId = variantId.key,
        data = data,
        catalogVersion = null,
    ).query()

    private fun text(pdf: ByteArray) = PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { document ->
        (1..document.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(document.getPage(it)) }
    }

    @Test
    fun `a draft preview fills a placeholder in with the value at its path, written by its type`() = test {
        val variantId = letter()

        assertThat(text(draftPreview(variantId, data("applicant.name")))).contains("Dear Jane Jansen, born 4 March 1980").doesNotContain("not printed")
    }

    @Test
    fun `a release fills a placeholder in the same way`() = test {
        val variantId = letter()
        val version = mediator.releaseNext(variantId.templateId.catalogId)

        val pdf = PreviewDocument(variantId.templateId.catalogId, variantId.templateId.key, data("applicant.name"), releaseVersion = version, catalogVersion = null).query()

        assertThat(text(pdf)).contains("Dear Jane Jansen, born 4 March 1980")
    }

    @Test
    fun `a placeholder naming no field of the contract is refused`() = test {
        val variantId = letter()

        assertThatThrownBy { draftPreview(variantId, data("applicant.salary")) }
            .hasMessageContaining("'applicant.salary' is not a field of this data contract")
            .hasMessageContaining("letter.body")
    }

    @Test
    fun `a preview marks a missing required value and a blank, a document is refused for them`() = test {
        val variantId = letter()
        mediator.releaseNext(variantId.templateId.catalogId)

        assertThat(text(draftPreview(variantId, data("applicant.name", name = null, blank = true)))).contains("Dear [Name], born [Reason]")

        fun generate(data: ObjectNode) = GenerateDocument(
            catalog = variantId.templateId.catalogId,
            templateId = variantId.templateId.key,
            variantId = variantId.key,
            data = data,
            filename = null,
        ).execute().also { realExecutor.execute(it) }.let { GetGenerationJob(it.tenantKey, it.id).query()!!.request }

        val blank = generate(data("applicant.name", blank = true))
        assertThat(blank.status).isEqualTo(RequestStatus.FAILED)
        assertThat(blank.errorMessage).contains("a blank is left (Reason)")
        assertThat(generate(data("applicant.name")).status).`as`("filled in, it is generated").isEqualTo(RequestStatus.COMPLETED)
    }
}

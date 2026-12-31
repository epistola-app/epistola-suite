// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.documents.commands.BatchGenerationItem
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.documents.commands.GenerateDocumentBatch
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.queries.PreviewVariant
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRef
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayInputStream

/**
 * A letter's standard-text values are filled in when it is sent in (ADR 0059, rule 4): each `value`
 * node is replaced by what its placeholder reads from the letter's data, through the field's binding
 * of the text's role, at the text the release pins. A letter is refused for a blank left, a value it
 * must have that the data does not give, and a value the release cannot fill in; the texts it says it
 * used are kept with the request.
 */
class StandardTextsGenerationTest : StandardTextsTestBase() {
    @Autowired
    private lateinit var jdbi: Jdbi

    @Autowired
    private lateinit var standardTexts: StandardTexts

    private val appeal = mapOf("applicant" to mapOf("name" to "Jane"), "decisionDate" to "2026-10-02")

    private fun letter(note: Map<String, Any?>, appeal: Map<String, Any?> = this.appeal): ObjectNode = json.valueToTree(mapOf("case" to mapOf("applicant" to mapOf("name" to "Root")), "decisions" to listOf(mapOf("appeal" to appeal, "note" to note))))

    private fun generate(tenant: TenantKey, data: ObjectNode): DocumentGenerationRequest = withMediator {
        GenerateDocument(catalog = testCatalog(tenant, letters), templateId = template, variantId = dutch, data = data, filename = null).execute()
    }

    private fun note(request: DocumentGenerationRequest): Any? = json.convertValue(request.data.get("decisions").get(0).get("note"), Map::class.java)

    private fun usesOf(request: DocumentGenerationRequest): String? = jdbi.withHandle<String?, Exception> {
        // Read back, not seeded: no query exposes what a request used yet.
        it.createQuery("SELECT standard_texts::text FROM document_generation_requests WHERE id = :id").bind("id", request.id).mapTo(String::class.java).one()
    }

    private fun used(vararg texts: Pair<String?, String>) = mapOf(
        "texts" to texts.map { (catalog, text) ->
            buildMap {
                catalog?.let { put("catalog", it) }
                put("text", text)
            }
        },
    )

    @Test
    fun `business objects typed value or blank are preserved with the feature on and off`() {
        for (toggle in listOf(true, false)) {
            val tenant = released("texts-business-$toggle", toggle = toggle)
            val data = letter(doc(paragraph(words("Own words"))))
            data.set("location", json.readTree("""{"type":"value","name":"North meadow"}"""))
            data.set("form", json.readTree("""{"type":"blank","label":"Left empty"}"""))
            val request = generate(tenant, data)
            assertThat(request.data).isEqualTo(data)
            assertThat(usesOf(request)).isNull()
        }
    }

    @Test
    fun `values are filled in from the letter's data through the field's binding, marks kept, and the texts used recorded`() {
        val tenant = released("texts-generate")
        val bold = listOf(mapOf("type" to "bold"))
        val note = doc(
            paragraph(words("Bezwaar van "), value("upheld", "name", "Naam") + ("marks" to bold), words(", "), value("upheld", "when", "Besluitdatum"), words(".")),
            paragraph(words("Wij hoorden "), value("upheld", "name", "Naam"), words(" gisteren.")),
        ) + ("attrs" to used(null to "upheld", "shared" to "shared-note"))

        val request = generate(tenant, letter(note))

        assertThat(note(request)).isEqualTo(
            doc(
                paragraph(words("Bezwaar van "), words("Jane") + ("marks" to bold), words(", "), words("2 oktober 2026"), words(".")),
                paragraph(words("Wij hoorden "), words("Jane"), words(" gisteren.")),
            ) + ("attrs" to used(null to "upheld", "shared" to "shared-note")),
        )
        assertThat(json.readTree(usesOf(request))).isEqualTo(
            json.valueToTree(
                listOf(
                    mapOf("field" to "decisions[0].note", "catalog" to null, "text" to "upheld"),
                    mapOf("field" to "decisions[0].note", "catalog" to "shared", "text" to "shared-note"),
                ),
            ),
        )
    }

    @Test
    fun `a value reads the contract's default where the data leaves it out, as the document will`() {
        val tenant = released("texts-generate-default", offer = DECISIONS_ON_THE_CASE, office = "Den Haag")

        val request = generate(tenant, letter(doc(paragraph(value("local", "office", "Kantoor")))))

        assertThat(note(request)).isEqualTo(doc(paragraph(words("Den Haag"))))
        assertThat(request.data.get("case").has("office")).`as`("the data stays the caller's").isFalse()
    }

    @Test
    fun `an optional value the data does not give prints nothing`() {
        val tenant = released("texts-generate-optional")

        val request = generate(tenant, letter(doc(paragraph(value("upheld", "name", "Naam"), words(","), value("upheld", "when", "Besluitdatum"))), appeal = mapOf("applicant" to mapOf("name" to "Joe"))))

        assertThat(note(request)).isEqualTo(doc(paragraph(words("Joe"), words(","))))
    }

    @Test
    fun `data without a standard text is accepted as it is, and records nothing`() {
        val tenant = released("texts-generate-plain")
        val data = letter(doc(paragraph(words("Alleen eigen woorden."))))

        val request = generate(tenant, data)

        assertThat(request.data).isEqualTo(data)
        assertThat(usesOf(request)).isNull()
    }

    @Test
    fun `a letter is refused for a value it must have, and for a blank left`() {
        val tenant = released("texts-generate-incomplete")

        val noName = assertThrows<ValidationException> { generate(tenant, letter(doc(paragraph(value("upheld", "name", "Naam"))), appeal = mapOf("decisionDate" to "2026-10-02"))) }
        assertThat(noName.code).isEqualTo(ValidationCode.TEXT_VALUE_MISSING)
        assertThat(noName.field).isEqualTo("decisions[0].note")
        assertThat(noName.message).contains("'upheld'").contains("'Naam'")

        val blankLeft = assertThrows<ValidationException> { generate(tenant, letter(doc(paragraph(words("Reden: "), blank("Reden"))))) }
        assertThat(blankLeft.code).isEqualTo(ValidationCode.TEXT_BLANK_UNFILLED)
        assertThat(blankLeft.message).contains("blank 'Reden'")
    }

    @Test
    fun `a letter is refused for a value the release cannot fill in`() {
        val tenant = released("texts-generate-unknown")

        fun refused(node: Map<String, Any?>): ValidationException = assertThrows<ValidationException> { generate(tenant, letter(doc(paragraph(node)))) }.also { assertThat(it.code).isEqualTo(ValidationCode.TEXT_VALUE_UNKNOWN) }

        assertThat(refused(value("missing", "name", "Naam")).message).contains("no such text")
        assertThat(refused(value("upheld", "nope", "Nope")).message).contains("no placeholder 'nope'")
        assertThat(refused(value("reasoned", "reason", "Reden")).message).contains("a blank of the text")
        assertThat(refused(value("unbound", "party", "Partij")).message).contains("does not bind the text's role 'party'")
        assertThat(refused(value("shared-note", "x", "X", catalog = "undeclared")).message).contains("no such text")

        val inRemark: ObjectNode = json.valueToTree(mapOf("remark" to doc(paragraph(value("upheld", "name", "Naam"))), "decisions" to emptyList<Any>()))
        assertThat(assertThrows<ValidationException> { generate(tenant, inRemark) }.code).`as`("a field without an offer binds nothing").isEqualTo(ValidationCode.TEXT_VALUE_UNKNOWN)
    }

    @Test
    fun `a letter with a value is refused while the feature is off`() {
        val tenant = released("texts-generate-off", toggle = false)

        val refused = assertThrows<ValidationException> { generate(tenant, letter(doc(paragraph(value("upheld", "name", "Naam"))))) }

        assertThat(refused.code).isEqualTo(ValidationCode.STANDARD_TEXTS_UNAVAILABLE)
    }

    @Test
    fun `a preview prints each value and blank as its label while the feature is off, and says why`() {
        val tenant = released("texts-preview-off", toggle = false)
        val data: ObjectNode = json.valueToTree(mapOf("remark" to doc(paragraph(words("Besluit "), value("upheld", "name", "Naam"), words(" "), blank("Reden")))))

        val filled = withMediator { standardTexts.fill(TemplateId(template, testCatalog(tenant, letters)), dutch, CatalogReleaseRef(testCatalog(tenant, letters), DraftRef.Next), data) }
        assertThat(filled.data.path("remark").toString()).doesNotContain("\"value\"").doesNotContain("\"blank\"").contains("[Naam]").contains("[Reden]")
        assertThat(filled.problems.map { it.code }).containsExactly(ValidationCode.STANDARD_TEXTS_UNAVAILABLE)

        val pdf = withMediator { PreviewVariant(testCatalog(tenant, letters), template, dutch, data, templateModel = showing("remark"), catalogVersion = null).query() }
        val text = PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { document ->
            (1..document.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(document.getPage(it)) }
        }
        assertThat(text).contains("Besluit [Naam] [Reden]")
    }

    /** A template that shows only the rich text at [binding]. */
    private fun showing(binding: String) = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf(
            "root" to Node(id = "root", type = "root", slots = listOf("children")),
            "shown" to Node(id = "shown", type = "richTextVariable", slots = emptyList(), props = mapOf("binding" to binding)),
        ),
        slots = mapOf("children" to Slot(id = "children", nodeId = "root", name = "children", children = listOf("shown"))),
        themeRef = ThemeRef.Inherit,
    )

    @Test
    fun `a batch fills each item, and refuses naming the item`() {
        val tenant = released("texts-generate-batch")
        fun item(note: Map<String, Any?>, file: String) = BatchGenerationItem(catalog = testCatalog(tenant, letters), templateId = template, variantId = dutch, data = letter(note), filename = file)

        val refused = assertThrows<ValidationException> {
            withMediator { GenerateDocumentBatch(tenant, listOf(item(doc(paragraph(value("upheld", "name", "Naam"))), "a.pdf"), item(doc(paragraph(blank("Reden"))), "b.pdf"))).execute() }
        }
        assertThat(refused.field).startsWith("items[1].data")

        withMediator { GenerateDocumentBatch(tenant, listOf(item(doc(paragraph(value("upheld", "name", "Naam"))), "a.pdf"))).execute() }
        val stored = jdbi.withHandle<String, Exception> {
            it.createQuery("SELECT data -> 'decisions' -> 0 -> 'note' ->> 'content' FROM document_generation_requests WHERE tenant_key = :t AND batch_id IS NOT NULL").bind("t", tenant).mapTo(String::class.java).one()
        }
        assertThat(json.readTree(stored)).isEqualTo(json.valueToTree(listOf(paragraph(words("Jane")))))
    }
}

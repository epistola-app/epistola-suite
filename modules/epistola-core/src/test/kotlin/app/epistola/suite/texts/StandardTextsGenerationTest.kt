// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.documents.commands.BatchGenerationItem
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.documents.commands.GenerateDocumentBatch
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.mediator.execute
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.node.ObjectNode

/**
 * A letter's standard texts are filled in when it is sent in (ADR 0059, rule 5): each block is
 * replaced by its text, a person's version has its marks filled again from the text's definitions,
 * the letter is refused when something it must have is missing or a block names what the field does
 * not offer, and which texts it used is kept with the request.
 */
class StandardTextsGenerationTest : StandardTextsTestBase() {
    @Autowired
    private lateinit var jdbi: Jdbi

    private val case = mapOf("applicant" to mapOf("name" to "Jane"), "decisionDate" to "2026-10-02")

    private fun standardText(attrs: Map<String, Any?>, content: List<Any?>? = null): Map<String, Any?> = buildMap {
        put("type", "standardText")
        put("attrs", attrs)
        content?.let { put("content", it) }
    }

    private fun letter(note: Map<String, Any?>, case: Map<String, Any?> = this.case): ObjectNode = json.valueToTree(mapOf("case" to case, "decisions" to listOf(mapOf("note" to note))))

    private fun generate(tenant: TenantKey, data: ObjectNode): DocumentGenerationRequest = withMediator {
        GenerateDocument(catalog = testCatalog(tenant, letters), templateId = template, variantId = dutch, data = data, filename = null).execute()
    }

    private fun note(request: DocumentGenerationRequest): Any? = json.convertValue(request.data.get("decisions").get(0).get("note"), Map::class.java)

    private fun usesOf(request: DocumentGenerationRequest): String? = jdbi.withHandle<String?, Exception> {
        // Read back, not seeded: no query exposes what a request used yet.
        it.createQuery("SELECT standard_texts::text FROM document_generation_requests WHERE id = :id").bind("id", request.id).mapTo(String::class.java).one()
    }

    @Test
    fun `business objects named field are preserved with the feature on and off`() {
        for (toggle in listOf(true, false)) {
            val tenant = released("texts-business-$toggle", toggle = toggle)
            val data = letter(doc(paragraph(words("Own words"))))
            data.set("location", json.readTree("""{"type":"field","name":"North meadow"}"""))
            val request = generate(tenant, data)
            assertThat(request.data).isEqualTo(data)
            assertThat(usesOf(request)).isNull()
        }
    }

    @Test
    fun `a text used as it is, and a person's version, are filled in from the letter's data and recorded`() {
        val tenant = released("texts-generate")
        val edited = listOf(paragraph(words("Wij hoorden "), mapOf("type" to "field", "attrs" to mapOf("id" to "name", "label" to "stale", "value" to "stale")), words(" gisteren.")))
        val data = letter(doc(standardText(mapOf("text" to "upheld", "about" to "case")), paragraph(words("Eigen woorden.")), standardText(mapOf("text" to "upheld", "about" to "case"), edited), standardText(mapOf("text" to "shared-note", "catalog" to "shared"))))

        val request = generate(tenant, data)

        assertThat(note(request)).isEqualTo(
            doc(
                paragraph(words("Bezwaar van "), words("Jane"), words(", "), words("2 oktober 2026"), words(".")),
                paragraph(words("Eigen woorden.")),
                paragraph(words("Wij hoorden "), words("Jane"), words(" gisteren.")),
                paragraph(words("Gedeeld")),
            ),
        )
        assertThat(json.readTree(usesOf(request))).isEqualTo(
            json.valueToTree(
                listOf(
                    mapOf("field" to "decisions[0].note", "block" to 0, "catalog" to null, "text" to "upheld", "about" to "case", "edited" to false),
                    mapOf("field" to "decisions[0].note", "block" to 2, "catalog" to null, "text" to "upheld", "about" to "case", "edited" to true),
                    mapOf("field" to "decisions[0].note", "block" to 3, "catalog" to "shared", "text" to "shared-note", "about" to null, "edited" to false),
                ),
            ),
        )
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
    fun `a letter is refused for a value it must have, a blank left, and a mark its text lacks`() {
        val tenant = released("texts-generate-incomplete")

        val noName = assertThrows<ValidationException> { generate(tenant, letter(doc(standardText(mapOf("text" to "upheld", "about" to "case"))), case = mapOf("decisionDate" to "2026-10-02"))) }
        assertThat(noName.code).isEqualTo(ValidationCode.STANDARD_TEXT_INCOMPLETE)
        assertThat(noName.message).contains("'upheld'").contains("'Naam'")

        val blankLeft = assertThrows<ValidationException> { generate(tenant, letter(doc(standardText(mapOf("text" to "reasoned", "about" to "case"))))) }
        assertThat(blankLeft.code).isEqualTo(ValidationCode.STANDARD_TEXT_INCOMPLETE)
        assertThat(blankLeft.message).contains("blank 'Reden'")

        val unknown = listOf(paragraph(mapOf("type" to "field", "attrs" to mapOf("id" to "nope"))))
        val unknownMark = assertThrows<ValidationException> { generate(tenant, letter(doc(standardText(mapOf("text" to "upheld", "about" to "case"), unknown)))) }
        assertThat(unknownMark.message).contains("no placeholder 'nope'")
    }

    @Test
    fun `a letter is refused for a text the field does not offer, an unsaid field, and a mark outside a text`() {
        val tenant = released("texts-generate-invalid")

        fun refused(note: Map<String, Any?>): ValidationException = assertThrows<ValidationException> { generate(tenant, letter(note)) }.also { assertThat(it.code).isEqualTo(ValidationCode.STANDARD_TEXT_INVALID) }

        assertThat(refused(doc(standardText(mapOf("text" to "other")))).message).contains("does not offer")
        assertThat(refused(doc(standardText(mapOf("text" to "missing")))).message).contains("no standard text 'missing'")
        assertThat(refused(doc(standardText(mapOf("text" to "upheld")))).message).`as`("two fields are of its data type").contains("'about'")
        assertThat(refused(doc(paragraph(mapOf("type" to "field", "attrs" to mapOf("id" to "name"))))).message).contains("only allowed inside a standard text")

        val inRemark: ObjectNode = json.valueToTree(mapOf("case" to case, "remark" to doc(standardText(mapOf("text" to "plain")))))
        assertThat(assertThrows<ValidationException> { generate(tenant, inRemark) }.message).contains("offers no standard texts")
    }

    @Test
    fun `a letter naming a catalog no source names, or a text no source selects, is refused`() {
        val tenant = released("texts-generate-sources", offer = """{ "sources": [{ "texts": ["plain"] }, { "catalog": "shared", "tags": ["decision"] }] }""")

        assertThat(generate(tenant, letter(doc(standardText(mapOf("text" to "plain")), standardText(mapOf("text" to "shared-note", "catalog" to "shared")))))).isNotNull
        val notListed = assertThrows<ValidationException> { generate(tenant, letter(doc(standardText(mapOf("text" to "upheld", "about" to "case"))))) }
        assertThat(notListed.message).contains("does not offer the standard text 'upheld'")

        val sharedOnly = released("texts-generate-shared-only", offer = """{ "sources": [{ "catalog": "shared" }] }""")
        val own = assertThrows<ValidationException> { generate(sharedOnly, letter(doc(standardText(mapOf("text" to "plain"))))) }
        assertThat(own.code).isEqualTo(ValidationCode.STANDARD_TEXT_INVALID)
        assertThat(own.message).contains("takes no texts from the template's own catalog")
    }

    @Test
    fun `a batch fills each item, and refuses naming the item`() {
        val tenant = released("texts-generate-batch")
        fun item(note: Map<String, Any?>, file: String) = BatchGenerationItem(catalog = testCatalog(tenant, letters), templateId = template, variantId = dutch, data = letter(note), filename = file)

        val refused = assertThrows<ValidationException> {
            withMediator { GenerateDocumentBatch(tenant, listOf(item(doc(standardText(mapOf("text" to "plain"))), "a.pdf"), item(doc(standardText(mapOf("text" to "reasoned", "about" to "case"))), "b.pdf"))).execute() }
        }
        assertThat(refused.field).startsWith("items[1].data")

        withMediator { GenerateDocumentBatch(tenant, listOf(item(doc(standardText(mapOf("text" to "plain"))), "a.pdf"))).execute() }
        val stored = jdbi.withHandle<String, Exception> {
            it.createQuery("SELECT data -> 'decisions' -> 0 -> 'note' ->> 'content' FROM document_generation_requests WHERE tenant_key = :t AND batch_id IS NOT NULL").bind("t", tenant).mapTo(String::class.java).one()
        }
        assertThat(json.readTree(stored)).isEqualTo(json.valueToTree(listOf(paragraph(words("Zonder gegevens, Nederland")))))
    }
}

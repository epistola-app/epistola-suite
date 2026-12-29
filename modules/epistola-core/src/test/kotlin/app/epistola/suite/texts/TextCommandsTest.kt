// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextFields
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeclaredCatalogDependency
import app.epistola.suite.catalog.commands.ExportCatalogZip
import app.epistola.suite.catalog.commands.ImportCatalogZip
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.commands.UpdateCatalogDependencies
import app.epistola.suite.catalog.queries.ListCatalogDependencies
import app.epistola.suite.catalog.releases.ReleaseChannel
import app.epistola.suite.catalog.releases.ReleaseProvenance
import app.epistola.suite.common.PageRequest
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.declares
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.texts.commands.CreateText
import app.epistola.suite.texts.commands.DeleteText
import app.epistola.suite.texts.commands.UpdateText
import app.epistola.suite.texts.queries.GetText
import app.epistola.suite.texts.queries.ListTexts
import app.epistola.suite.texts.queries.ListTextsPage
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/** Saving, releasing, deleting and moving standard texts (ADR 0059), checked as the contract checks them. */
class TextCommandsTest : IntegrationTestBase() {
    private val letters = CatalogKey.of("letters")
    private val shared = CatalogKey.of("shared")
    private val json = ObjectMapper()

    private fun tenant(name: String): TenantKey {
        val tenant = createTenant(name).id
        withMediator {
            CreateCatalog(tenant, letters, "Letters").execute()
            CreateDataType(DataTypeId(DataTypeKey.of("case"), testCatalog(tenant, letters)), "Case", schema = case(), catalogVersion = null).execute()
        }
        return tenant
    }

    /** A case: an applicant with a name, a decision date, a reference, and a list of earlier decisions. */
    private fun case(vararg leftOut: String): Map<String, Any?> = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "applicant" to mapOf("type" to "object", "properties" to mapOf("name" to mapOf("type" to "string", "title" to "Name"))),
            "decisionDate" to mapOf("type" to "string", "format" to "date"),
            "reference" to mapOf("type" to "string"),
            "earlier" to mapOf("type" to "array", "items" to mapOf("type" to "object", "properties" to mapOf("date" to mapOf("type" to "string")))),
        ).filterKeys { it !in leftOut },
    )

    private fun id(tenant: TenantKey, key: String) = TextId(TextKey.of(key), testCatalog(tenant, letters))

    /** A paragraph of [words], with a value placeholder for each of [paths] after it, its id `p1`, `p2`, …. */
    private fun content(words: String, vararg paths: String): Map<String, Any?> = paragraphOf(
        listOf(mapOf("type" to "text", "text" to words)) + paths.mapIndexed { index, path -> mapOf("type" to "field", "attrs" to mapOf("id" to "p${index + 1}", "expression" to path, "label" to path)) },
    )

    private fun paragraphOf(nodes: List<Map<String, Any?>>): Map<String, Any?> = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to nodes)))

    private fun placeholder(vararg attrs: Pair<String, Any?>): TextAlternative = TextAlternative("nl", paragraphOf(listOf(mapOf("type" to "field", "attrs" to mapOf(*attrs)))))

    private fun nl(vararg paths: String) = TextAlternative("nl", content("Wij hebben besloten. ", *paths))

    private fun create(
        tenant: TenantKey,
        key: String,
        dataType: String? = "epistola:dataType/case",
        alternatives: List<TextAlternative> = listOf(nl("applicant.name")),
        tags: List<String> = emptyList(),
    ) = withMediator {
        CreateText(id(tenant, key), key.replaceFirstChar { it.uppercase() }, tags = tags, dataType = dataType, alternatives = alternatives, catalogVersion = null).execute()
    }

    private fun refused(block: () -> Unit): ValidationException = assertThrows<ValidationException> { block() }

    /** A template of [tenant]'s letters whose `decision` field offers [tags] and the texts [listed] by key, with an example naming each of [named] in that field. */
    private fun offering(tenant: TenantKey, named: List<String>, tags: List<String> = emptyList(), listed: List<String> = emptyList()): TemplateId {
        val templateId = TemplateId(TemplateKey.of("decision-letter"), testCatalog(tenant, letters))
        val offer = json.writeValueAsString(
            mapOf(
                "sources" to listOf(
                    buildMap {
                        if (tags.isNotEmpty()) put("tags", tags)
                        if (listed.isNotEmpty()) put("texts", listed)
                    },
                ),
            ),
        )
        val decision = mapOf("type" to "doc", "content" to named.map { mapOf("type" to "standardText", "attrs" to mapOf("text" to it)) })
        val example = json.valueToTree<ObjectNode>(mapOf("case" to mapOf("applicant" to mapOf("name" to "Jane")), "decision" to decision))
        val contract = json.readTree(
            """
            { "type": "object", "properties": {
                "case": { "${"$"}ref": "epistola:dataType/case" },
                "decision": { "${"$"}ref": "https://epistola.app/schemas/richtext-block-v2.json", "x-epistola-texts": $offer }
            } }
            """.trimIndent(),
        ) as ObjectNode
        withMediator {
            CreateDocumentTemplate(id = templateId, name = "Decision letter", catalogVersion = null).execute()
            UpdateDataContract(templateId, dataModel = contract, dataExamples = listOf(DataExample("jane", "Jane", example)), catalogVersion = null).execute()
        }
        return templateId
    }

    private fun release(tenant: TenantKey) = withMediator {
        MarkCatalogReady(testCatalog(tenant, letters), catalogVersion = null).execute()
        ReleaseCatalogDraft(catalog = testCatalog(tenant, letters), version = "1.0.0", catalogVersion = null).execute()
    }

    @Test
    fun `a text is created, read, listed, changed on its revision and deleted`() {
        val tenant = tenant("text-lifecycle")
        val created = create(tenant, "granted", alternatives = listOf(nl("applicant.name"), TextAlternative("en", content("We decided. ", "reference"))))
        assertThat(created.dataType).isEqualTo("epistola:dataType/case")
        assertThat(created.alternatives.map { it.language }).containsExactly("nl", "en")

        withMediator {
            val changed = UpdateText(id(tenant, "granted"), "Granted", description = "When we agree", dataType = null, alternatives = listOf(TextAlternative("nl-NL", content("Toegekend."))), catalogVersion = null, expectedRevision = created.revision).execute()
            assertThat(changed!!.dataType).isNull()
            assertThat(GetText(id(tenant, "granted"), catalogVersion = null).query()!!.resource.description).isEqualTo("When we agree")
            assertThat(ListTexts(testCatalog(tenant, letters), catalogVersion = null).query().map { it.id.key.value }).containsExactly("granted")
            val page = ListTextsPage(testCatalog(tenant, letters), catalogVersion = null, searchTerm = "agree", page = PageRequest(10, 0)).query()
            assertThat(page.total).isEqualTo(1)
            assertThrows<Exception>("an edit made on a revision since moved on") {
                UpdateText(id(tenant, "granted"), "Stale", alternatives = listOf(nl()), catalogVersion = null, expectedRevision = created.revision).execute()
            }

            assertThat(DeleteText(id(tenant, "granted"), catalogVersion = null).execute()).isTrue()
            assertThat(GetText(id(tenant, "granted"), catalogVersion = null).query()).isNull()
        }
    }

    @Test
    fun `saving refuses languages that are not BCP 47 or come twice, at the place they are`() {
        val tenant = tenant("text-languages")

        val language = refused { create(tenant, "bad-language", alternatives = listOf(TextAlternative("Dutch please", content("Hallo")))) }
        assertThat(language.code).isEqualTo(ValidationCode.TEXT_LANGUAGE_INVALID)
        assertThat(language.field).isEqualTo("alternatives[0].language")

        val twice = refused { create(tenant, "twice", alternatives = listOf(nl(), TextAlternative("NL", content("Nogmaals")))) }
        assertThat(twice.code).isEqualTo(ValidationCode.TEXT_LANGUAGE_DUPLICATE)
        assertThat(twice.field).isEqualTo("alternatives[1].language")

        // The template editor's expression node is not a placeholder: a text's expression is a field that names one.
        val expression = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "expression", "attrs" to mapOf("expression" to "applicant"))))))
        assertThat(refused { create(tenant, "expression", alternatives = listOf(TextAlternative("nl", expression))) }.code).isEqualTo(ValidationCode.TEXT_CONTENT_INVALID)
    }

    @Test
    fun `expressions may select computed data but require a data type`() {
        val tenant = tenant("text-placeholders")
        assertThat(create(tenant, "computed", alternatives = listOf(nl("earlier.date"))).key.value).isEqualTo("computed")
        assertThat(refused { create(tenant, "without", dataType = null, alternatives = listOf(nl("reference"))) }.code).isEqualTo(ValidationCode.TEXT_PLACEHOLDER_INVALID)
        assertThat(refused { create(tenant, "not-a-type", dataType = "epistola:theme/case") }.field).isEqualTo("dataType")
        assertThat(create(tenant, "blank", dataType = null, alternatives = listOf(placeholder("id" to "reason", "label" to "Reason"))).dataType).isNull()
    }

    @Test
    fun `saving refuses an expression that cannot be read or has no data type, a format that does not fit, and an id used twice`() {
        val tenant = tenant("text-expressions")

        val unreadable = refused { create(tenant, "unreadable", alternatives = listOf(placeholder("id" to "x", "expression" to "applicant.(", "label" to "X"))) }
        assertThat(unreadable.code).isEqualTo(ValidationCode.TEXT_PLACEHOLDER_INVALID)
        assertThat(unreadable.message).contains("unreadable expression")
        assertThat(refused { create(tenant, "untyped", dataType = null, alternatives = listOf(placeholder("id" to "x", "expression" to "applicant.name", "label" to "X"))) }.message).contains("no data type")
        assertThat(refused { create(tenant, "unlabelled", alternatives = listOf(placeholder("id" to "x", "expression" to "applicant.name"))) }.code).`as`("an expression is named by its label").isEqualTo(ValidationCode.TEXT_CONTENT_INVALID)
        assertThat(refused { create(tenant, "shouting-date", alternatives = listOf(placeholder("id" to "x", "expression" to "reference", "label" to "Reference", "format" to "dd-MM-yyyy"))) }.code).isEqualTo(ValidationCode.TEXT_CONTENT_INVALID)
        val twice = TextAlternative("nl", paragraphOf(listOf(mapOf("type" to "field", "attrs" to mapOf("id" to "x", "expression" to "reference", "label" to "Reference")), mapOf("type" to "field", "attrs" to mapOf("id" to "x", "label" to "Again")))))
        assertThat(refused { create(tenant, "twice", alternatives = listOf(twice)) }.message).contains("used twice")

        // A schema refusal names the placeholder that is wrong, not a branch of the content schema it was never meant to match.
        fun worded(vararg attrs: Pair<String, Any?>) = TextAlternative("nl", paragraphOf(listOf(mapOf("type" to "text", "text" to "Kenmerk "), mapOf("type" to "field", "attrs" to mapOf(*attrs)))))
        val written = refused { create(tenant, "written-path", alternatives = listOf(worded("id" to "x", "path" to "reference", "label" to "Reference"))) }
        assertThat(written.message).contains("/attrs: property 'path'").doesNotContain("list_item")
        assertThat(refused { create(tenant, "bad-id", alternatives = listOf(worded("id" to "Bad Id", "expression" to "reference", "label" to "Reference"))) }.message)
            .contains("/attrs/id: does not match")

        val fine = create(tenant, "computed", alternatives = listOf(placeholder("id" to "loud", "expression" to "\$uppercase(applicant.name)", "label" to "Name, loud", "optional" to true)))
        assertThat(fine.key.value).isEqualTo("computed")
    }

    @Test
    fun `a text naming a data type that is not there is refused, as every reference is`() {
        val tenant = tenant("text-missing-type")

        assertThrows<Exception> { create(tenant, "dangling", dataType = "epistola:dataType/person", alternatives = listOf(nl())) }
    }

    @Test
    fun `a text a template's example names is not deleted, one it offers by tag is`() {
        val tenant = tenant("text-offered")
        create(tenant, "granted", tags = listOf("decision"))
        create(tenant, "tagged", tags = listOf("decision"))
        offering(tenant, named = listOf("granted"), tags = listOf("decision"))

        withMediator {
            val refusal = assertThrows<TextInUseException> { DeleteText(id(tenant, "granted"), catalogVersion = null).execute() }
            assertThat(refusal.message).contains("template decision-letter")
            assertThat(DeleteText(id(tenant, "tagged"), catalogVersion = null).execute()).isTrue()
        }
    }

    @Test
    fun `a text an offer lists by key is not deleted, though no example names it`() {
        val tenant = tenant("text-listed")
        create(tenant, "listed")
        offering(tenant, named = emptyList(), listed = listOf("listed"))

        withMediator {
            val refusal = assertThrows<TextInUseException> { DeleteText(id(tenant, "listed"), catalogVersion = null).execute() }
            assertThat(refusal.message).contains("template decision-letter")
        }
    }

    @Test
    fun `an offer that lists a text by key that is not there is refused, as every reference is`() {
        val tenant = tenant("text-listed-missing")

        val refusal = assertThrows<ValidationException> { offering(tenant, named = emptyList(), listed = listOf("absent")) }
        assertThat(refusal.message).contains("uses text absent")
    }

    @Test
    fun `the data type a text names is not deleted from under it`() {
        val tenant = tenant("text-type-in-use")
        create(tenant, "granted")

        assertThrows<Exception> {
            withMediator { app.epistola.suite.datatypes.commands.DeleteDataType(DataTypeId(DataTypeKey.of("case"), testCatalog(tenant, letters)), catalogVersion = null).execute() }
        }
    }

    @Test
    fun `changing data type fields does not rebind authored expressions`() {
        val tenant = tenant("text-expression-contract")
        create(tenant, "granted", alternatives = listOf(nl("reference")))
        withMediator {
            UpdateDataType(DataTypeId(DataTypeKey.of("case"), testCatalog(tenant, letters)), "Case", schema = case("reference"), catalogVersion = null).execute()
        }
        release(tenant)
        withMediator {
            val text = GetText(id(tenant, "granted"), catalogVersion = null).query()!!.resource
            assertThat(TextFields.placeholdersIn(text.alternatives.single().content).single().expression).isEqualTo("reference")
        }
    }

    @Test
    fun `a released text is exported and installed elsewhere as it was, with the template offering it`() {
        val a = tenant("text-export")
        val b = createTenant("text-install").id
        create(a, "granted", alternatives = listOf(nl("applicant.name"), TextAlternative("en", content("We decided. "))))
        offering(a, named = listOf("granted"))
        release(a)
        val zip = withMediator { ExportCatalogZip(testCatalog(a, letters), "1.0.0").execute().zipBytes }

        withMediator {
            ImportCatalogZip(tenantKey = b, zipBytes = zip, provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute()
            val installed = GetText(id(b, "granted"), catalogVersion = null).query()!!
            assertThat(installed.resource).isEqualTo(GetText(id(a, "granted"), catalogVersion = null).query()!!.resource)
            // The reference index knows the template's example names it, as at home.
            assertThrows<Exception> { DeleteText(id(b, "granted"), catalogVersion = null).execute() }
        }
    }
}

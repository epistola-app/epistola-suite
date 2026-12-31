// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextDataType
import app.epistola.catalog.protocol.TextFields
import app.epistola.catalog.protocol.TextPlaceholder
import app.epistola.catalog.protocol.TextRole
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

    private val caseRole = mapOf("case" to TextRole("The case", TextDataType("epistola:dataType/case")))

    /** A paragraph of [words], with a placeholder for each of [ids] after it. */
    private fun content(words: String, vararg ids: String): Map<String, Any?> = paragraphOf(
        listOf(mapOf("type" to "text", "text" to words)) + ids.map { mapOf("type" to "field", "attrs" to mapOf("id" to it)) },
    )

    private fun paragraphOf(nodes: List<Map<String, Any?>>): Map<String, Any?> = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to nodes)))

    private fun wording(language: String, content: Map<String, Any?>, vararg attributes: Pair<String, String>) = TextAlternative(mapOf(TextFields.LOCALE to language, *attributes), content)

    private fun nl(vararg ids: String) = wording("nl", content("Wij hebben besloten. ", *ids))

    /** A value of the case at [expression]. */
    private fun of(id: String, expression: String, format: Map<String, Any?>? = null) = TextPlaceholder(id, id.replaceFirstChar { it.uppercase() }, expression = expression, format = format, role = "case")

    private fun create(
        tenant: TenantKey,
        key: String,
        roles: Map<String, TextRole> = caseRole,
        placeholders: List<TextPlaceholder> = listOf(of("name", "applicant.name")),
        alternatives: List<TextAlternative> = listOf(nl("name")),
        tags: List<String> = emptyList(),
    ) = withMediator {
        CreateText(id(tenant, key), key.replaceFirstChar { it.uppercase() }, tags = tags, roles = roles, placeholders = placeholders, alternatives = alternatives, catalogVersion = null).execute()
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
                "roles" to mapOf("case" to "case"),
            ),
        )
        val decision = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to named.map { mapOf("type" to "value", "attrs" to mapOf("text" to it, "id" to "name", "label" to "Name")) })))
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
        val created = create(tenant, "granted", placeholders = listOf(of("name", "applicant.name"), of("reference", "reference")), alternatives = listOf(nl("name"), wording("en", content("We decided. ", "reference"))))
        assertThat(created.roles).isEqualTo(caseRole)
        assertThat(created.placeholders.map { it.id }).containsExactly("name", "reference")
        assertThat(created.languages).containsExactly("nl", "en")

        withMediator {
            val changed = UpdateText(id(tenant, "granted"), "Granted", description = "When we agree", alternatives = listOf(wording("nl-NL", content("Toegekend."))), catalogVersion = null, expectedRevision = created.revision).execute()
            assertThat(changed!!.roles).isEmpty()
            assertThat(changed.placeholders).isEmpty()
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
    fun `saving refuses wording without a BCP 47 language, and two that one letter could get both of`() {
        val tenant = tenant("text-languages")

        val language = refused { create(tenant, "bad-language", alternatives = listOf(wording("Dutch please", content("Hallo")))) }
        assertThat(language.code).isEqualTo(ValidationCode.TEXT_ALTERNATIVE_INVALID)
        assertThat(language.field).startsWith("alternatives[0]")

        val twice = refused { create(tenant, "twice", alternatives = listOf(nl(), wording("NL", content("Nogmaals")))) }
        assertThat(twice.code).isEqualTo(ValidationCode.TEXT_ALTERNATIVE_AMBIGUOUS)
        assertThat(twice.field).startsWith("alternatives[1]")

        assertThat(create(tenant, "by-attribute", alternatives = listOf(nl(), wording("nl", content("Formeel."), "tone" to "formal"))).alternatives).hasSize(2)

        // The template editor's expression node is not a placeholder: a text's placeholder is a field node naming one.
        val expression = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "expression", "attrs" to mapOf("expression" to "applicant"))))))
        assertThat(refused { create(tenant, "expression", alternatives = listOf(wording("nl", expression))) }.code).isEqualTo(ValidationCode.TEXT_CONTENT_INVALID)
    }

    @Test
    fun `a value names a role and an expression together, and a blank neither`() {
        val tenant = tenant("text-placeholders")
        assertThat(create(tenant, "computed", placeholders = listOf(of("dates", "earlier.date")), alternatives = listOf(nl("dates"))).key.value).isEqualTo("computed")
        assertThat(create(tenant, "blank", roles = emptyMap(), placeholders = listOf(TextPlaceholder("reason", "Reason")), alternatives = listOf(nl("reason"))).roles).isEmpty()

        assertThat(refused { create(tenant, "no-role", roles = emptyMap()) }.code).`as`("its role is not there").isEqualTo(ValidationCode.TEXT_PLACEHOLDER_INVALID)
        assertThat(refused { create(tenant, "role-only", placeholders = listOf(TextPlaceholder("name", "Name", role = "case"))) }.code).isEqualTo(ValidationCode.TEXT_PLACEHOLDER_INVALID)
        assertThat(refused { create(tenant, "expression-only", placeholders = listOf(TextPlaceholder("name", "Name", expression = "applicant.name"))) }.code).isEqualTo(ValidationCode.TEXT_PLACEHOLDER_INVALID)
        assertThat(refused { create(tenant, "not-a-type", roles = mapOf("case" to TextRole("Case", TextDataType("epistola:theme/case")))) }.field).contains("roles")
    }

    @Test
    fun `saving refuses an expression that cannot be read, a format that does not fit, an id used twice, and wording naming no placeholder`() {
        val tenant = tenant("text-expressions")

        val unreadable = refused { create(tenant, "unreadable", placeholders = listOf(of("name", "applicant.("))) }
        assertThat(unreadable.code).isEqualTo(ValidationCode.TEXT_PLACEHOLDER_INVALID)
        assertThat(refused { create(tenant, "shouting-date", placeholders = listOf(of("name", "reference", format = mapOf("type" to "dd-MM-yyyy")))) }.code).isIn(ValidationCode.TEXT_PLACEHOLDER_INVALID, ValidationCode.TEXT_CONTENT_INVALID)
        assertThat(refused { create(tenant, "twice", placeholders = listOf(of("name", "applicant.name"), of("name", "reference"))) }.code).isIn(ValidationCode.TEXT_PLACEHOLDER_INVALID, ValidationCode.TEXT_CONTENT_INVALID)
        assertThat(refused { create(tenant, "unnamed", alternatives = listOf(nl("nobody"))) }.code).`as`("the wording names a placeholder the text does not have").isIn(ValidationCode.TEXT_PLACEHOLDER_INVALID, ValidationCode.TEXT_CONTENT_INVALID)

        val fine = create(tenant, "loud", placeholders = listOf(TextPlaceholder("loud", "Name, loud", expression = "\$uppercase(applicant.name)", optional = true, role = "case")), alternatives = listOf(nl("loud")))
        assertThat(fine.key.value).isEqualTo("loud")
    }

    @Test
    fun `a text whose role names a data type that is not there is refused, as every reference is`() {
        val tenant = tenant("text-missing-type")

        assertThrows<Exception> { create(tenant, "dangling", roles = mapOf("case" to TextRole("Person", TextDataType("epistola:dataType/person")))) }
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
    fun `the data type a text's role names is not deleted from under it`() {
        val tenant = tenant("text-type-in-use")
        create(tenant, "granted")

        assertThrows<Exception> {
            withMediator { app.epistola.suite.datatypes.commands.DeleteDataType(DataTypeId(DataTypeKey.of("case"), testCatalog(tenant, letters)), catalogVersion = null).execute() }
        }
    }

    @Test
    fun `changing data type fields does not rebind authored expressions`() {
        val tenant = tenant("text-expression-contract")
        create(tenant, "granted", placeholders = listOf(of("reference", "reference")), alternatives = listOf(nl("reference")))
        withMediator {
            UpdateDataType(DataTypeId(DataTypeKey.of("case"), testCatalog(tenant, letters)), "Case", schema = case("reference"), catalogVersion = null).execute()
        }
        release(tenant)
        withMediator {
            val text = GetText(id(tenant, "granted"), catalogVersion = null).query()!!.resource
            assertThat(text.placeholders.single().expression).isEqualTo("reference")
        }
    }

    @Test
    fun `a released text is exported and installed elsewhere as it was, with the template offering it`() {
        val a = tenant("text-export")
        val b = createTenant("text-install").id
        create(a, "granted", alternatives = listOf(nl("name"), wording("en", content("We decided. "))))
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

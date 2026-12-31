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
import app.epistola.suite.catalog.system.systemCatalog
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.CreateVariant
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.declares
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.texts.commands.CreateText
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * A released catalog `letters` for standard texts (ADR 0059), and a catalog `shared` it takes texts
 * from:
 *
 * - a data type `case`: `applicant.name` (titled "Naam", required) and `decisionDate` (a date);
 * - texts with the role `case` (of `case`), tagged `decision`: `upheld` (two values, Dutch and
 *   English), `reasoned` (a blank), `computed` (an expression), `titled` (a field `case` has not)
 *   and `english-only`; `unbound`, whose role `party` no offer binds; `other`, tagged `other`; and
 *   `plain`, without roles, in Dutch and in Dutch of the Netherlands;
 * - in `shared`, `shared-note`, without roles, tagged `decision`;
 * - a template `decisions` with `case` at its root and in each decision as `appeal`, whose
 *   `decisions[].note` offers the tag `decision` from its own catalog and `shared`, binding `case`
 *   to the decision's `appeal`, and whose `remark` offers nothing; with a Dutch variant `dutch`
 *   beside the default.
 */
abstract class StandardTextsTestBase : IntegrationTestBase() {
    protected val letters: CatalogKey = CatalogKey.of("letters")
    protected val template: TemplateKey = TemplateKey.of("decisions")
    protected val dutch: VariantKey = VariantKey.of("dutch")
    protected val json = ObjectMapper()

    protected fun paragraph(vararg nodes: Map<String, Any?>): Map<String, Any?> = mapOf("type" to "paragraph", "content" to nodes.toList())

    protected fun words(text: String): Map<String, Any?> = mapOf("type" to "text", "text" to text)

    /** Where a text's wording puts placeholder [id]. */
    protected fun field(id: String): Map<String, Any?> = mapOf("type" to "field", "attrs" to mapOf("id" to id))

    /** A `value` node in a letter's data: placeholder [id] of text [text]. */
    protected fun value(text: String, id: String, label: String, catalog: String? = null): Map<String, Any?> = mapOf(
        "type" to "value",
        "attrs" to buildMap {
            put("text", text)
            catalog?.let { put("catalog", it) }
            put("id", id)
            put("label", label)
        },
    )

    /** A `blank` node in a letter's data. */
    protected fun blank(label: String): Map<String, Any?> = mapOf("type" to "blank", "attrs" to mapOf("label" to label))

    protected fun doc(vararg blocks: Map<String, Any?>): Map<String, Any?> = mapOf("type" to "doc", "content" to blocks.toList())

    protected fun wording(language: String, content: Map<String, Any?>) = TextAlternative(mapOf(TextFields.LOCALE to language), content)

    /**
     * A tenant whose `letters` catalog declares `shared` and holds the template, released, with the
     * standard texts the test reads; its `decisions[].note` field offers [offer] (`x-epistola-texts`):
     * by default the texts tagged `decision`, of `letters` and of `shared`, binding `case` to `appeal`.
     */
    protected fun released(name: String, toggle: Boolean = true, offer: String = DECISIONS_HERE_AND_SHARED, office: String? = null): TenantKey {
        val tenant = createTenant(name).id
        val catalog = testCatalog(tenant, letters)
        val shared = testCatalog(tenant, "shared")
        val templateId = TemplateId(template, catalog)
        val contract = json.readTree(
            """
            { "type": "object", "properties": {
                "case": { "${"$"}ref": "epistola:dataType/case" },
                "remark": { "${"$"}ref": "https://epistola.app/schemas/richtext-block-v2.json" },
                "decisions": { "type": "array", "items": { "type": "object", "properties": {
                  "amount": { "type": "number", "title": "Bedrag" },
                  "appeal": { "${"$"}ref": "epistola:dataType/case" },
                  "note": {
                    "${"$"}ref": "https://epistola.app/schemas/richtext-block-v2.json",
                    "x-epistola-texts": $offer
                  } } } } } }
            """.trimIndent(),
        ) as ObjectNode
        val case = mapOf(
            "type" to "object",
            "properties" to mapOf(
                "applicant" to mapOf(
                    "type" to "object",
                    "properties" to mapOf("name" to mapOf("type" to "string", "title" to "Naam")),
                    "required" to listOf("name"),
                ),
                "decisionDate" to mapOf("type" to "string", "format" to "date"),
            ) + listOfNotNull(office?.let { "office" to mapOf("type" to "string", "title" to "Kantoor", "default" to it) }),
        )
        val caseRole = mapOf("case" to TextRole("De zaak", TextDataType("epistola:dataType/case")))
        withMediator {
            CreateCatalog(tenant, CatalogKey.of("shared"), "Shared").execute()
            CreateText(TextId(TextKey.of("shared-note"), shared), "shared-note", tags = listOf("decision"), alternatives = listOf(wording("nl", doc(paragraph(words("Gedeeld"))))), catalogVersion = null).execute()
            mediator.releaseNext(shared)

            CreateCatalog(tenant, letters, "Letters").execute()
            declares(catalog, systemCatalog(tenant), shared)
            CreateDataType(DataTypeId(DataTypeKey.of("case"), catalog), "Case", schema = case, catalogVersion = null).execute()
            fun text(key: String, vararg alternatives: TextAlternative, placeholders: List<TextPlaceholder> = emptyList(), tags: List<String> = listOf("decision"), roles: Map<String, TextRole> = caseRole) = CreateText(TextId(TextKey.of(key), catalog), key, tags = tags, roles = roles, placeholders = placeholders, alternatives = alternatives.toList(), catalogVersion = null).execute()
            text(
                "upheld",
                wording("nl", doc(paragraph(words("Bezwaar van "), field("name"), words(", "), field("when"), words(".")))),
                wording("en", doc(paragraph(words("Objection by "), field("name"), words(".")))),
                placeholders = listOf(NAME, WHEN),
            )
            text("reasoned", wording("nl", doc(paragraph(words("Reden: "), field("reason")))), placeholders = listOf(TextPlaceholder("reason", "Reden")))
            text("computed", wording("nl", doc(paragraph(field("loud")))), placeholders = listOf(TextPlaceholder("loud", "Naam in hoofdletters", expression = "\$uppercase(applicant.name)", role = "case")))
            text("titled", wording("nl", doc(paragraph(field("title"), words(" "), field("name")))), placeholders = listOf(TextPlaceholder("title", "Titel", expression = "applicant.title", role = "case"), NAME))
            text(
                "unbound",
                wording("nl", doc(paragraph(words("Namens "), field("party")))),
                placeholders = listOf(TextPlaceholder("party", "Partij", expression = "applicant.name", role = "party")),
                roles = mapOf("party" to TextRole("De partij", TextDataType("epistola:dataType/case"))),
            )
            text("english-only", wording("en", doc(paragraph(words("Only in English")))))
            // With [office]: a text whose value must be there, read from a field the contract gives a default.
            if (office != null) text("local", wording("nl", doc(paragraph(words("Kantoor "), field("office")))), placeholders = listOf(TextPlaceholder("office", "Kantoor", expression = "office", role = "case")))
            text("other", wording("nl", doc(paragraph(words("Ander")))), tags = listOf("other"))
            text("plain", wording("nl", doc(paragraph(words("Zonder gegevens")))), wording("nl-NL", doc(paragraph(words("Zonder gegevens, Nederland")))), roles = emptyMap())
            CreateDocumentTemplate(id = templateId, name = "Decisions", catalogVersion = null).execute()
            UpdateDataContract(templateId, dataModel = contract, dataExamples = listOf(DataExample("jane", "Jane", json.readTree("""{ "case": { "applicant": { "name": "Jane" } }, "decisions": [] }""") as ObjectNode)), catalogVersion = null).execute()
            CreateVariant(VariantId(dutch, templateId), "Dutch", null, attributes = mapOf("system.locale" to "nl-NL"), catalogVersion = null).execute()
            mediator.releaseNext(catalog)
            if (toggle) SaveFeatureToggle(tenant, KnownFeatures.STANDARD_TEXTS, enabled = true).execute()
        }
        return tenant
    }

    companion object {
        const val DECISIONS_HERE_AND_SHARED = """{ "sources": [{ "tags": ["decision"] }, { "catalog": "shared", "tags": ["decision"] }], "roles": { "case": "appeal" } }"""

        /** The texts tagged `decision` of `letters`, binding `case` to the letter's own case: data a document fills defaults in. */
        const val DECISIONS_ON_THE_CASE = """{ "sources": [{ "tags": ["decision"] }], "roles": { "case": "$$.case" } }"""

        val NAME = TextPlaceholder("name", "Naam", expression = "applicant.name", role = "case")
        val WHEN = TextPlaceholder("when", "Besluitdatum", expression = "decisionDate", format = mapOf("type" to "date"), optional = true, role = "case")
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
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
 * - texts on `case`, tagged `decision`: `upheld` (two values, Dutch and English), `reasoned` (a
 *   blank), `computed` (an expression) and `english-only`; `other`, tagged `other`; and `plain`,
 *   without a data type, in Dutch and in Dutch of the Netherlands;
 * - in `shared`, `shared-note`, without a data type, tagged `decision`;
 * - a template `decisions` with `case` at its root and in each decision as `appeal`, whose
 *   `decisions[].note` offers the tag `decision` from its own catalog and `shared`, and whose
 *   `remark` offers nothing; with a Dutch variant `dutch` beside the default.
 */
abstract class StandardTextsTestBase : IntegrationTestBase() {
    protected val letters: CatalogKey = CatalogKey.of("letters")
    protected val template: TemplateKey = TemplateKey.of("decisions")
    protected val dutch: VariantKey = VariantKey.of("dutch")
    protected val json = ObjectMapper()

    protected fun paragraph(vararg nodes: Map<String, Any?>): Map<String, Any?> = mapOf("type" to "paragraph", "content" to nodes.toList())

    protected fun words(text: String): Map<String, Any?> = mapOf("type" to "text", "text" to text)

    protected fun value(id: String, path: String): Map<String, Any?> = mapOf(
        "type" to "field",
        "attrs" to buildMap {
            put("id", id)
            put("expression", path)
            put("label", if (path == "applicant.name") "Naam" else "decisionDate")
            if (path == "decisionDate") {
                put("format", mapOf("type" to "date"))
                put("optional", true)
            }
        },
    )

    protected fun blank(id: String, label: String): Map<String, Any?> = mapOf("type" to "field", "attrs" to mapOf("id" to id, "label" to label))

    protected fun expression(id: String, expression: String, label: String): Map<String, Any?> = mapOf("type" to "field", "attrs" to mapOf("id" to id, "expression" to expression, "label" to label))

    protected fun doc(vararg blocks: Map<String, Any?>): Map<String, Any?> = mapOf("type" to "doc", "content" to blocks.toList())

    /**
     * A tenant whose `letters` catalog declares `shared` and holds the template, released, with the
     * standard texts the test reads; its `decisions[].note` field offers [offer] (`x-epistola-texts`):
     * by default the texts tagged `decision`, of `letters` and of `shared`.
     */
    protected fun released(name: String, toggle: Boolean = true, offer: String = DECISIONS_HERE_AND_SHARED): TenantKey {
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
            ),
        )
        withMediator {
            CreateCatalog(tenant, CatalogKey.of("shared"), "Shared").execute()
            CreateText(TextId(TextKey.of("shared-note"), shared), "shared-note", tags = listOf("decision"), alternatives = listOf(TextAlternative("nl", doc(paragraph(words("Gedeeld"))))), catalogVersion = null).execute()
            mediator.releaseNext(shared)

            CreateCatalog(tenant, letters, "Letters").execute()
            declares(catalog, systemCatalog(tenant), shared)
            CreateDataType(DataTypeId(DataTypeKey.of("case"), catalog), "Case", schema = case, catalogVersion = null).execute()
            fun text(key: String, vararg alternatives: TextAlternative, tags: List<String> = listOf("decision"), dataType: String? = "epistola:dataType/case") = CreateText(TextId(TextKey.of(key), catalog), key, tags = tags, dataType = dataType, alternatives = alternatives.toList(), catalogVersion = null).execute()
            text(
                "upheld",
                TextAlternative("nl", doc(paragraph(words("Bezwaar van "), value("name", "applicant.name"), words(", "), value("when", "decisionDate"), words(".")))),
                TextAlternative("en", doc(paragraph(words("Objection by "), value("name", "applicant.name"), words(".")))),
            )
            text("reasoned", TextAlternative("nl", doc(paragraph(words("Reden: "), blank("reason", "Reden")))))
            text("computed", TextAlternative("nl", doc(paragraph(expression("loud", "\$uppercase(applicant.name)", "Naam in hoofdletters")))))
            text("english-only", TextAlternative("en", doc(paragraph(words("Only in English")))))
            text("other", TextAlternative("nl", doc(paragraph(words("Ander")))), tags = listOf("other"))
            text("plain", TextAlternative("nl", doc(paragraph(words("Zonder gegevens")))), TextAlternative("nl-NL", doc(paragraph(words("Zonder gegevens, Nederland")))), dataType = null)
            CreateDocumentTemplate(id = templateId, name = "Decisions", catalogVersion = null).execute()
            UpdateDataContract(templateId, dataModel = contract, dataExamples = listOf(DataExample("jane", "Jane", json.readTree("""{ "case": { "applicant": { "name": "Jane" } }, "decisions": [] }""") as ObjectNode)), catalogVersion = null).execute()
            CreateVariant(VariantId(dutch, templateId), "Dutch", null, attributes = mapOf("system.locale" to "nl-NL"), catalogVersion = null).execute()
            mediator.releaseNext(catalog)
            if (toggle) SaveFeatureToggle(tenant, KnownFeatures.STANDARD_TEXTS, enabled = true).execute()
        }
        return tenant
    }

    companion object {
        const val DECISIONS_HERE_AND_SHARED = """{ "sources": [{ "tags": ["decision"] }, { "catalog": "shared", "tags": ["decision"] }] }"""
    }
}

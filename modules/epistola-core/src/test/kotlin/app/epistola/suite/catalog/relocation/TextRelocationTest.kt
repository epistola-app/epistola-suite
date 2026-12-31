// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.relocation

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextDataType
import app.epistola.catalog.protocol.TextRole
import app.epistola.suite.catalog.graph.CatalogResourceType
import app.epistola.suite.catalog.graph.ResourceAddress
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.declares
import app.epistola.suite.testing.testAddress
import app.epistola.suite.texts.commands.CreateText
import app.epistola.suite.texts.queries.GetText
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * Moving and renaming standard texts (ADR 0059, ADR 0042). A template names a text in a data example,
 * by key: a rename follows in the example, a text and a template naming it move together or not at
 * all, and a text a template only offers by a tag moves freely.
 */
class TextRelocationTest : RelocationTestSupport() {
    private val json = ObjectMapper()

    private fun text(tenant: TenantKey, catalog: CatalogKey, key: String, dataType: String? = null, tags: List<String> = emptyList()): ResourceAddress = withMediator {
        CreateText(
            TextId(TextKey.of(key), catalogId(tenant, catalog)),
            "Text $key",
            tags = tags,
            roles = dataType?.let { mapOf("case" to TextRole("Case", TextDataType(it))) }.orEmpty(),
            alternatives = listOf(TextAlternative(mapOf("system.locale" to "nl"), mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph"))))),
            catalogVersion = null,
        ).execute()
        testAddress(tenant, CatalogResourceType.TEXT, catalog.value, key)
    }

    /**
     * A template of [catalog] whose `decision` field offers [tags] and the texts [listed] by key, with an
     * example naming each of [texts] in it; all of the catalog of alias [from] when given.
     */
    private fun offering(tenant: TenantKey, catalog: CatalogKey, texts: List<String>, tags: List<String> = emptyList(), listed: List<String> = emptyList(), from: String? = null): ResourceAddress = withMediator {
        val templateId = TemplateId(TemplateKey.of("decision-letter"), catalogId(tenant, catalog))
        CreateDocumentTemplate(templateId, "Decision letter", catalogVersion = null).execute()
        val contract = json.readTree(
            """
            {"type": "object", "properties": {"decision": {
              "${'$'}ref": "https://epistola.app/schemas/richtext-block-v2.json",
              "x-epistola-texts": ${json.writeValueAsString(
                mapOf(
                    "sources" to listOf(
                        buildMap {
                            if (from != null) put("catalog", from)
                            if (tags.isNotEmpty()) put("tags", tags)
                            if (listed.isNotEmpty()) put("texts", listed)
                        },
                    ),
                ),
            )}
            }}}
            """.trimIndent(),
        ) as ObjectNode
        // A value of each text names it, as the reference index reads an example.
        val values = texts.map { mapOf("type" to "value", "attrs" to listOfNotNull("text" to it, from?.let { alias -> "catalog" to alias }, "id" to "reason", "label" to "Reason").toMap()) }
        val example = json.valueToTree<ObjectNode>(mapOf("decision" to mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to values)))))
        UpdateDataContract(templateId, dataModel = contract, dataExamples = listOf(DataExample("e1", "Named", example)), catalogVersion = null).execute()
        testAddress(tenant, CatalogResourceType.TEMPLATE, catalog.value, "decision-letter")
    }

    /** The texts the template's example names, each with the catalog alias it gives, if any. */
    private fun offeredKeys(tenant: TenantKey, catalog: CatalogKey): List<String> = withMediator {
        val examples = GetDataContract(TemplateId(TemplateKey.of("decision-letter"), catalogId(tenant, catalog)), catalogVersion = null).query()!!.dataExamples
        val values = examples.single().data.path("decision").path("content").path(0).path("content")
        (0 until values.size()).map { index ->
            val attrs = values[index].path("attrs")
            listOfNotNull(attrs.path("catalog").takeIf { it.isString }?.asString(), attrs.path("text").asString()).joinToString("/")
        }
    }

    @Test
    fun `renaming a text renames it in the example of the template that names it`() {
        val tenant = tenantWith("Text rename")
        val granted = text(tenant, letters, "granted")
        text(tenant, letters, "refused")
        offering(tenant, letters, texts = listOf("granted", "refused"))

        move(tenant, granted.renamedTo("upheld"))

        assertThat(offeredKeys(tenant, letters)).containsExactly("upheld", "refused")
        withMediator { assertThat(GetText(TextId(TextKey.of("upheld"), catalogId(tenant, letters)), catalogVersion = null).query()).isNotNull() }
    }

    /** The source of the template's offer, as its contract has it. */
    private fun offerSources(tenant: TenantKey, catalog: CatalogKey): String = withMediator {
        GetDataContract(TemplateId(TemplateKey.of("decision-letter"), catalogId(tenant, catalog)), catalogVersion = null).query()!!
            .dataModel!!.path("properties").path("decision").path("x-epistola-texts").path("sources").toString()
    }

    @Test
    fun `renaming a text an offer lists by key renames it there`() {
        val tenant = tenantWith("Text listed rename")
        val granted = text(tenant, letters, "granted")
        text(tenant, letters, "refused")
        offering(tenant, letters, texts = emptyList(), tags = listOf("decision"), listed = listOf("granted", "refused"))

        move(tenant, granted.renamedTo("upheld"))

        assertThat(offerSources(tenant, letters)).isEqualTo("""[{"tags":["decision"],"texts":["refused","upheld"]}]""")
    }

    @Test
    fun `renaming a text another catalog's template names renames it there, and the reference stays across catalogs`() {
        val tenant = tenantWith("Text rename shared")
        val granted = text(tenant, shared, "granted")
        withMediator { declares(catalogId(tenant, letters), catalogId(tenant, shared)) }
        offering(tenant, letters, texts = listOf("granted"), from = "shared")
        assertThat(offeredKeys(tenant, letters)).containsExactly("shared/granted")

        assertThat(preview(tenant, granted.renamedTo("upheld")).blockers).isEmpty()
        move(tenant, granted.renamedTo("upheld"))

        assertThat(offeredKeys(tenant, letters)).containsExactly("shared/upheld")
    }

    @Test
    fun `a text and the template naming it move together, the text keeping its data type by alias`() {
        val tenant = tenantWith("Text move together")
        withMediator {
            CreateDataType(DataTypeId(DataTypeKey.of("case"), catalogId(tenant, letters)), "Case", schema = mapOf("type" to "object", "properties" to mapOf("reference" to mapOf("type" to "string"))), catalogVersion = null).execute()
        }
        val granted = text(tenant, letters, "granted", dataType = "epistola:dataType/case")
        val template = offering(tenant, letters, texts = listOf("granted"))

        move(tenant, granted.movedTo(shared), template.movedTo(shared))

        assertThat(offeredKeys(tenant, shared)).containsExactly("granted")
        val moved = withMediator { GetText(TextId(TextKey.of("granted"), catalogId(tenant, shared)), catalogVersion = null).query()!! }
        // The data type stayed behind, so the text names it through the catalog it is in.
        assertThat(moved.roles.getValue("case").type.ref).startsWith("epistola:dataType/").endsWith("/case").isNotEqualTo("epistola:dataType/case")
    }

    @Test
    fun `a text is not parted from a template that names it, whichever of the two moves`() {
        val tenant = tenantWith("Text parted")
        val granted = text(tenant, letters, "granted")
        val template = offering(tenant, letters, texts = listOf("granted"))

        val textAlone = preview(tenant, granted.movedTo(shared))
        val templateAlone = preview(tenant, template.movedTo(shared))

        assertThat(textAlone.blockers.map { it.code }).containsExactly("text-leaves-its-template")
        assertThat(textAlone.blockers.single().message).contains("decision-letter").contains("granted")
        assertThat(templateAlone.blockers.map { it.code }).containsExactly("text-leaves-its-template")
    }

    @Test
    fun `a text a template reaches only by a tag moves freely`() {
        val tenant = tenantWith("Text by tag")
        val tagged = text(tenant, letters, "tagged", tags = listOf("decision"))
        offering(tenant, letters, texts = emptyList(), tags = listOf("decision"))

        assertThat(preview(tenant, tagged.movedTo(shared)).blockers).isEmpty()
        move(tenant, tagged.movedTo(shared))

        withMediator { assertThat(GetText(TextId(TextKey.of("tagged"), catalogId(tenant, shared)), catalogVersion = null).query()).isNotNull() }
    }
}

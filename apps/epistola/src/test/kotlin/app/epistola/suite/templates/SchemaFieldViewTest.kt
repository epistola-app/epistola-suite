// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates

import app.epistola.suite.htmx.UiText
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode

/** The read-only contract view lists each field with the type the contract editor gives it (#1517). */
class SchemaFieldViewTest {

    private val json = JsonMapper.builder().build()

    private val schema = json.readTree(
        """
        {
          "type": "object",
          "required": ["name"],
          "properties": {
            "name": { "type": "string", "description": "Full name" },
            "born": { "type": "string", "format": "date" },
            "sentAt": { "type": "string", "format": "date-time" },
            "vip": { "type": "boolean" },
            "address": { "type": "object", "properties": { "city": { "type": "string" } } },
            "lines": { "type": "array", "items": { "type": "object", "properties": { "qty": { "type": "integer" } } } },
            "tags": { "type": "array", "items": { "type": "string" } },
            "bio": { "${'$'}ref": "https://epistola.app/schemas/richtext-block-v1.json" },
            "explanation": {
              "${'$'}ref": "https://epistola.app/schemas/richtext-block-v2.json",
              "x-epistola-texts": { "sources": [{ "tags": ["decision"], "texts": ["hearing"] }, { "catalog": "shared" }, { "catalog": "*", "tags": ["closing"] }] }
            }
          }
        }
        """,
    ) as ObjectNode

    private val fields = schemaFieldViews(schema).associateBy { it.path }

    @Test
    fun `each field is named as the contract editor names its type`() {
        assertThat(fields.mapValues { it.value.type.key }).containsExactlyEntriesOf(
            linkedMapOf(
                "name" to "ep.app.templates.field-type.text",
                "born" to "ep.app.templates.field-type.date",
                "sentAt" to "ep.app.templates.field-type.date-time",
                "vip" to "ep.app.templates.field-type.yes-no",
                "address" to "ep.app.templates.field-type.object",
                "address.city" to "ep.app.templates.field-type.text",
                "lines" to "ep.app.templates.field-type.list-of",
                "lines[].qty" to "ep.app.templates.field-type.integer",
                "tags" to "ep.app.templates.field-type.list-of",
                "bio" to "ep.app.templates.field-type.rich-text-block",
                "explanation" to "ep.app.templates.field-type.rich-text-fields",
            ),
        )
    }

    @Test
    fun `a rich-text field says which sources it offers standard texts from`() {
        val sources = fields.getValue("explanation").offerSources
        assertThat(sources).containsExactly(
            OfferSourceView(null, listOf("hearing"), listOf("decision")),
            OfferSourceView("shared", emptyList(), emptyList()),
            OfferSourceView("*", emptyList(), listOf("closing")),
        )
        assertThat(sources.map { it.everyText }).containsExactly(false, true, false)
        assertThat(sources.map { it.everyCatalog }).containsExactly(false, false, true)
        assertThat(fields.getValue("bio").offerSources).isEmpty()
    }

    @Test
    fun `a field that may be null is named by the type it has when it is there`() {
        val nullable = json.readTree(
            """
            {
              "type": "object",
              "properties": {
                "note": { "type": ["string", "null"] },
                "born": { "type": ["null", "string"], "format": "date" },
                "address": { "type": ["object", "null"], "properties": { "city": { "type": "string" } } },
                "tags": { "type": "array", "items": { "type": ["integer", "null"] } },
                "either": { "type": ["string", "number"] }
              }
            }
            """,
        ) as ObjectNode

        assertThat(schemaFieldViews(nullable).associate { it.path to it.type.key }).containsExactlyEntriesOf(
            linkedMapOf(
                "note" to "ep.app.templates.field-type.text",
                "born" to "ep.app.templates.field-type.date",
                "address" to "ep.app.templates.field-type.object",
                "address.city" to "ep.app.templates.field-type.text",
                "tags" to "ep.app.templates.field-type.list-of",
                "either" to "ep.app.templates.field-type.unknown",
            ),
        )
    }

    @Test
    fun `a list names its item type`() {
        assertThat(fields.getValue("tags").type.args.map { (it as UiText).key })
            .containsExactly("ep.app.templates.field-type.text")
        assertThat(fields.getValue("lines").type.args.map { (it as UiText).key })
            .containsExactly("ep.app.templates.field-type.object")
    }

    @Test
    fun `nested fields follow their parent one level deeper`() {
        assertThat(fields.mapValues { it.value.depth }.filterValues { it > 0 }).isEqualTo(mapOf("address.city" to 1, "lines[].qty" to 1))
        assertThat(fields.getValue("name").required).isTrue()
        assertThat(fields.getValue("name").description).isEqualTo("Full name")
        assertThat(fields.getValue("born").required).isFalse()
    }
}

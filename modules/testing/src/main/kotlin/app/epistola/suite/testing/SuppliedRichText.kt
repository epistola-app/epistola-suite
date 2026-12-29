// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing

import app.epistola.suite.templates.model.TemplateDocument
import app.epistola.template.model.Node

/**
 * A template that renders a rich-text value its caller supplies, and data whose rich text tries to
 * read another field of the same document (#1564).
 *
 * Supplied rich text is data, not template text: the `{{…}}` in it is characters to print. The
 * probe is one a surface could be fooled by — a reference to a field the caller must not read, and
 * an expression that computes — so a leak shows in the rendered PDF as [SECRET] or `2`.
 */
object SuppliedRichText {
    const val BINDING = "notes"
    const val SECRET = "S3CRET"

    /** What the caller's end user typed. Rendered faithfully it reads exactly like this. */
    const val PROBE = "Hi {{secret}} / {{1+1}}"

    /** The text a faithful render shows for [PROBE]. */
    const val EXPECTED = PROBE

    /** The data contract: `notes` is a rich-text block, `secret` a field only the application knows. */
    const val CONTRACT = """
        {"type": "object",
         "properties": {
           "notes": {"${'$'}ref": "https://epistola.app/schemas/richtext-block-v1.json"},
           "secret": {"type": "string"}
         },
         "required": ["notes", "secret"]}
    """

    /** Request data: the probe as the caller's rich text, beside the field it must not reach. */
    val DATA: String = data(PROBE)

    fun data(text: String): String = """
        {"secret": "$SECRET",
         "$BINDING": {"type": "doc", "content": [
           {"type": "paragraph", "content": [{"type": "text", "text": "$text"}]}
         ]}}
    """.trimIndent()

    /** A one-block template: the Rich Text Variable block bound to [BINDING]. */
    fun template(): TemplateDocument {
        val minimal = TestTemplateBuilder.buildMinimal(name = "Supplied rich text")
        val slot = minimal.slots.values.single()
        val block = Node(
            id = "supplied-notes",
            type = "richTextVariable",
            slots = emptyList(),
            props = mapOf("binding" to BINDING),
        )
        return minimal.copy(
            nodes = minimal.nodes + (block.id to block),
            slots = mapOf(slot.id to slot.copy(children = listOf(block.id))),
        )
    }
}

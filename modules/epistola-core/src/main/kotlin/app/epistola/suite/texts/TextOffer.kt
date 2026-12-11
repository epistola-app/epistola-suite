// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextFields
import app.epistola.catalog.protocol.TextResource

/**
 * How a template's rich-text field offers texts (ADR 0059, rules 2 and 3): which texts it names,
 * which wording fits the letter's language, and a picked text's placeholders put under the field of
 * its data type.
 */
object TextOffer {
    /** One value a person may insert: its path into the document's data, what it is called, and its value now, when known. */
    data class Placeholder(val path: String, val label: String, val value: String?)

    /**
     * One text offered: its wording in the letter's language, its placeholders' paths into the
     * document's data. [field] is the field of its data type they were put under (`""` for a contract
     * based on that type), null for a text without a data type.
     */
    data class Text(
        val key: String,
        val name: String,
        val description: String?,
        val tags: List<String>,
        val field: String?,
        val content: Map<String, Any?>,
    )

    private val LIST_POSITION = Regex("""\[\d+]""")

    /** [dataPath] (`decisions[1].note`) as the contract names the field (`decisions[].note`). */
    fun inSchema(dataPath: String): String = dataPath.replace(LIST_POSITION, "[]")

    /** Whether [offer] names [text]: by its key, or by one of its tags. */
    fun names(offer: TextFields.Offer, text: TextResource): Boolean = text.key in offer.texts || text.tags.any { it in offer.tags }

    /**
     * The alternative of [text] that fits a letter in [language]: the one in that language, or in a
     * language it starts with (`nl` fits `nl-NL`), case aside; of two, the longer tag. Null when none
     * fits: the text is then not offered, and no other language stands in.
     */
    fun alternative(text: TextResource, language: String): TextAlternative? {
        val wanted = language.lowercase()
        return text.alternatives
            .filter { wanted == it.language.lowercase() || wanted.startsWith(it.language.lowercase() + "-") }
            .maxByOrNull { it.language.length }
    }

    /**
     * [content] with each placeholder's path put under [prefix] (`applicant.name` under `case` is
     * `case.applicant.name`; an empty prefix leaves it), and each carrying, for display, its label and
     * its value from [placeholders] by the new path. A blank keeps its own label.
     */
    @Suppress("UNCHECKED_CAST")
    fun picked(content: Map<String, Any?>, prefix: String, placeholders: Map<String, Placeholder>): Map<String, Any?> = rewrite(content, prefix, placeholders) as Map<String, Any?>

    private fun rewrite(node: Any?, prefix: String, placeholders: Map<String, Placeholder>): Any? = when (node) {
        is List<*> -> node.map { rewrite(it, prefix, placeholders) }

        is Map<*, *> -> if (node["type"] == "field") {
            val attrs = (node["attrs"] as? Map<*, *>).orEmpty()
            val path = (attrs["path"] as? String)?.let { if (prefix.isEmpty()) it else "$prefix.$it" }
            val known = path?.let { placeholders[it] }
            LinkedHashMap(node).apply {
                put(
                    "attrs",
                    buildMap {
                        path?.let { put("path", it) }
                        (attrs["format"] as? String)?.let { put("format", it) }
                        (known?.label ?: attrs["label"] as? String)?.let { put("label", it) }
                        known?.value?.let { put("value", it) }
                    },
                )
            }
        } else {
            node.mapValues { (key, child) -> if (key == "content") rewrite(child, prefix, placeholders) else child }
        }

        else -> node
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation

import app.epistola.suite.catalog.graph.ReferenceSiteKind
import app.epistola.suite.catalog.graph.ResourceReferenceSites
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.template.model.TemplateDocument
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

/**
 * Where a font or image reference is written, for rendering: in content of [catalog] at [version]
 * (as [app.epistola.suite.catalog.dependencies.DraftDependencyView.Named.version] says it: null for
 * the draft the document reads), naming its catalog by [alias].
 *
 * A reference names its catalog by an alias of the content it is written in (ADR 0034 section 9), but
 * the renderer gets one document, with the theme's styles merged in and the stencils expanded, and one
 * resolver for its fonts and one for its images. So what a theme or a stencil wrote gets, in place of
 * its alias, one that says where it was written ([encoded]), which only the resolvers of this suite
 * read ([parse]). A reference without one is the template's own. Never stored, and never sent to the editor.
 */
data class ContentOrigin(val catalog: CatalogId, val version: String?, val alias: String?) {
    fun encoded(): String = "$PREFIX${catalog.namespace}/${catalog.key.value}@${version.orEmpty()}|${alias.orEmpty()}"

    companion object {
        private const val PREFIX = "written-in:"

        /** What [alias] says, or null when it is the template's own. */
        fun parse(alias: String?, tenant: TenantId): ContentOrigin? {
            if (alias == null || !alias.startsWith(PREFIX)) return null
            val (origin, own) = alias.removePrefix(PREFIX).split('|', limit = 2)
            val (address, version) = origin.split('@', limit = 2)
            return ContentOrigin(
                CatalogId(address.substringBeforeLast('/'), CatalogKey.of(address.substringAfterLast('/')), tenant),
                version.ifEmpty { null },
                own.ifEmpty { null },
            )
        }
    }
}

/** A stencil's content of [catalog] at [version] (null for a draft), its fonts and images saying so ([ContentOrigin]). */
fun TemplateDocument.writtenIn(catalog: CatalogId, version: String?, objectMapper: ObjectMapper): TemplateDocument {
    val document = objectMapper.valueToTree<JsonNode>(this)
    val sites = ResourceReferenceSites.scan(document).filter { it.kind == ReferenceSiteKind.FONT_FAMILY || it.kind == ReferenceSiteKind.IMAGE_ASSET }
    if (sites.isEmpty()) return this
    sites.forEach { it.setCatalogKey(ContentOrigin(catalog, version, it.catalogKey).encoded()) }
    return objectMapper.treeToValue(document, TemplateDocument::class.java)
}

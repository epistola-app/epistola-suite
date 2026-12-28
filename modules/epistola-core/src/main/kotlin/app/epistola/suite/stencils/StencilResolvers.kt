// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.stencils

import app.epistola.catalog.protocol.StencilResource
import app.epistola.suite.catalog.CatalogReferences
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.dependencies.DraftDependencyView
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.ContentVersions
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.DataContractResolver
import app.epistola.suite.generation.writtenIn
import app.epistola.suite.stencils.model.StencilInstances
import app.epistola.suite.templates.model.TemplateDocument
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * Where a stencil instance finds its stencil when it is not rendered from a release: the working
 * copies of the tenant's stencils, for the editor, previews of the working copy, and checks.
 *
 * Each resolver reads a stencil once and remembers it, so expanding a document with many instances
 * costs one query per distinct stencil. A resolver is meant for one operation; it does not see
 * changes made after it read a stencil.
 */
@Component
class StencilResolvers(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
    private val references: CatalogReferences,
    private val contracts: DataContractResolver,
) {
    /**
     * [document], of version [at] of its catalog, with its stencil instances expanded from the working
     * copies, for the editor. An instance that does not fit stays as the expansion leaves it, so the
     * author can fix it; publishing refuses it.
     */
    fun expandWithWorkingCopies(at: ContentVersion, document: TemplateDocument, dependencies: DraftDependencyView? = null): TemplateDocument = expand(at, document, dependencies, forRendering = false)

    /** [expandWithWorkingCopies] for rendering: the fonts and images of a stencil say where it is of ([app.epistola.suite.generation.ContentOrigin]). */
    fun expandForRendering(at: ContentVersion, document: TemplateDocument, dependencies: DraftDependencyView): TemplateDocument = expand(at, document, dependencies, forRendering = true)

    private fun expand(at: ContentVersion, document: TemplateDocument, dependencies: DraftDependencyView?, forRendering: Boolean): TemplateDocument = StencilInstances.expand(document, at.catalog.address, workingCopies(at, dependencies ?: DraftDependencyView.live(at.catalog, references), forRendering)).document

    /**
     * Stencils as [dependencies] says version [at] reads them: its own catalog's in [at], another
     * catalog's from the release it pins or the draft it names, else from that catalog's next version,
     * each reference resolved from the catalog, and the release, of the content it is in
     * ([DraftDependencyView.named]). Catalogs are named by address.
     */
    fun workingCopies(at: ContentVersion, dependencies: DraftDependencyView, forRendering: Boolean = false): StencilInstances.Resolver {
        val cache = mutableMapOf<Pair<String, DraftDependencyView.Named>, StencilInstances.Content?>()
        val origins = mutableMapOf(at.catalog.address to DraftDependencyView.Named(at.catalog, release = null))
        return StencilInstances.Resolver { stencilKey, alias, from ->
            val (catalog, release) = origins[from] ?: DraftDependencyView.Named(CatalogId.of(from, dependencies.ownCatalog.tenantId), release = null)
            val named = dependencies.named(catalog, release?.version, alias) ?: return@Resolver null
            val origin = named.catalog.address + named.release?.let { "@${it.version}" }.orEmpty()
            origins[origin] = named
            cache.getOrPut(stencilKey to named) {
                load(at, named, stencilKey, dependencies)?.let { content ->
                    content.copy(document = if (forRendering) content.document.writtenIn(named.catalog, named.release?.version, objectMapper) else content.document, origin = origin)
                }
            }
        }
    }

    private fun load(at: ContentVersion, named: DraftDependencyView.Named, stencilKey: String, dependencies: DraftDependencyView): StencilInstances.Content? {
        val catalog = named.catalog
        named.release?.let { release ->
            return (dependencies.released(release, "stencil", stencilKey) as? StencilResource)
                // Released with its own-catalog references relative: qualified, so they keep meaning its catalog when inlined.
                ?.let { stencil ->
                    // Its parameters as the release it is read from resolves them (ADR 0062 section 2).
                    val parameters = contracts.fieldsOf({ handle -> ContentVersions.release(handle, catalog, release.version)?.let { ContentVersion(catalog, it) } }, stencil.parameterSchema)
                    StencilInstances.Content(stencil.content.qualifiedIn(catalog.key.value, objectMapper), parameters, stencil.readsTemplateData, catalog.address)
                }
        }
        val draft = dependencies.draftOf(catalog)
        return jdbi.withHandle<StencilInstances.Content?, Exception> { handle ->
            // The draft it names, else [at] for its own catalog, else that catalog's next version.
            val version = when {
                draft != null -> ContentVersion(catalog, draft.versionId)
                catalog == at.catalog -> at
                else -> ContentVersion.next(handle, catalog)
            }
            read(handle, version, stencilKey)
        }
    }

    private fun read(handle: Handle, at: ContentVersion, stencilKey: String): StencilInstances.Content? = handle.createQuery(
        """
            SELECT s.content::text, s.parameter_schema::text, s.reads_template_data
            FROM version_stencils s
            WHERE s.tenant_key = :tenantKey AND s.version_id = :v AND s.id = :stencilKey
            """,
    )
        .bind("tenantKey", at.tenantKey)
        .bindVersion("v", at.versionId)
        .bind("stencilKey", stencilKey)
        .map { rs, _ ->
            @Suppress("UNCHECKED_CAST")
            StencilInstances.Content(
                // Stored in its released form; a draft renders with its own-catalog references
                // qualified, as it always has.
                document = objectMapper.readTree(rs.getString(1))
                    .also { app.epistola.suite.catalog.graph.ResourceReferenceSites.qualifyRelative(it, at.catalog.key.value) }
                    .let { objectMapper.treeToValue(it, TemplateDocument::class.java) },
                // Its parameters as [at] resolves them (ADR 0062 section 2).
                parameterSchema = contracts.fieldsOf(handle, at, rs.getString(2)?.let { objectMapper.readValue(it, Map::class.java) as Map<String, Any?> }),
                readsTemplateData = rs.getBoolean(3),
                catalog = at.catalog.address,
            )
        }
        .findOne()
        .orElse(null)
}

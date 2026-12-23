// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing

import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.inNextVersion
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.stencils.StencilStore
import db.migration.core.frozen.CanonicalJson
import db.migration.core.frozen.Envelopes
import db.migration.core.frozen.ReferenceWalker
import org.assertj.core.api.SoftAssertions
import org.jdbi.v3.core.Jdbi
import tools.jackson.databind.ObjectMapper

/**
 * Proves, for every stencil of [catalog]'s next version, that the 2.0 upgrade's conversion of
 * stencils to JSON storage (`V20261101000700`, [Envelopes.stencil]) converts a stencil's 1.x columns exactly as the suite now stores
 * it, both ways (ADR 0033, ADR 0035): the converted content has the content hash the suite stored it
 * under, the references it finds are the ones the suite indexed, and the one reader
 * ([StencilStore.fieldsOf]) reads from it what it reads from the stored content.
 */
object StencilStorageConversion {

    fun verify(jdbi: Jdbi, objectMapper: ObjectMapper, stencils: StencilStore, catalog: CatalogId) {
        val softly = SoftAssertions()
        var seen = 0
        jdbi.useHandle<Exception> { handle ->
            val stored = handle.createQuery(
                """
                SELECT s.id, r.content_hash, s.payload::text AS payload,
                       (SELECT string_agg(COALESCE(x.alias, '') || '/' || x.resource_type || '/' || x.resource_key, ',')
                        FROM resource_references x WHERE x.tenant_key = r.tenant_key AND x.content_hash = r.content_hash) AS refs
                FROM version_stencils s
                JOIN release_resources r ON r.tenant_key = s.tenant_key AND r.version_id = s.version_id AND r.resource_type = 'stencil' AND r.resource_key = s.id
                WHERE s.tenant_key = :t AND s.catalog_id = ${catalogAt("t", "c")} AND ${inNextVersion("s")}
                """,
            ).bind("t", catalog.tenantKey).bindCatalog("c", catalog)
                .map { rs, _ -> listOf(rs.getString("id"), rs.getString("content_hash"), rs.getString("payload"), rs.getString("refs").orEmpty().split(",").filter { it.isNotEmpty() }.sorted().joinToString(",")) }
                .list()
            for ((key, hash, payload, refs) in stored) {
                seen++
                val fields = stencils.fieldsOf(objectMapper.readTree(payload))
                // The columns as the suite kept them: tags, content and schema as JSONB.
                val converted = Envelopes.stencil(
                    key = key,
                    catalogKey = catalog.key.value,
                    name = fields.name,
                    description = fields.description,
                    tags = objectMapper.valueToTree(fields.tags),
                    content = objectMapper.readTree(objectMapper.writeValueAsString(fields.content)),
                    parameterSchema = fields.parameterSchema?.let { objectMapper.readTree(objectMapper.writeValueAsString(it)) },
                    readsTemplateData = fields.readsTemplateData,
                )
                softly.assertThat(CanonicalJson.contentHash(CanonicalJson.canonical(converted))).`as`("content hash of stencil $key").isEqualTo(hash)
                // A 1.x stencil cannot name a data type (contract ADR 0009, after 2.0), so the frozen walker
                // knows none; a data type the suite indexed for one is left out of the comparison.
                softly.assertThat(ReferenceWalker.references(converted).map { "${it.alias.orEmpty()}/${it.type}/${it.key}" }.sorted().joinToString(","))
                    .`as`("references of stencil $key").isEqualTo(refs.split(",").filter { it.isNotEmpty() && "/dataType/" !in it }.joinToString(","))
                softly.assertThat(stencils.fieldsOf(objectMapper.readTree(objectMapper.writeValueAsString(converted)))).`as`("stencil $key read from what the migration stores").isEqualTo(fields)
            }
        }
        softly.assertThat(seen).`as`("stencils checked").isPositive()
        softly.assertAll()
    }
}

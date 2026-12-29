// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.schema.ExampleReferences
import app.epistola.catalog.schema.LocatedExampleReference
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.merge.MergeReferences
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.revisions.StoredContent
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Handle
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * What takes values from a data type's examples (contract ADR 0009 part 1a). The reference index
 * names the data type, not the example, so removing one example is judged here: the draft's other
 * resources, which would no longer resolve. Another catalog keeps the release it uses, and is judged
 * when it is released with a newer one ([ReleaseDataTypeCheck]).
 */
@Component
class DataTypeExampleUse(private val store: DataTypeStore, private val objectMapper: ObjectMapper) {
    /** Refuses leaving out an example of data type [id] of draft [at] that another resource of it takes, when only [kept] stay. */
    fun requireKept(handle: Handle, at: ContentVersion, id: DataTypeId, kept: Set<String>) {
        val removed = store.get(handle, at, id)?.dataExamples.orEmpty().map { it.key }.toSet() - kept
        if (removed.isEmpty()) return
        val (example, users) = usersOf(handle, at, id).filterKeys { it in removed }.entries.minByOrNull { it.key } ?: return
        throw ValidationException(
            field = "dataExamples",
            message = "example '$example' cannot be removed: ${users.joinToString()} takes its value from it",
            code = ValidationCode.DATA_EXAMPLE_MISSING,
        )
    }

    /** The other resources of version [at] that take a value from an example of [id], by the example's key. */
    private fun usersOf(handle: Handle, at: ContentVersion, id: DataTypeId): Map<String, List<String>> = handle.createQuery(
        """
        SELECT r.resource_type, r.resource_key, c.payload::text AS payload
        FROM release_wire_resources r
        JOIN resource_contents c ON c.tenant_key = r.tenant_key AND c.content_hash = r.content_hash
        WHERE r.tenant_key = :t AND r.version_id = :v AND NOT (r.resource_type = 'dataType' AND r.resource_key = :key)
          AND EXISTS (
              SELECT 1 FROM resource_references x
              WHERE x.tenant_key = r.tenant_key AND x.content_hash = r.content_hash
                AND x.alias IS NULL AND x.resource_type = 'dataType' AND x.resource_key = :key
          )
        ORDER BY r.resource_type, r.resource_key
        """,
    )
        .bind("t", at.tenantKey)
        .bindVersion("v", at.versionId)
        .bind("key", id.key.value)
        .map { rs, _ -> "${MergeReferences.word(rs.getString("resource_type"))} '${rs.getString("resource_key")}'" to objectMapper.readTree(rs.getString("payload")) }
        .list()
        .flatMap { (user, payload) ->
            val examples = objectMapper.convertValue(StoredContent.resourceOf(payload).get("dataExamples"), Any::class.java)
            ExampleReferences.find(examples).mapNotNull { (it as? LocatedExampleReference.Valid)?.reference }
                .filter { it.alias == null && it.key == id.key.value }
                .map { it.exampleKey to user }
        }
        .distinct()
        .groupBy({ it.first }, { it.second })
}

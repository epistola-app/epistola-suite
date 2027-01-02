// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.catalog.protocol.DataTypeResource
import app.epistola.catalog.protocol.TemplateResource
import app.epistola.catalog.schema.DataContracts
import app.epistola.catalog.schema.ExampleReference
import app.epistola.catalog.schema.ExampleReferences
import app.epistola.catalog.schema.LocatedExampleReference
import app.epistola.suite.catalog.CatalogContent
import app.epistola.suite.catalog.bindVersion
import app.epistola.suite.catalog.merge.MergeReferences
import app.epistola.suite.catalog.merge.MergeResultCheck
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.revisions.DraftResources
import app.epistola.suite.catalog.revisions.StoredContent
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.validation.SchemaExpansion
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Handle
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * What takes values from a data type's examples (contract ADR 0009 part 1a). The reference index
 * names the data type, not the example, so removing one example is judged here: the draft's other
 * resources, which would no longer resolve; a merge that leaves one out is judged the same way.
 * Another catalog keeps the release it uses, and is judged when it is released with a newer one
 * ([ReleaseDataTypeCheck]).
 */
@Component
class DataTypeExampleUse(private val store: DataTypeStore, private val scopes: DataTypeScopes, private val objectMapper: ObjectMapper) : MergeResultCheck {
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

    /**
     * Holds the data types of draft [at] whose examples [data], examples about to be saved, take
     * values from: one being changed now is waited for, and one changed after this waits for the save
     * and finds it ([requireKept]).
     */
    fun holdTaken(handle: Handle, at: ContentVersion, data: List<Any?>) {
        val keys = data.flatMap(::takenBy).map { it.key }.distinct()
        if (keys.isNotEmpty()) DraftResources.holdUnchanged(handle, at, DataTypeStore.DATA_TYPE, keys)
    }

    /**
     * [holdTaken] for saving data type [id] with [examples], null for those it has: its own row is locked
     * with them, all in the order of their keys, so two data types that take examples of each other do not
     * each wait for what the other holds. The revision of [id]; null when the draft has none.
     */
    fun lockWithTaken(handle: Handle, at: ContentVersion, id: DataTypeId, examples: List<DataTypeExampleEntry>?): Long? {
        val key = id.key.value
        val saved = examples ?: store.get(handle, at, id)?.dataExamples.orEmpty()
        val taken = saved.map { it.data }.flatMap(::takenBy).map { it.key }.distinct() - key
        fun hold(keys: List<String>) {
            if (keys.isNotEmpty()) DraftResources.holdUnchanged(handle, at, DataTypeStore.DATA_TYPE, keys)
        }
        hold(taken.filter { it < key })
        val revision = DraftResources.lockRevision(handle, at, DataTypeStore.DATA_TYPE, key) ?: return null
        hold(taken.filter { it > key })
        return revision
    }

    override fun hold(handle: Handle, at: ContentVersion, content: CatalogContent) = holdTaken(handle, at, taking(content).flatMap { it.data })

    /**
     * The examples of [content] that do not resolve in draft [at]: one that is not there, in a data type
     * of its own or of the release a dependency names, a circle, or more than an example may become.
     */
    override fun problems(handle: Handle, at: ContentVersion, content: CatalogContent): Set<String> {
        val taking = taking(content)
        if (taking.isEmpty()) return emptySet()
        val scope = scopes.of(handle, at)
        return taking.flatMapTo(linkedSetOf()) { (user, data) ->
            // Before resolving them, which follows references without a limit.
            if (!SchemaExpansion.examplesFit(data, scope)) {
                listOf("$user: ${SchemaExpansion.EXAMPLE_REFUSAL}")
            } else {
                data.flatMap { DataContracts.resolveExample(it, scope).findings }.map { "an example of $user would no longer resolve: ${it.message}" }
            }
        }
    }

    /** A resource whose examples take values from others: how a message names it, and those examples' data. */
    private data class Taking(val user: String, val data: List<Any?>)

    private fun taking(content: CatalogContent): List<Taking> = content.resourceDetails.toSortedMap().values.mapNotNull { detail ->
        val examples = when (val resource = detail.resource) {
            is TemplateResource -> resource.dataExamples.orEmpty().map { it.data }
            is DataTypeResource -> resource.dataExamples.orEmpty().map { it.data }
            else -> emptyList()
        }.filter { ExampleReferences.find(it).isNotEmpty() }
        if (examples.isEmpty()) null else Taking("${MergeReferences.word(detail.resource.type)} '${detail.resource.key}'", examples)
    }

    /** The examples of the own catalog's data types [data] takes values from. */
    private fun takenBy(data: Any?): List<ExampleReference> = ExampleReferences.find(data).mapNotNull { (it as? LocatedExampleReference.Valid)?.reference }.filter { it.alias == null }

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
            takenBy(examples).filter { it.key == id.key.value }
                .map { it.exampleKey to user }
        }
        .distinct()
        .groupBy({ it.first }, { it.second })
}

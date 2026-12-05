// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.schema.DataContracts
import app.epistola.catalog.schema.SchemaFinding
import app.epistola.catalog.schema.SchemaReferences
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.templates.validation.BundledSchema
import app.epistola.suite.templates.validation.FieldView
import app.epistola.suite.templates.validation.ResolvedContract
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * Resolves a stored data contract or parameter schema into the forms it is used in (ADR 0061
 * sections 1 and 2), through the contract module, so the suite, Exchange and the editor read a
 * contract alike: each data type it includes is looked up in the version [ContentVersion] that holds
 * the contract, one of another catalog in the release that version's declarations pin.
 *
 * A contract that includes no data type is used as it is stored, read nowhere: every contract written
 * before data types existed costs what it cost before.
 */
@Component
class DataContractResolver(
    private val jdbi: Jdbi,
    private val scopes: DataTypeScopes,
    private val objectMapper: ObjectMapper,
) {
    /** [stored] resolved in version [at]. */
    fun resolve(at: ContentVersion, stored: ObjectNode): ContractResolution = if (includesDataType(stored)) {
        jdbi.withHandle<ContractResolution, Exception> { handle -> bundle(handle, at, stored) }
    } else {
        ContractResolution.Resolved(ResolvedContract(BundledSchema(stored), FieldView(stored)))
    }

    /** [stored] resolved in version [at], reading on [handle]. */
    fun resolve(handle: Handle, at: ContentVersion, stored: ObjectNode): ContractResolution = if (includesDataType(stored)) {
        bundle(handle, at, stored)
    } else {
        ContractResolution.Resolved(ResolvedContract(BundledSchema(stored), FieldView(stored)))
    }

    private fun bundle(handle: Handle, at: ContentVersion, stored: ObjectNode): ContractResolution {
        @Suppress("UNCHECKED_CAST")
        val schema = objectMapper.convertValue(stored, Map::class.java) as Map<String, Any?>
        val scope = scopes.of(handle, at)
        val bundled = DataContracts.bundle(schema, scope)
        val result = bundled.schema ?: return ContractResolution.Unresolved(bundled.findings, bundled.unavailable)
        return ContractResolution.Resolved(
            ResolvedContract(
                BundledSchema(objectMapper.valueToTree(result)),
                FieldView(objectMapper.valueToTree(DataContracts.fieldView(schema, scope))),
            ),
        )
    }

    private fun includesDataType(node: JsonNode): Boolean = when {
        node.isObject -> node.properties().any { (name, value) ->
            (name == "\$ref" && value.isString && value.asString().startsWith(SchemaReferences.DATA_TYPE_PREFIX)) || includesDataType(value)
        }

        node.isArray -> node.any(::includesDataType)

        else -> false
    }
}

/** What resolving a contract gives: the contract, or why it cannot be used. */
sealed interface ContractResolution {
    data class Resolved(val contract: ResolvedContract) : ContractResolution

    /**
     * The contract names what cannot be resolved: [findings] (a data type that is not there, a
     * cycle), or [unavailable], references whose catalog's content is not at hand (a pinned release
     * whose content was not kept).
     */
    data class Unresolved(val findings: List<SchemaFinding>, val unavailable: List<String>) : ContractResolution

    /** The resolved contract. @throws ValidationException naming the first reason it cannot be used. */
    fun orThrow(): ResolvedContract = when (this) {
        is Resolved -> contract

        is Unresolved -> throw findings.firstOrNull()?.let { finding ->
            ValidationException(
                field = "dataModel${finding.pointer}",
                message = "The data contract cannot be resolved: ${finding.message}",
                code = ValidationCode.entries.firstOrNull { it.wire == finding.code } ?: ValidationCode.GENERIC,
            )
        } ?: ValidationException(
            field = "dataModel",
            message = "The data contract cannot be resolved: the content of ${unavailable.joinToString(", ")} is not at hand",
        )
    }
}

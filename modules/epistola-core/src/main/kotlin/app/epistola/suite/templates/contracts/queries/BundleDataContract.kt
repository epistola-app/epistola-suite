// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ReleaseReadable
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.ContractResolution
import app.epistola.suite.datatypes.DataContractResolver
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * The template's data contract as one self-contained JSON Schema (contract `getTemplateDataContract`,
 * ADR 0009 part 8): every data type it reaches copied into `$defs`. A contract that includes no data
 * type is returned as stored, and a template without one as `{}`, which accepts any data. Null when
 * there is no such template.
 */
data class BundleDataContract(
    val templateId: TemplateId,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
) : ReleaseReadable,
    Query<BundledDataContract?>,
    RequiresPermission {
    override val permission = Permission.TEMPLATE_VIEW
    override val tenantKey: TenantKey get() = templateId.tenantKey
}

/** A template's bundled data contract, or why it cannot be bundled. */
sealed interface BundledDataContract {
    data class Bundled(val schema: ObjectNode) : BundledDataContract

    /** The contract names a data type the version cannot resolve, which only a draft can hold; [reason] says which. */
    data class Unresolved(val reason: String) : BundledDataContract
}

@Component
class BundleDataContractHandler(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
    private val resolver: DataContractResolver,
) : QueryHandler<BundleDataContract, BundledDataContract?> {
    override fun handle(query: BundleDataContract): BundledDataContract? = jdbi.withHandle<BundledDataContract?, Exception> { handle ->
        val at = handle.versionOf(query.templateId.catalogId, query)
        val stored = readDataContract(handle, objectMapper, at, query.templateId) ?: return@withHandle null
        val dataModel = stored.dataModel ?: return@withHandle BundledDataContract.Bundled(objectMapper.createObjectNode())
        when (val resolution = resolver.resolve(handle, at, dataModel, stored.checkFormats)) {
            is ContractResolution.Resolved -> BundledDataContract.Bundled(resolution.contract.schema.node)

            is ContractResolution.Unresolved -> BundledDataContract.Unresolved(
                resolution.findings.firstOrNull()?.let { "${it.message} (at ${it.pointer.ifEmpty { "/" }})" }
                    ?: "the content of ${resolution.unavailable.joinToString(", ")} is not at hand",
            )
        }
    }
}

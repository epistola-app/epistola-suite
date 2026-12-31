// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.suite.catalog.CatalogContent
import app.epistola.suite.catalog.ResourceExpansion
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.ReceivedReleaseCheck
import app.epistola.suite.validation.SchemaExpansion
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * Refuses a received release with a contract, parameter schema or data type that becomes too large
 * when the data types it takes from other catalogs are followed ([SchemaExpansion]). Every render of
 * it would be refused, so it is said when it arrives. Releasing refuses such content too
 * ([ReleaseDataTypeCheck]), so only an archive made another way has it.
 */
@Component
class ReceivedDataTypeCheck(
    private val jdbi: Jdbi,
    private val scopes: DataTypeScopes,
) : ReceivedReleaseCheck {
    override fun requireSatisfied(at: ContentVersion, content: CatalogContent) {
        val findings = jdbi.withHandle<_, Exception> { handle ->
            val scope = scopes.of(handle, at)
            content.resourceDetails.toSortedMap().flatMap { (name, detail) -> ResourceExpansion.findings(detail.resource, scope, name) }
        }
        val first = findings.firstOrNull() ?: return
        throw ValidationException(
            field = "resources",
            message = "Cannot import ${at.catalog.key.value}: " + findings.joinToString("; ") { "${it.path}: ${it.message}" },
            code = ValidationCode.entries.firstOrNull { it.wire == first.code } ?: ValidationCode.GENERIC,
        )
    }
}

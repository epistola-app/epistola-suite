// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextResource
import app.epistola.catalog.validation.CatalogValidationFinding
import app.epistola.suite.catalog.CatalogContent
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.ReleaseCheck
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * The release check for standard texts (ADR 0059, "What is checked"): every text in the content being
 * released passes what saving it checks ([TextChecks]), against the data types as the draft now
 * resolves them, those of the catalogs it declares included. It does not see whether an expression
 * still finds what it reads: an expression is free JSONata, and one that reads a field its data type
 * no longer has gives nothing, so a letter that needs the value is refused when it is sent in.
 *
 * Every text and every problem is named at once: one changed field can leave many texts behind, and
 * they are mended in one round, not one refused release at a time.
 */
@Component
class ReleaseTextCheck(
    private val jdbi: Jdbi,
    private val checks: TextChecks,
) : ReleaseCheck {
    override fun requireSatisfied(at: ContentVersion, content: CatalogContent) {
        val texts = content.resourceDetails.values.mapNotNull { it.resource as? TextResource }
        if (texts.isEmpty()) return
        val problems = jdbi.withHandle<List<Pair<String, CatalogValidationFinding>>, Exception> { handle ->
            texts.sortedBy { it.key }.flatMap { text -> checks.problems(handle, at, text).map { text.key to it } }
        }
        if (problems.isEmpty()) return
        throw ValidationException(
            field = "resources",
            message = "Cannot release ${at.catalog.key.value}: " + problems.joinToString("; ") { (key, finding) -> "Text '$key': ${finding.message}" },
            code = checks.codeOf(problems.first().second),
        )
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts.queries

import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker
import app.epistola.suite.templates.contracts.SchemaCompatibilityChecker.BreakingChange
import org.springframework.stereotype.Component
import tools.jackson.databind.node.ObjectNode

/**
 * What changing a data contract from [previous] to [next] would break, by [SchemaCompatibilityChecker]:
 * the rule a catalog release's number follows, so the contract editor's warning and the release
 * agree. A pure comparison of the two schemas given; null stands for no schema, and a contract
 * that had none has nothing to break.
 */
data class CheckSchemaCompatibility(
    override val tenantKey: TenantKey,
    val previous: ObjectNode?,
    val next: ObjectNode?,
) : Query<SchemaCompatibilityCheck>,
    RequiresPermission {
    override val permission = Permission.TEMPLATE_VIEW
}

/** @property breakingChanges what data valid under the previous schema the next one refuses; empty when nothing breaks. */
data class SchemaCompatibilityCheck(
    val breakingChanges: List<BreakingChange>,
)

@Component
class CheckSchemaCompatibilityHandler : QueryHandler<CheckSchemaCompatibility, SchemaCompatibilityCheck> {
    private val checker = SchemaCompatibilityChecker()

    override fun handle(query: CheckSchemaCompatibility): SchemaCompatibilityCheck = SchemaCompatibilityCheck(checker.checkCompatibility(query.previous, query.next).breakingChanges)
}

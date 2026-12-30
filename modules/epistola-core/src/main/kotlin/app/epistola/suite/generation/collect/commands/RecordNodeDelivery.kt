// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.commands

import app.epistola.suite.common.NotAudited
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * Remember the batch a consumer node is about to receive: the partitions it was read from and its
 * highest sequence. The node's next acknowledgement can only be about this batch
 * ([AcknowledgeGenerationResults]).
 *
 * Kept apart from the node's current assignment, which a `/ping` changes too without delivering
 * anything. The node is one [TouchConsumerNode] has registered; for another one nothing is stored,
 * and its acknowledgement is then ignored.
 *
 * Excluded from the audit trail as the other collect housekeeping is ([NotAudited]).
 */
data class RecordNodeDelivery(
    override val tenantKey: TenantKey,
    val consumerId: String,
    val nodeId: String,
    val partitions: Set<Int>,
    val upTo: Long,
) : Command<Unit>,
    RequiresPermission,
    NotAudited {
    override val permission get() = Permission.DOCUMENT_GENERATE
}

@Component
class RecordNodeDeliveryHandler(
    private val jdbi: Jdbi,
) : CommandHandler<RecordNodeDelivery, Unit> {

    override fun handle(command: RecordNodeDelivery) {
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate(
                """
                UPDATE consumer_node_assignments
                SET delivered_partitions = :partitions::int[],
                    delivered_up_to      = :upTo
                WHERE tenant_key = :tenantKey AND consumer_id = :consumerId AND node_id = :nodeId
                """,
            )
                .bind("tenantKey", command.tenantKey)
                .bind("consumerId", command.consumerId)
                .bind("nodeId", command.nodeId)
                .bindArray("partitions", Int::class.javaObjectType, *command.partitions.toTypedArray())
                .bind("upTo", command.upTo)
                .execute()
        }
    }
}

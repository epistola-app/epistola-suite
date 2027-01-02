// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.commands

import app.epistola.suite.common.NotAudited
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.generation.collect.CollectMetrics
import app.epistola.suite.generation.collect.domain.PartitionSet
import app.epistola.suite.generation.collect.domain.UnacknowledgedBatches
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * Remember the batch a consumer node is about to receive: the [partitions] it was read from and its
 * highest sequence, [upTo]. An acknowledgement may be about it until it is acknowledged in full
 * ([UnacknowledgedBatches]). It has to be committed before the batch is sent.
 *
 * Kept apart from the node's current assignment, which a `/ping` changes too without delivering
 * anything. The node is one [TouchConsumerNode] has registered. For another one this fails, and the
 * batch is not delivered: a batch that is not remembered can be mistaken for a later one.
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
    private val metrics: CollectMetrics,
) : CommandHandler<RecordNodeDelivery, Unit> {

    override fun handle(command: RecordNodeDelivery) {
        val again = jdbi.inTransaction<Boolean, Exception> { handle ->
            val store = UnacknowledgedBatchesStore(handle, command.tenantKey, command.consumerId, command.nodeId)
            val before = checkNotNull(store.lock()) { "Consumer node ${command.nodeId} is not registered" }
            val after = before.delivered(PartitionSet.of(command.partitions), command.upTo)
            if (after != before) store.write(after)
            before.batches.any { it.upTo == command.upTo }
        }
        metrics.delivered(again)
    }
}

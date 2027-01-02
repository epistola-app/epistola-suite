// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.commands

import app.epistola.suite.common.NotAudited
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.generation.collect.domain.PartitionAssignment
import app.epistola.suite.generation.collect.queries.FetchGenerationResults
import app.epistola.suite.generation.collect.queries.FetchResultsPage
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.mediator.SelfManagedTransaction
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.springframework.stereotype.Component

/**
 * One poll of the collect feed by one consumer node:
 *
 *  1. [TouchConsumerNode]: its heartbeat, and the partitions it has now;
 *  2. [AcknowledgeGenerationResults]: what it processed of a batch before this one;
 *  3. [FetchGenerationResults]: the next batch from its partitions;
 *  4. [RecordNodeDelivery]: what an acknowledgement can be about from now on. An empty batch is not
 *     recorded, since nothing in it can be acknowledged.
 *
 * Each step commits on its own ([SelfManagedTransaction]): the fetch can wait seconds for results
 * still being emitted, and one transaction would hold the node's heartbeat back and its cursors
 * locked all that time. Stopping between two steps is safe, and so are two polls of one node whose
 * steps mix: the worst that follows is that results are delivered again.
 *
 * Excluded from the audit trail as its steps are ([NotAudited]).
 */
data class CollectGenerationResults(
    override val tenantKey: TenantKey,
    val consumerId: String,
    val nodeId: String,
    /** What the node says it has processed; null when it has nothing to acknowledge. */
    val acknowledgeUpTo: Long?,
    val limit: Int,
) : Command<CollectedResults>,
    RequiresPermission,
    SelfManagedTransaction,
    NotAudited {
    override val permission get() = Permission.DOCUMENT_GENERATE
}

/** The batch a poll delivers, and the partitions the node has. */
data class CollectedResults(
    val assignment: PartitionAssignment,
    val page: FetchResultsPage,
)

@Component
class CollectGenerationResultsHandler : CommandHandler<CollectGenerationResults, CollectedResults> {

    override fun handle(command: CollectGenerationResults): CollectedResults = with(command) {
        val assignment = TouchConsumerNode(tenantKey, consumerId, nodeId).execute()
        val partitions = assignment.mine.toSet()

        acknowledgeUpTo?.let { AcknowledgeGenerationResults(tenantKey, consumerId, nodeId, it).execute() }

        val page = FetchGenerationResults(tenantKey, consumerId, partitions, limit).query()
        page.lastSequence?.let { RecordNodeDelivery(tenantKey, consumerId, nodeId, page.partitions, it).execute() }

        CollectedResults(assignment, page)
    }
}

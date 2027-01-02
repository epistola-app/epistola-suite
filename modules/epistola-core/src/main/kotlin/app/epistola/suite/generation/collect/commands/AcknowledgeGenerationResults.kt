// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.commands

import app.epistola.suite.common.NotAudited
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.generation.collect.CollectMetrics
import app.epistola.suite.generation.collect.CollectMetrics.Acknowledgement
import app.epistola.suite.generation.collect.domain.PartitionSet
import app.epistola.suite.generation.collect.domain.UnacknowledgedBatches
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * Apply a consumer node's acknowledgement: it has processed a batch it was given up to
 * [acknowledgeUpTo].
 *
 * Sequences are global, so the number does not say which partitions it is about, and a partition the
 * node has taken over since may hold results below it that the node never received (#1610).
 * [UnacknowledgedBatches] decides what it covers, from the batches the consumer's nodes were given
 * ([RecordNodeDelivery]).
 *
 * It counts once, for a result that is not acknowledged yet, and is ignored otherwise. Clients repeat
 * their last acknowledgement on every poll, also after they failed to handle a newer batch.
 *
 * This is high-frequency transport housekeeping rather than a user/domain action,
 * so it is excluded from the audit trail via [NotAudited].
 */
data class AcknowledgeGenerationResults(
    val tenantId: TenantKey,
    val consumerId: String,
    val nodeId: String,
    val acknowledgeUpTo: Long,
) : Command<Unit>,
    RequiresPermission,
    NotAudited {
    override val permission get() = Permission.DOCUMENT_GENERATE
    override val tenantKey get() = tenantId
}

@Component
class AcknowledgeGenerationResultsHandler(
    private val jdbi: Jdbi,
    private val metrics: CollectMetrics,
) : CommandHandler<AcknowledgeGenerationResults, Unit> {

    override fun handle(command: AcknowledgeGenerationResults) {
        if (command.acknowledgeUpTo <= 0L) return
        val outcome = jdbi.inTransaction<Acknowledgement, Exception> { handle -> acknowledge(handle, command) }
        metrics.acknowledged(outcome)
    }

    private fun acknowledge(handle: Handle, command: AcknowledgeGenerationResults): Acknowledgement {
        // Most polls end here, having written and locked nothing: the client repeats its last one.
        ignored(named(handle, command))?.let { return it }

        val store = UnacknowledgedBatchesStore(handle, command.tenantId, command.consumerId, command.nodeId)
        val batches = store.lock() ?: UnacknowledgedBatches()
        // Before the next check: a batch acknowledged by another node since is missing here only when
        // that check sees it.
        val others = store.others(command.acknowledgeUpTo)
        // Again, now that no other poll of the node is at it: the same acknowledgement may just have
        // been applied, and the batch it was about is then no longer among these.
        val named = named(handle, command)
        ignored(named)?.let { return it }
        val (covered, remaining, complete) = batches.acknowledge(command.acknowledgeUpTo, named!!.partition, others)
        advance(handle, command, covered)
        if (remaining != batches) store.write(remaining)
        return if (complete) Acknowledgement.APPLIED else Acknowledgement.PARTIAL
    }

    /** Why an acknowledgement of [named] has nothing to do, or null when it has. */
    private fun ignored(named: Named?): Acknowledgement? = when {
        named == null -> Acknowledgement.UNKNOWN
        named.acknowledged -> Acknowledgement.REPEATED
        else -> null
    }

    /** The result an acknowledgement names. */
    private data class Named(val partition: Int, val acknowledged: Boolean)

    // By sequence first: with the tenant in the same condition, Postgres may look among all of the
    // tenant's results instead, as it does in a month that has no statistics yet.
    private fun named(handle: Handle, command: AcknowledgeGenerationResults): Named? = handle.createQuery(
        """
        WITH named AS MATERIALIZED (
            SELECT sequence, partition, tenant_key FROM generation_results WHERE sequence = :seq
        )
        SELECT named.partition,
               EXISTS (
                   SELECT 1 FROM consumer_partition_cursors c
                   WHERE c.tenant_key = named.tenant_key AND c.consumer_id = :consumerId AND c.partition = named.partition
                     AND c.last_acked_sequence >= named.sequence
               ) AS acknowledged
        FROM named
        WHERE named.tenant_key = :tenantKey
        """,
    )
        .bind("tenantKey", command.tenantId)
        .bind("consumerId", command.consumerId)
        .bind("seq", command.acknowledgeUpTo)
        .map { rs, _ -> Named(rs.getInt("partition"), rs.getBoolean("acknowledged")) }
        .findOne()
        .orElse(null)

    private fun advance(handle: Handle, command: AcknowledgeGenerationResults, covered: PartitionSet) {
        // GREATEST guarantees we never go backwards even if two callers race; ORDER BY makes two
        // nodes acknowledging the same partitions lock their cursors in the same order.
        handle.createUpdate(
            """
            INSERT INTO consumer_partition_cursors (tenant_key, consumer_id, partition, last_acked_sequence, updated_at)
            SELECT :tenantKey, :consumerId, p, :seq, NOW()
            FROM unnest(:partitions::int[]) AS p
            ORDER BY p
            ON CONFLICT (tenant_key, consumer_id, partition) DO UPDATE
            SET last_acked_sequence = GREATEST(consumer_partition_cursors.last_acked_sequence, EXCLUDED.last_acked_sequence),
                updated_at = NOW()
            """,
        )
            .bind("tenantKey", command.tenantId)
            .bind("consumerId", command.consumerId)
            .bindArray("partitions", Int::class.javaObjectType, *covered.toList().toTypedArray())
            .bind("seq", command.acknowledgeUpTo)
            .execute()
    }
}

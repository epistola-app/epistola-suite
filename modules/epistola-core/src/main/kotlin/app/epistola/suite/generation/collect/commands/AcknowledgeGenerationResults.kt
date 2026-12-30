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
 * Apply a consumer node's acknowledgement: everything up to [acknowledgeUpTo] in the last batch it
 * was given ([RecordNodeDelivery]) has been processed.
 *
 * Sequences are global, so the number alone does not say which partitions it is about. It covers the
 * partitions of that batch, whether or not the node still has them, and no others: a partition taken
 * over since may hold results below it that the node never received (#1610).
 *
 * It counts only when it is the sequence of a result in that batch that is not acknowledged yet, and
 * is ignored otherwise. Clients repeat their last acknowledgement on every poll, also after they
 * failed to handle a newer batch; a repeated one names a result already below its partition's cursor.
 * An ignored acknowledgement costs at most a second delivery, an over-applied one loses a result.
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
) : CommandHandler<AcknowledgeGenerationResults, Unit> {

    override fun handle(command: AcknowledgeGenerationResults) {
        if (command.acknowledgeUpTo <= 0L) return
        // GREATEST guarantees we never go backwards even if two callers race; ORDER BY makes two
        // nodes acknowledging the same partitions lock their cursors in the same order.
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate(
                """
                WITH acknowledged AS (
                    SELECT n.delivered_partitions
                    FROM consumer_node_assignments n
                    JOIN generation_results r
                      ON r.partition = ANY (n.delivered_partitions)
                     AND r.sequence = :seq
                     AND r.tenant_key = n.tenant_key
                    LEFT JOIN consumer_partition_cursors c
                      ON c.tenant_key = n.tenant_key AND c.consumer_id = n.consumer_id AND c.partition = r.partition
                    WHERE n.tenant_key = :tenantKey
                      AND n.consumer_id = :consumerId
                      AND n.node_id = :nodeId
                      AND n.delivered_up_to >= :seq
                      AND COALESCE(c.last_acked_sequence, 0) < :seq
                )
                INSERT INTO consumer_partition_cursors (tenant_key, consumer_id, partition, last_acked_sequence, updated_at)
                SELECT :tenantKey, :consumerId, p, :seq, NOW()
                FROM acknowledged, unnest(delivered_partitions) AS p
                ORDER BY p
                ON CONFLICT (tenant_key, consumer_id, partition) DO UPDATE
                SET last_acked_sequence = GREATEST(consumer_partition_cursors.last_acked_sequence, EXCLUDED.last_acked_sequence),
                    updated_at = NOW()
                """,
            )
                .bind("tenantKey", command.tenantId)
                .bind("consumerId", command.consumerId)
                .bind("nodeId", command.nodeId)
                .bind("seq", command.acknowledgeUpTo)
                .execute()
        }
    }
}

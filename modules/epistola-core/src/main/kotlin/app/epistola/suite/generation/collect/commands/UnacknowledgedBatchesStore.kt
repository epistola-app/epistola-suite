// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.commands

import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.generation.collect.domain.PartitionSet
import app.epistola.suite.generation.collect.domain.UnacknowledgedBatches
import org.jdbi.v3.core.Handle

/** A consumer node's [UnacknowledgedBatches], on its row in `consumer_node_assignments`. */
internal class UnacknowledgedBatchesStore(
    private val handle: Handle,
    private val tenantKey: TenantKey,
    private val consumerId: String,
    private val nodeId: String,
) {
    /**
     * The node's batches, locked until the transaction ends, since what is written follows from what
     * was read. Null when [TouchConsumerNode] has not registered the node.
     */
    fun lock(): UnacknowledgedBatches? = handle.createQuery(
        """
        SELECT unacknowledged_partitions, unacknowledged_up_to,
               GREATEST(
                   forgotten_up_to,
                   (SELECT after_sequence FROM collect_history_starts WHERE tenant_key = :tenantKey),
                   0
               ) AS forgotten_up_to
        FROM consumer_node_assignments
        WHERE tenant_key = :tenantKey AND consumer_id = :consumerId AND node_id = :nodeId
        FOR UPDATE OF consumer_node_assignments
        """,
    )
        .bind("tenantKey", tenantKey)
        .bind("consumerId", consumerId)
        .bind("nodeId", nodeId)
        .map { rs, _ ->
            val partitions = longs(rs.getArray("unacknowledged_partitions"))
            val upTo = longs(rs.getArray("unacknowledged_up_to"))
            UnacknowledgedBatches(
                batches = partitions.zip(upTo) { bits, last -> UnacknowledgedBatches.Batch(PartitionSet(bits), last) },
                forgottenUpTo = rs.getLong("forgotten_up_to"),
            )
        }
        .findOne()
        .orElse(null)

    fun write(batches: UnacknowledgedBatches) {
        handle.createUpdate(
            """
            UPDATE consumer_node_assignments
            SET unacknowledged_partitions = :partitions::bigint[],
                unacknowledged_up_to      = :upTo::bigint[],
                forgotten_up_to           = :forgottenUpTo
            WHERE tenant_key = :tenantKey AND consumer_id = :consumerId AND node_id = :nodeId
            """,
        )
            .bind("tenantKey", tenantKey)
            .bind("consumerId", consumerId)
            .bind("nodeId", nodeId)
            .bindArray("partitions", Long::class.javaObjectType, *batches.batches.map { it.partitions.bits }.toTypedArray())
            .bindArray("upTo", Long::class.javaObjectType, *batches.batches.map { it.upTo }.toTypedArray())
            .bind("forgottenUpTo", batches.forgottenUpTo)
            .execute()
    }

    private fun longs(array: java.sql.Array?): List<Long> = (array?.array as? Array<*>).orEmpty().map { (it as Number).toLong() }
}

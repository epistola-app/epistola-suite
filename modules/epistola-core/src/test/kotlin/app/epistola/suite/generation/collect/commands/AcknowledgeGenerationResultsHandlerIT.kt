// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.commands

import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.generation.collect.CollectMetrics
import app.epistola.suite.generation.collect.domain.UnacknowledgedBatches
import app.epistola.suite.generation.collect.emitResult
import app.epistola.suite.mediator.execute
import app.epistola.suite.testing.IntegrationTestBase
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.statement.SqlLogger
import org.jdbi.v3.core.statement.SqlStatements
import org.jdbi.v3.core.statement.StatementContext
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Which cursors an acknowledgement moves (#1610). The rule is `UnacknowledgedBatches`, with its own
 * tests; these are about the result it names, what is stored, and what is counted.
 */
class AcknowledgeGenerationResultsHandlerIT : IntegrationTestBase() {

    @Autowired
    private lateinit var jdbi: Jdbi

    private fun tenant() = TenantKey.of("t-${UUID.randomUUID().toString().take(8)}")
    private fun consumerId() = "cons-${UUID.randomUUID()}"

    @Test
    fun `advances the cursor of every partition in the node's last batch`() {
        val t = tenant()
        val c = consumerId()
        val last = emit(t, partition = 7)

        delivered(t, c, NODE, setOf(0, 7, 33), upTo = last)
        acknowledge(t, c, NODE, last)

        assertThat(cursorsFor(t, c, setOf(0, 7, 33, 1))).isEqualTo(mapOf(0 to last, 7 to last, 33 to last, 1 to 0L))
    }

    @Test
    fun `part of a batch can be acknowledged, and then the rest`() {
        val t = tenant()
        val c = consumerId()
        val first = emit(t, partition = 0)
        val second = emit(t, partition = 0)

        delivered(t, c, NODE, setOf(0), upTo = second)
        acknowledge(t, c, NODE, first)
        assertThat(cursor(t, c, 0)).isEqualTo(first)

        acknowledge(t, c, NODE, second)
        assertThat(cursor(t, c, 0)).isEqualTo(second)
    }

    @Test
    fun `an ack repeated after a newer batch does not cover that batch`() {
        val t = tenant()
        val c = consumerId()
        emit(t, partition = 1)
        val own = emit(t, partition = 0)
        val newer = emit(t, partition = 1)
        delivered(t, c, NODE, setOf(0), upTo = own)
        acknowledge(t, c, NODE, own)

        // Partition 1 was taken over: the batch holds a result below the repeated ack and one above.
        delivered(t, c, NODE, setOf(0, 1), upTo = newer)
        acknowledge(t, c, NODE, own)

        assertThat(cursor(t, c, 1)).isEqualTo(0L)
        acknowledge(t, c, NODE, newer)
        assertThat(cursor(t, c, 1)).isEqualTo(newer)
    }

    @Test
    fun `an ack that can be about two batches covers what is in both`() {
        val t = tenant()
        val c = consumerId()
        val last = emit(t, partition = 63)
        delivered(t, c, NODE, setOf(3, 31, 63), upTo = last)
        delivered(t, c, NODE, setOf(31, 63), upTo = last)

        acknowledge(t, c, NODE, last)

        assertThat(cursorsFor(t, c, setOf(3, 31, 63))).isEqualTo(mapOf(3 to 0L, 31 to last, 63 to last))
    }

    @Test
    fun `an ack of a batch that is not known covers its own partition`() {
        val t = tenant()
        val c = consumerId()
        val given = emit(t, partition = 0)
        val unknown = emit(t, partition = 1)
        delivered(t, c, NODE, setOf(0, 1), upTo = given)
        withMediator { TouchConsumerNode(t, c, "just-joined").execute() }

        acknowledge(t, c, NODE, unknown)
        assertThat(cursorsFor(t, c, setOf(0, 1))).isEqualTo(mapOf(0 to 0L, 1 to unknown))

        val other = emit(t, partition = 2)
        acknowledge(t, c, "just-joined", other)
        assertThat(cursorsFor(t, c, setOf(0, 2))).isEqualTo(mapOf(0 to 0L, 2 to other))
        val another = emit(t, partition = 3)
        acknowledge(t, c, "never-seen", another)
        assertThat(cursorsFor(t, c, setOf(0, 3))).isEqualTo(mapOf(0 to 0L, 3 to another))
    }

    @Test
    fun `a batch too many is forgotten, and an ack that can be about it covers its own partition`() {
        val t = tenant()
        val c = consumerId()
        val last = emit(t, partition = 0)
        repeat(UnacknowledgedBatches.MAX_BATCHES + 1) { delivered(t, c, NODE, setOf(0, 1, 10 + it), upTo = last) }

        acknowledge(t, c, NODE, last)

        assertThat(cursorsFor(t, c, setOf(0, 1))).isEqualTo(mapOf(0 to last, 1 to 0L))
    }

    @Test
    fun `an ack that names no result of the tenant is ignored`() {
        val t = tenant()
        val c = consumerId()
        val otherTenants = emit(tenant(), partition = 0)
        val last = emit(t, partition = 0)
        delivered(t, c, NODE, setOf(0), upTo = last)

        for (none in listOf(otherTenants, 0L, -1L, Long.MAX_VALUE)) acknowledge(t, c, NODE, none)

        assertThat(cursor(t, c, 0)).isEqualTo(0L)
    }

    @Test
    fun `acks and deliveries are counted by what they did`() {
        val t = tenant()
        val c = consumerId()
        val first = emit(t, partition = 0)
        val second = emit(t, partition = 1)
        withMediator { TouchConsumerNode(t, c, NODE).execute() }
        // Its own registry: other tests count on the application's at the same time.
        val meters = SimpleMeterRegistry()
        val deliver = RecordNodeDeliveryHandler(jdbi, CollectMetrics(meters))
        val acknowledge = AcknowledgeGenerationResultsHandler(jdbi, CollectMetrics(meters))

        repeat(2) { deliver.handle(RecordNodeDelivery(t, c, NODE, setOf(0), first)) }
        for (sequence in listOf(first, first, second, Long.MAX_VALUE)) acknowledge.handle(AcknowledgeGenerationResults(t, c, NODE, sequence))

        fun counted(meter: String) = meters.find(meter).counters().associate { it.id.getTag("outcome") to it.count() }
        assertThat(counted(CollectMetrics.DELIVERIES)).isEqualTo(mapOf("new" to 1.0, "again" to 1.0))
        assertThat(counted(CollectMetrics.ACKNOWLEDGEMENTS)).isEqualTo(mapOf("applied" to 1.0, "repeated" to 1.0, "partial" to 1.0, "unknown" to 1.0))
    }

    @Test
    fun `the same ack twice at the same moment counts once`() {
        val t = tenant()
        val c = consumerId()
        val inOther = emit(t, partition = 1)
        val acknowledged = emit(t, partition = 0)
        delivered(t, c, NODE, setOf(0), upTo = acknowledged)
        // A later batch whose response was lost; nobody handled the result in partition 1.
        delivered(t, c, NODE, setOf(0, 1), upTo = emit(t, partition = 0))

        Executors.newFixedThreadPool(2).use { pool ->
            val acks = jdbi.inTransaction<List<Future<*>>, Exception> { holding ->
                // Both find the result not acknowledged, and then wait for the node.
                holding.execute("SELECT 1 FROM consumer_node_assignments WHERE tenant_key = ? FOR UPDATE", t)
                val acks = List(2) { pool.submit { acknowledge(t, c, NODE, acknowledged) } }
                awaitBlockedBy(holding, sessions = 2)
                acks
            }
            acks.forEach { it.get(30, TimeUnit.SECONDS) }
        }

        assertThat(inOther).isLessThan(acknowledged)
        assertThat(cursorsFor(t, c, setOf(0, 1))).isEqualTo(mapOf(0 to acknowledged, 1 to 0L))
    }

    /**
     * Two nodes send the same acknowledgement, of a batch the other was given. The other's is applied,
     * and its batch gone, between the two things this one reads once it has its node's lock.
     */
    @Test
    fun `an ack another node sends at the same moment does not widen this one`() {
        val t = tenant()
        val c = consumerId()
        val inOther = emit(t, partition = 1)
        val acknowledged = emit(t, partition = 0)
        delivered(t, c, "node-2", setOf(0), upTo = acknowledged)
        // Its response was lost; nobody handled the result in partition 1.
        delivered(t, c, NODE, setOf(0, 1), upTo = emit(t, partition = 0))

        Executors.newSingleThreadExecutor().use { pool ->
            betweenTheReadsUnderLock({ pool.submit { acknowledge(t, c, "node-2", acknowledged) }.get(30, TimeUnit.SECONDS) }) {
                acknowledge(t, c, NODE, acknowledged)
            }
        }

        assertThat(inOther).isLessThan(acknowledged)
        assertThat(cursorsFor(t, c, setOf(0, 1))).isEqualTo(mapOf(0 to acknowledged, 1 to 0L))
    }

    /** Run [block], and [meanwhile] before the second statement this thread executes after it locked a node. */
    private fun betweenTheReadsUnderLock(meanwhile: () -> Unit, block: () -> Unit) {
        val config = jdbi.getConfig(SqlStatements::class.java)
        val original = config.sqlLogger
        val thread = Thread.currentThread()
        var sinceLock = -1
        config.sqlLogger = object : SqlLogger {
            override fun logBeforeExecution(context: StatementContext) {
                if (Thread.currentThread() == thread) {
                    if (sinceLock >= 0) sinceLock++
                    if ("FOR UPDATE" in context.renderedSql) sinceLock = 0
                    if (sinceLock == 2) meanwhile()
                }
                original.logBeforeExecution(context)
            }

            override fun logAfterExecution(context: StatementContext) = original.logAfterExecution(context)

            override fun logException(context: StatementContext, ex: SQLException) = original.logException(context, ex)
        }
        try {
            block()
        } finally {
            config.sqlLogger = original
        }
        assertThat(sinceLock).`as`("statements after the lock").isGreaterThanOrEqualTo(2)
    }

    /** Wait until [sessions] sessions wait for [holding]'s locks, directly or behind one another. */
    private fun awaitBlockedBy(holding: Handle, sessions: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        do {
            check(System.nanoTime() < deadline) { "The acknowledgements never waited" }
            Thread.sleep(5)
            val waiting = holding.createQuery(
                """
                WITH RECURSIVE waiting(pid) AS (
                    SELECT pg_backend_pid()
                    UNION
                    SELECT a.pid FROM pg_stat_activity a JOIN waiting w ON w.pid = ANY (pg_blocking_pids(a.pid))
                )
                SELECT count(*) - 1 FROM waiting
                """,
            ).mapTo(Int::class.java).one()
        } while (waiting < sessions)
    }

    @Test
    fun `a batch for a node that is not registered is refused`() {
        val t = tenant()
        assertThatThrownBy { withMediator { RecordNodeDelivery(t, consumerId(), "never-seen", setOf(0), 1).execute() } }
            .hasMessageContaining("not registered")
    }

    @Test
    fun `a late ack cannot move a cursor backwards`() {
        val t = tenant()
        val c = consumerId()
        val inOther = emit(t, partition = 1)
        val last = emit(t, partition = 0)
        delivered(t, c, NODE, setOf(0), upTo = last)
        acknowledge(t, c, NODE, last)

        // Another node, given an earlier batch that covered partition 0 as well.
        delivered(t, c, "slow", setOf(0, 1), upTo = inOther)
        acknowledge(t, c, "slow", inOther)

        assertThat(cursorsFor(t, c, setOf(0, 1))).isEqualTo(mapOf(0 to last, 1 to inOther))
    }

    @Test
    fun `cursors are isolated per (tenant, consumer)`() {
        val tA = tenant()
        val tB = tenant()
        val cA = consumerId()
        val cB = consumerId()
        val inA = emit(tA, partition = 0)
        delivered(tA, cA, NODE, setOf(0), upTo = inA)

        acknowledge(tA, cA, NODE, inA)

        assertThat(cursor(tA, cA, 0)).isEqualTo(inA)
        assertThat(cursor(tB, cA, 0)).`as`("same consumer, other tenant").isEqualTo(0L)
        assertThat(cursor(tA, cB, 0)).`as`("same tenant, other consumer").isEqualTo(0L)
    }

    /** What a poll does when it gives [node] a batch from [partitions] that ends at [upTo]. */
    private fun delivered(t: TenantKey, c: String, node: String, partitions: Set<Int>, upTo: Long) = withMediator {
        TouchConsumerNode(t, c, node).execute()
        RecordNodeDelivery(t, c, node, partitions, upTo).execute()
    }

    private fun acknowledge(t: TenantKey, c: String, node: String, upTo: Long) = withMediator {
        AcknowledgeGenerationResults(t, c, node, upTo).execute()
    }

    private fun cursor(t: TenantKey, c: String, partition: Int): Long = cursorsFor(t, c, setOf(partition)).getValue(partition)

    /** Cursors as stored; a partition without a row is at 0, as the fetch reads it. */
    private fun cursorsFor(t: TenantKey, c: String, partitions: Set<Int>): Map<Int, Long> {
        val rows = jdbi.withHandle<Map<Int, Long>, Exception> { h ->
            h.createQuery(
                """
                SELECT partition, last_acked_sequence
                FROM consumer_partition_cursors
                WHERE tenant_key = :t AND consumer_id = :c AND partition = ANY(:p::int[])
                """,
            )
                .bind("t", t)
                .bind("c", c)
                .bindArray("p", Int::class.javaObjectType, *partitions.toTypedArray())
                .map { rs, _ -> rs.getInt("partition") to rs.getLong("last_acked_sequence") }
                .toMap()
        }
        return partitions.associateWith { rows[it] ?: 0L }
    }

    private fun emit(tenant: TenantKey, partition: Int): Long = withMediator { emitResult(tenant, partition) }

    private companion object {
        const val NODE = "node-1"
    }
}

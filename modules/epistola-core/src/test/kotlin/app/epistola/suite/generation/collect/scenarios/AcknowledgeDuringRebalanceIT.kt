// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.scenarios

import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.generation.collect.CollectProperties
import app.epistola.suite.generation.collect.commands.RecordNodeDelivery
import app.epistola.suite.generation.collect.commands.TouchConsumerNode
import app.epistola.suite.generation.collect.domain.GenerationResultRow
import app.epistola.suite.generation.collect.domain.Partition
import app.epistola.suite.generation.collect.queries.FetchGenerationResults
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.DocumentSetup
import app.epistola.suite.testing.SimulatedConsumer
import app.epistola.suite.time.EpistolaClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * An acknowledgement while partitions change hands (#1610). Sequences are global, so a partition a
 * node has just taken over can hold results below a sequence that node acknowledged for its other
 * partitions. An acknowledgement may only cover what the node was given: a result may arrive twice,
 * never not at all.
 */
class AcknowledgeDuringRebalanceIT : CollectScenarioTestBase() {

    @Autowired
    private lateinit var collect: CollectProperties

    // ---- a result must not be lost -------------------------------------------------------------

    @Test
    fun `an ack sent on the poll that takes over a partition does not skip its unacked rows`() = withTwoNodes { setup, alice, bob ->
        val forAlice = completed(setup, alice)
        val forBob = completed(setup, bob)
        val bobPage = bob.poll()
        assertThat(bobPage.rows.map { it.requestId }).containsExactly(forBob)

        alice.goSilent()

        val received = bob.poll(acknowledgeUpTo = bobPage.lastSequence).rows + bob.poll().rows
        assertThat(received.map { it.requestId }).contains(forAlice)
    }

    @Test
    fun `a client that repeats its last ack receives what a node that stopped left behind`() = withTwoNodes { setup, alice, bob ->
        val client = CollectorClient(bob)
        val forAlice = completed(setup, alice)
        val forBob = completed(setup, bob)
        client.collectOnce()
        // The ack has long been applied; the client keeps sending it, as every client does.
        repeat(2) { client.collectOnce() }
        assertThat(client.handled).containsExactly(forBob)

        alice.goSilent()

        repeat(2) { client.collectOnce() }
        assertThat(client.handled).containsExactly(forBob, forAlice)
    }

    @Test
    fun `a single collector that returns under a new node id misses nothing`() {
        scenario {
            given { provisionScenario() }.whenever { setup ->
                val before = consumers.consumer(setup.tenant.id, "consumer-1", "pod-before")
                val after = consumers.consumer(setup.tenant.id, "consumer-1", "pod-after")
                before.poll()
                after.poll()
                before.poll()
                val client = CollectorClient(after)

                // The old pod is gone, but holds its partitions until the idle timeout.
                val inOldPartition = completed(setup, before)
                val inNewPartition = completed(setup, after)
                client.collectOnce()
                assertThat(client.handled).containsExactly(inNewPartition)
                testClock.advanceBy(Duration.ofMillis(collect.idleTimeoutMs + 1))

                repeat(2) { client.collectOnce() }
                assertThat(client.handled).containsExactly(inNewPartition, inOldPartition)
            }
        }
    }

    @Test
    fun `a taken over result whose handler fails is redelivered`() = withTwoNodes { setup, alice, bob ->
        val client = CollectorClient(bob)
        val forAlice = completed(setup, alice)
        val forBob = completed(setup, bob)
        client.collectOnce()
        client.collectOnce()
        alice.goSilent()

        // The client polls without its ack here, so that this poll does deliver the taken-over row:
        // the test is about the poll after it.
        client.collectOnce(sendAck = false, failOn = forAlice)
        // Nothing was handled, so the client sends the ack it already had.
        client.collectOnce()

        assertThat(client.handled).containsExactly(forBob, forAlice)
    }

    @Test
    fun `a ping between two polls does not make the ack cover the partitions it took over`() = withTwoNodes { setup, alice, bob ->
        val client = CollectorClient(bob)
        val forAlice = completed(setup, alice)
        val forBob = completed(setup, bob)
        client.collectOnce()
        alice.goSilent()

        bob.ping()

        repeat(2) { client.collectOnce() }
        assertThat(client.handled).containsExactly(forBob, forAlice)
    }

    @Test
    fun `an ack above anything the node was given does not skip later results`() = withTwoNodes { setup, _, bob ->
        val first = completed(setup, bob)
        val page = bob.poll()
        assertThat(page.rows.map { it.requestId }).containsExactly(first)

        bob.poll(acknowledgeUpTo = page.lastSequence!! + 1_000_000)

        val later = completed(setup, bob)
        assertThat(bob.poll().rows.map { it.requestId }).contains(later)
    }

    /**
     * Three nodes that come and go, polling at the same moment while results are emitted, and handlers
     * that fail one node at a time, so it leaves results below what the others acknowledge. Which node sees which partitions is up to the race; what must hold is
     * that every result is handled by one of them.
     */
    @Test
    fun `nodes polling at the same moment while partitions move lose nothing`() {
        scenario {
            given { provisionScenario() }.whenever { setup ->
                val clients = listOf("alice", "bob", "carol").map { CollectorClient(consumers.consumer(setup.tenant.id, "consumer-1", it)) }
                val active = listOf(setOf(0, 1), setOf(0, 1, 2), setOf(1, 2), setOf(0, 2), setOf(0))
                val all = mutableListOf<GenerationRequestKey>()

                Executors.newFixedThreadPool(clients.size).use { pool ->
                    repeat(ROUNDS) { round ->
                        val polling = active[round % active.size].map { clients[it] }
                        (clients - polling.toSet()).forEach { it.node.goSilent() }
                        val requests = (1..RESULTS_PER_ROUND).map { submit(setup, routingKey = "job-$round-$it") }
                        all += requests.map { it.id }

                        requests.take(RESULTS_PER_ROUND / 2).forEach { controllable.complete(it) }
                        val polls = atOnce(pool, polling) { it.collectOnce(failOnFirst = it === clients[round % clients.size]) }
                        requests.drop(RESULTS_PER_ROUND / 2).forEach { controllable.complete(it) }
                        polls.forEach { it.get(30, TimeUnit.SECONDS) }
                    }
                    // Everyone is back and handles what is left.
                    repeat(4) { atOnce(pool, clients) { it.collectOnce() }.forEach { it.get(30, TimeUnit.SECONDS) } }
                }

                explained {
                    assertThat(clients.flatMap { it.handled }.toSet()).containsExactlyInAnyOrderElementsOf(all)
                    assertThat(clients.flatMap { it.node.poll().rows }).`as`("all acknowledged").isEmpty()
                }
            }
        }
    }

    /**
     * The contract can be read as "send the highest sequence you ever handled". After a takeover that
     * is above everything in the batch, and the server cannot tell it from a client that failed to
     * handle the batch and repeats its previous ack. Such a client loses nothing, but moves on only
     * with a newer result in its page, or once it forgets its highest sequence.
     */
    @Test
    fun `a client that acks the highest sequence it ever handled gets older results again, and loses none`() = withTwoNodes { setup, alice, bob ->
        val older = List(3) { completed(setup, alice) }
        val forBob = completed(setup, bob)
        assertThat(bob.poll().rows.map { it.requestId }).containsExactly(forBob)
        val highest = bob.poll().let { it.rows.single().sequence }
        bob.poll(acknowledgeUpTo = highest)
        alice.goSilent()

        // A page with room: the older results come again until there is a newer one to acknowledge.
        repeat(3) { assertThat(bob.poll(acknowledgeUpTo = highest).rows.map { it.requestId }).containsExactlyElementsOf(older) }
        val newer = completed(setup, bob)
        // A page they fill: the newer one is not reached.
        repeat(3) { assertThat(bob.poll(acknowledgeUpTo = highest, limit = 3).rows.map { it.requestId }).containsExactlyElementsOf(older) }

        val page = bob.poll(acknowledgeUpTo = highest)
        assertThat(page.rows.map { it.requestId }).containsExactlyElementsOf(older + newer)
        assertThat(bob.poll(acknowledgeUpTo = page.lastSequence).rows).isEmpty()
    }

    /** The server finishes a poll the client gave up on after the retry was answered. */
    @Test
    fun `a poll the client gave up on does not widen the ack of its retry`() = withTwoNodes { setup, alice, bob ->
        val carolsKey = requireNotNull(routingKeyBefore(alice))
        alice.goSilent()
        bob.poll()
        val forAlice = complete(setup, carolsKey)
        val forBob = completed(setup, bob, notIn = carolsKey)
        val abandoned = PartWayPoll(bob)
        assertThat(abandoned.page.rows.map { it.requestId }).containsExactly(forAlice, forBob)

        // Alice is back before the retry, which so no longer has her result.
        alice.ping()
        val retry = bob.poll()
        assertThat(retry.rows.map { it.requestId }).containsExactly(forBob)
        abandoned.record()

        bob.poll(acknowledgeUpTo = retry.lastSequence)
        assertThat(alice.poll().rows.map { it.requestId }).contains(forAlice)
    }

    /** Two polls overlap, and it is the earlier one whose response arrives. */
    @Test
    fun `a response that was lost does not widen the ack of the one before it`() = withTwoNodes { setup, alice, bob ->
        val forAlice = completed(setup, alice)
        val forBob = completed(setup, bob)
        val arrives = PartWayPoll(bob)
        assertThat(arrives.page.rows.map { it.requestId }).containsExactly(forBob)
        alice.goSilent()
        arrives.record()
        assertThat(bob.poll().rows.map { it.requestId }).`as`("lost").containsExactly(forAlice, forBob)

        assertThat(bob.poll(acknowledgeUpTo = arrives.page.lastSequence).rows.map { it.requestId }).contains(forAlice)
    }

    /** As after the upgrade to this version, or once the node's row was reaped. */
    @Test
    fun `an ack of a batch the server does not remember is not applied to a later one`() = withTwoNodes { setup, alice, bob ->
        val client = CollectorClient(bob)
        val forAlice = completed(setup, alice)
        val forBob = completed(setup, bob)
        client.collectOnce()
        bob.goSilent()
        alice.goSilent()

        client.collectOnce(failOn = forAlice)
        assertThat(client.handled).containsExactly(forBob)

        repeat(2) { client.collectOnce() }
        assertThat(client.handled).containsExactly(forBob, forAlice)
    }

    // ---- and an ack must still count -----------------------------------------------------------

    @Test
    fun `a taken over result is acknowledged by its own, lower, sequence`() = withTwoNodes { setup, alice, bob ->
        val client = CollectorClient(bob)
        val forAlice = completed(setup, alice)
        val forBob = completed(setup, bob)
        client.collectOnce()
        client.collectOnce()
        alice.goSilent()

        client.collectOnce(sendAck = false)
        repeat(3) { client.collectOnce() }

        assertThat(client.handled).`as`("each once").containsExactly(forBob, forAlice)
    }

    @Test
    fun `a node that joins may receive a result twice, and nothing is lost`() {
        scenario {
            given { provisionScenario() }.whenever { setup ->
                val alice = consumers.consumer(setup.tenant.id, "consumer-1", "alice")
                val bob = consumers.consumer(setup.tenant.id, "consumer-1", "bob")
                val first = CollectorClient(alice)
                val second = CollectorClient(bob)
                val all = (1..20).map { complete(setup, routingKey = "job-$it") }
                first.collectOnce()

                // Bob takes over partitions whose results Alice has, but has not acknowledged.
                second.collectOnce()
                repeat(2) {
                    first.collectOnce()
                    second.collectOnce()
                }

                assertThat(first.handled).containsExactlyElementsOf(all)
                assertThat(second.handled).isSubsetOf(all).doesNotHaveDuplicates()
                assertThat(alice.poll().rows + bob.poll().rows).`as`("all acknowledged").isEmpty()
            }
        }
    }

    @Test
    fun `a node that paused past the idle timeout and returns loses nothing for either`() = withTwoNodes { setup, alice, bob ->
        val slow = CollectorClient(alice)
        val other = CollectorClient(bob)
        val forAlice = completed(setup, alice)
        slow.collectOnce()
        alice.goSilent()
        val whileAway = complete(setup, routingKey = requireNotNull(routingKeyBefore(alice)))
        val forBob = completed(setup, bob)

        other.collectOnce()
        repeat(2) {
            slow.collectOnce()
            other.collectOnce()
        }

        assertThat(slow.handled + other.handled).contains(forAlice, whileAway, forBob)
        assertThat(alice.poll().rows + bob.poll().rows).`as`("all acknowledged").isEmpty()
    }

    @Test
    fun `a partition that moves away and back before the ack loses nothing`() = withTwoNodes { setup, alice, bob ->
        val client = CollectorClient(alice)
        val forAlice = completed(setup, alice)
        val key = requireNotNull(routingKeyBefore(alice))
        client.collectOnce()
        // Bob has the partition for one poll, takes nothing further, and gives it back.
        alice.goSilent()
        val whileAway = complete(setup, routingKey = key)
        bob.poll()

        repeat(3) { client.collectOnce() }

        assertThat(client.handled).contains(forAlice, whileAway)
    }

    // ---- helpers -------------------------------------------------------------------------------

    /** A poll of [node] that the server has done up to, but without, recording what it delivers. */
    private class PartWayPoll(private val node: SimulatedConsumer) {
        private val partitions = TouchConsumerNode(node.tenantKey, node.consumerId, node.nodeId).execute().mine.toSet()
        val page = FetchGenerationResults(node.tenantKey, node.consumerId, partitions, limit = 100).query()

        fun record() = RecordNodeDelivery(node.tenantKey, node.consumerId, node.nodeId, partitions, page.lastSequence!!).execute()
    }

    /** Every client's polls, added to a failure: which node had which partitions is all that explains one. */
    private val polls = ConcurrentLinkedQueue<String>()

    @AfterEach
    fun forgetPolls() = polls.clear()

    private fun explained(block: () -> Unit) = try {
        block()
    } catch (e: AssertionError) {
        e.addSuppressed(AssertionError(polls.joinToString("\n", prefix = "Polls:\n")))
        throw e
    }

    /** Run [block] for each of [clients] on its own thread, released together, on this test's clock. */
    private fun atOnce(pool: ExecutorService, clients: List<CollectorClient>, block: (CollectorClient) -> Unit): List<Future<*>> {
        val clock = testClock
        val together = CyclicBarrier(clients.size)
        return clients.map { client ->
            pool.submit {
                EpistolaClock.withClock(clock) {
                    withMediator {
                        together.await(30, TimeUnit.SECONDS)
                        block(client)
                    }
                }
            }
        }
    }

    /** Alice and Bob, two nodes of one consumer, each knowing its own half of the partitions. */
    private fun withTwoNodes(block: (DocumentSetup, SimulatedConsumer, SimulatedConsumer) -> Unit) {
        scenario {
            given { provisionScenario() }.whenever { setup ->
                val alice = consumers.consumer(setup.tenant.id, "consumer-1", "alice")
                val bob = consumers.consumer(setup.tenant.id, "consumer-1", "bob")
                alice.poll()
                bob.poll()
                alice.poll()
                keys[alice] = alice.routingKeyToMe("while-away")
                polls += "alice has ${alice.assignment()!!.mine}, bob had ${bob.assignment()!!.mine}"
                explained { block(setup, alice, bob) }
            }
        }
    }

    private val keys = mutableMapOf<SimulatedConsumer, String?>()

    /** A routing key of a partition [node] had before it went silent. */
    private fun routingKeyBefore(node: SimulatedConsumer): String? = keys[node]

    /** A completed result in one of [node]'s partitions. */
    private fun completed(setup: DocumentSetup, node: SimulatedConsumer, notIn: String? = null): GenerationRequestKey {
        val keys = generateSequence { requireNotNull(node.routingKeyToMe()) { "${node.nodeId} has no partitions" } }
        return complete(setup, keys.first { notIn == null || Partition.partitionFor(it) != Partition.partitionFor(notIn) })
    }

    private fun complete(setup: DocumentSetup, routingKey: String): GenerationRequestKey {
        val request = submit(setup, routingKey = routingKey)
        controllable.complete(request)
        return request.id
    }

    /**
     * What each published `ResultCollector` does: it sends the last sequence of the last batch it
     * handled on every poll, and keeps sending the previous one when a handler throws.
     */
    private inner class CollectorClient(val node: SimulatedConsumer) {
        val handled = mutableListOf<GenerationRequestKey>()
        private var lastAcknowledged: Long? = null

        fun collectOnce(sendAck: Boolean = true, failOn: GenerationRequestKey? = null, failOnFirst: Boolean = false) {
            val ack = lastAcknowledged.takeIf { sendAck }
            val rows: List<GenerationResultRow> = node.poll(acknowledgeUpTo = ack).rows
            polls += "${node.nodeId} acks $ack, has ${node.assignment()!!.mine.size} partitions, gets ${rows.map { "${it.requestId} (${it.sequence}, partition ${it.partition})" }}"
            for (row in rows) {
                if (row.requestId == failOn || failOnFirst) return
                handled += row.requestId
            }
            rows.lastOrNull()?.let { lastAcknowledged = it.sequence }
        }
    }

    private companion object {
        const val ROUNDS = 15
        const val RESULTS_PER_ROUND = 8
    }
}

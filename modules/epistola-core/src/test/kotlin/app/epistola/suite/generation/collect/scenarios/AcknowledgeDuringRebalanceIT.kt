// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.scenarios

import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.generation.collect.CollectProperties
import app.epistola.suite.generation.collect.domain.GenerationResultRow
import app.epistola.suite.testing.DocumentSetup
import app.epistola.suite.testing.SimulatedConsumer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration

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
                block(setup, alice, bob)
            }
        }
    }

    private val keys = mutableMapOf<SimulatedConsumer, String?>()

    /** A routing key of a partition [node] had before it went silent. */
    private fun routingKeyBefore(node: SimulatedConsumer): String? = keys[node]

    /** A completed result in one of [node]'s partitions. */
    private fun completed(setup: DocumentSetup, node: SimulatedConsumer): GenerationRequestKey = complete(setup, requireNotNull(node.routingKeyToMe()) { "${node.nodeId} has no partitions" })

    private fun complete(setup: DocumentSetup, routingKey: String): GenerationRequestKey {
        val request = submit(setup, routingKey = routingKey)
        controllable.complete(request)
        return request.id
    }

    /**
     * What each published `ResultCollector` does: it sends the last sequence of the last batch it
     * handled on every poll, and keeps sending the previous one when a handler throws.
     */
    private class CollectorClient(private val node: SimulatedConsumer) {
        val handled = mutableListOf<GenerationRequestKey>()
        private var lastAcknowledged: Long? = null

        fun collectOnce(sendAck: Boolean = true, failOn: GenerationRequestKey? = null) {
            val rows: List<GenerationResultRow> = node.poll(acknowledgeUpTo = lastAcknowledged.takeIf { sendAck }).rows
            for (row in rows) {
                if (row.requestId == failOn) return
                handled += row.requestId
            }
            rows.lastOrNull()?.let { lastAcknowledged = it.sequence }
        }
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.scenarios

import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.generation.collect.CollectProperties
import app.epistola.suite.generation.collect.commands.AcknowledgeGenerationResults
import app.epistola.suite.generation.collect.commands.RecordNodeDelivery
import app.epistola.suite.generation.collect.commands.TouchConsumerNode
import app.epistola.suite.generation.collect.domain.Partition
import app.epistola.suite.generation.collect.emitResult
import app.epistola.suite.generation.collect.queries.FetchGenerationResults
import app.epistola.suite.generation.collect.queries.FetchResultsPage
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.SimulatedConsumerFactory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.util.UUID
import kotlin.random.Random

/**
 * The steps of polls by several nodes, in random order, through the real commands and the database:
 * overlapping polls, responses lost or late, handlers that stop partway, nodes that come, go and are
 * reaped, and two processes with one node id. Every result must be handled by someone. The rule itself
 * is searched exhaustively in `UnacknowledgedBatchesTest`; this is about the SQL around it.
 *
 * A seed is one fixed order, so a failure can be repeated; the failure prints what happened.
 */
@Timeout(60)
class CollectRandomOrderIT : IntegrationTestBase() {

    @Autowired
    private lateinit var collect: CollectProperties

    @Autowired
    private lateinit var consumers: SimulatedConsumerFactory

    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3, 4, 5, 6, 7, 8])
    fun `no random order of poll steps loses a result`(seed: Int) = withMediator { World(Random(seed)).run() }

    private inner class World(private val random: Random) {
        private val tenant = TenantKey.of("t-${UUID.randomUUID().toString().take(8)}")
        private val emitted = mutableSetOf<Long>()
        private val handled = mutableSetOf<Long>()
        private val events = mutableListOf<String>()

        // Two processes of alice: nothing stops a deployment from doing so.
        private val processes = listOf("alice", "alice", "bob", "carol").mapIndexed(::Process)
        private val underway = mutableListOf<Poll>()
        private var peace = false

        fun run() {
            try {
                repeat(STEPS) { step() }
                underway.clear()
                // Everyone is back, and no handler fails: they get what is left.
                peace = true
                repeat(4) { processes.drop(1).forEach { Poll(it).run { generateSequence { advance() }.first { done -> done } } } }
                assertThat(emitted - handled).`as`("never handled").isEmpty()
                assertThat(processes.drop(1).flatMap { Poll(it).fetched().rows }).`as`("all acknowledged").isEmpty()
            } catch (e: AssertionError) {
                throw AssertionError("${e.message}\n${events.joinToString("\n")}", e)
            }
        }

        private fun step() {
            when (random.nextInt(100)) {
                in 0..19 -> emitted += emitResult(tenant, random.nextInt(Partition.TOTAL_PARTITIONS)).also { events += "emitted $it" }
                in 20..39 -> if (underway.size < 5) underway += Poll(processes.random(random))
                in 40..92 -> underway.randomOrNull(random)?.let { if (it.advance()) underway -= it }
                in 93..94 -> underway.randomOrNull(random)?.let { underway -= it }
                95 -> TouchConsumerNode(tenant, CONSUMER, processes.random(random).node).execute()
                in 96..98 -> testClock.advanceBy(Duration.ofMillis(collect.idleTimeoutMs / 2 + 1)).also { events += "time passes" }
                else -> reap(listOf("bob", "carol").random(random))
            }
        }

        /** A node is reaped long after its last poll. */
        private fun reap(node: String) {
            if (underway.any { it.process.node == node }) return
            consumers.consumer(tenant, CONSUMER, node).goSilent()
            events += "$node reaped"
        }

        private inner class Process(val number: Int, val node: String) {
            var acknowledges: Long? = null
        }

        private inner class Poll(val process: Process) {
            private val acknowledges = process.acknowledges
            private lateinit var partitions: Set<Int>
            private lateinit var page: FetchResultsPage
            private var steps = 0

            private fun log(what: String) = events.add("${process.node}/${process.number}: $what")

            fun fetched(): FetchResultsPage {
                partitions = TouchConsumerNode(tenant, CONSUMER, process.node).execute().mine.toSet()
                return FetchGenerationResults(tenant, CONSUMER, partitions, limit = 100).query()
            }

            /** The next step of this poll; true when it was the last. */
            fun advance(): Boolean {
                when (steps++) {
                    0 -> partitions = TouchConsumerNode(tenant, CONSUMER, process.node).execute().mine.toSet()

                    1 -> acknowledges?.let {
                        AcknowledgeGenerationResults(tenant, CONSUMER, process.node, it).execute()
                        log("acknowledged $it")
                    }

                    2 -> {
                        page = FetchGenerationResults(tenant, CONSUMER, partitions, limit = if (peace) 100 else random.nextInt(1, 12)).query()
                        log("fetched ${page.rows.map { "${it.sequence} (${it.partition})" }} from ${partitions.size} partitions")
                        if (page.rows.isEmpty()) return true
                    }

                    3 -> RecordNodeDelivery(tenant, CONSUMER, process.node, partitions, page.lastSequence!!).execute()

                    else -> {
                        val sequences = page.rows.map { it.sequence }.let { if (!peace && random.nextInt(4) == 0) it.take(random.nextInt(it.size)) else it }
                        handled += sequences
                        sequences.lastOrNull()?.let { process.acknowledges = it }
                        log("handled $sequences")
                        return true
                    }
                }
                return false
            }
        }
    }

    private companion object {
        const val CONSUMER = "consumer-1"
        const val STEPS = 300
    }
}

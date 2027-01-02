// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.scenarios

import app.epistola.suite.generation.collect.CollectProperties
import app.epistola.suite.generation.collect.commands.AcknowledgeGenerationResults
import app.epistola.suite.generation.collect.commands.RecordNodeDelivery
import app.epistola.suite.generation.collect.commands.TouchConsumerNode
import app.epistola.suite.generation.collect.domain.Partition
import app.epistola.suite.generation.collect.emitResult
import app.epistola.suite.generation.collect.queries.FetchGenerationResults
import app.epistola.suite.generation.collect.queries.FetchResultsPage
import app.epistola.suite.generation.collect.startCollectHistory
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.SimulatedConsumerFactory
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import kotlin.random.Random

/**
 * The steps of polls by several nodes, in random order, through the real commands and the database:
 * overlapping polls, responses lost or late, acknowledgements sent by another node, handlers that stop partway, nodes that come and go,
 * and two processes with one node id. Every result must be handled by someone. The rule itself
 * is searched exhaustively in `UnacknowledgedBatchesTest`; this is about the SQL around it.
 *
 * Half of the seeds start before the upgrade (#1610): what was given then is not recorded, its
 * responses may still arrive after it, and it is acknowledged only after it.
 *
 * A seed is one fixed order, so a failure can be repeated; the failure prints what happened.
 */
@Timeout(60)
class CollectRandomOrderIT : IntegrationTestBase() {

    @Autowired
    private lateinit var jdbi: Jdbi

    @Autowired
    private lateinit var collect: CollectProperties

    @Autowired
    private lateinit var consumers: SimulatedConsumerFactory

    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3, 4, 5, 6, 7, 8])
    fun `no random order of poll steps loses a result`(seed: Int) = withMediator { World(Random(seed), upgrades = seed % 2 == 0).run() }

    private inner class World(private val random: Random, private val upgrades: Boolean) {
        private val tenant = createTenant("Collector").id
        private var beforeUpgrade = upgrades
        private val emitted = mutableSetOf<Long>()
        private val handled = mutableSetOf<Long>()
        private val events = mutableListOf<String>()

        // Two processes of alice: nothing stops a deployment from doing so.
        private val processes = listOf("alice", "alice", "bob", "carol").mapIndexed(::Process)
        private val underway = mutableListOf<Poll>()
        private var peace = false

        fun run() {
            try {
                if (upgrades) {
                    repeat(STEPS_BEFORE_UPGRADE) { step() }
                    jdbi.startCollectHistory(tenant)
                    beforeUpgrade = false
                    events += "upgraded"
                }
                repeat(STEPS) { step() }
                underway.clear()
                // Everyone is back, and no handler fails: they get what is left.
                peace = true
                // At most so many rounds: what waited through the upgrade comes one partition at a time.
                var rounds = 4 + if (upgrades) Partition.TOTAL_PARTITIONS else 0
                do {
                    processes.drop(1).forEach { Poll(it).run { generateSequence { advance() }.first { done -> done } } }
                } while (--rounds > 0 && processes.drop(1).any { Poll(it).fetched().rows.isNotEmpty() })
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

                else -> processes.random(random).node.let {
                    consumers.consumer(tenant, CONSUMER, it).goSilent()
                    events += "$it is silent"
                }
            }
        }

        private inner class Process(val number: Int, val node: String) {
            var acknowledges: Long? = null
        }

        private inner class Poll(val process: Process) {
            private val recorded = !beforeUpgrade

            // Now and then what another handled: nodes may keep what to acknowledge in one place.
            private val acknowledges = (if (!peace && random.nextInt(5) == 0) processes.random(random) else process).acknowledges.takeIf { recorded }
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
                        log("fetched ${page.rows.map { "${it.sequence} (${it.partition})" }} from ${page.partitions.size} of ${partitions.size} partitions")
                        if (page.rows.isEmpty()) return true
                    }

                    3 -> if (recorded) RecordNodeDelivery(tenant, CONSUMER, process.node, page.partitions, page.lastSequence!!).execute()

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
        const val STEPS_BEFORE_UPGRADE = 80
    }
}

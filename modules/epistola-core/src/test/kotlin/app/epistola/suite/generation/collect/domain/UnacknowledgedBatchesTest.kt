// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** What an acknowledgement covers; then, for every order of events in a small world, that nothing is lost. */
class UnacknowledgedBatchesTest {

    private val none = UnacknowledgedBatches()

    private fun UnacknowledgedBatches.covers(sequence: Long, partition: Int) = acknowledge(sequence, partition).partitions.toList()

    @Test
    fun `a set holds every partition there is`() {
        val all = (0 until Partition.TOTAL_PARTITIONS).toList()
        assertThat(PartitionSet.of(all).toList()).isEqualTo(all)
    }

    @Test
    fun `an ack covers the partitions of the batch it is about`() {
        val given = none.delivered(PartitionSet.of(0, 7, 63), upTo = 10)

        assertThat(given.covers(10, partition = 7)).containsExactly(0, 7, 63)
        assertThat(given.acknowledge(10, partition = 7).remaining).isEqualTo(none)
        assertThat(given.acknowledge(10, partition = 7).complete).isTrue()
    }

    @Test
    fun `an ack of part of a batch leaves the rest to acknowledge`() {
        val given = none.delivered(PartitionSet.of(0, 7), upTo = 10)

        val (covered, remaining) = given.acknowledge(6, partition = 0)
        assertThat(covered.toList()).containsExactly(0, 7)
        assertThat(remaining.covers(10, partition = 7)).containsExactly(0, 7)
    }

    @Test
    fun `an ack that can be about two batches covers what is in both`() {
        val given = none.delivered(PartitionSet.of(3, 8), upTo = 100).delivered(PartitionSet.of(8, 9), upTo = 100)

        val (covered, remaining, complete) = given.acknowledge(100, partition = 8)
        assertThat(covered.toList()).containsExactly(8)
        assertThat(complete).isFalse()
        assertThat(remaining.covers(50, partition = 3)).containsExactly(3)
    }

    @Test
    fun `an ack of a batch that is not known covers its own partition`() {
        assertThat(none.covers(100, partition = 8)).containsExactly(8)
        assertThat(none.delivered(PartitionSet.of(3, 8), upTo = 99).covers(100, partition = 8)).containsExactly(8)
    }

    @Test
    fun `batches from the same partitions are remembered as one`() {
        val given = (1L..100L).fold(none) { batches, upTo -> batches.delivered(PartitionSet.of(3, 8), upTo) }

        assertThat(given.batches).containsExactly(UnacknowledgedBatches.Batch(PartitionSet.of(3, 8), 100))
        assertThat(given.delivered(PartitionSet.of(3, 8), upTo = 50)).isEqualTo(given)
    }

    @Test
    fun `an ack that can be about a forgotten batch covers its own partition`() {
        val given = (0..UnacknowledgedBatches.MAX_BATCHES).fold(none) { batches, i -> batches.delivered(PartitionSet.of(20, 30 + i), upTo = 100L + i) }

        assertThat(given.batches).hasSize(UnacknowledgedBatches.MAX_BATCHES)
        assertThat(given.forgottenUpTo).isEqualTo(100)
        assertThat(given.covers(100, partition = 20)).containsExactly(20)
        assertThat(given.covers(108, partition = 38)).containsExactly(20, 38)
    }

    @Test
    fun `an ack that can be about a batch of another node covers what is in both`() {
        val given = none.delivered(PartitionSet.of(3, 8), upTo = 100)
        val other = none.delivered(PartitionSet.of(8, 9), upTo = 100)
        val forgetful = UnacknowledgedBatches(forgottenUpTo = 100)

        assertThat(given.acknowledge(100, partition = 8, listOf(other)).covered()).containsExactly(8)
        assertThat(given.acknowledge(100, partition = 3, listOf(other)).covered()).containsExactly(3, 8)
        assertThat(given.acknowledge(100, partition = 3, listOf(forgetful)).covered()).containsExactly(3)
    }

    // ---- every order of events -----------------------------------------------------------------

    @Test
    fun `no order of polls, lost responses, failing handlers and moving partitions loses a result`() {
        for (processes in 1..2) {
            for (keep in listOf(1, UnacknowledgedBatches.MAX_BATCHES)) {
                // A second process multiplies the states by twenty, so it gets one world.
                val worlds = if (processes == 1) listOf(listOf(0, 1, 1), listOf(0, 1, 0), listOf(1, 0, 0)) else listOf(listOf(0, 1, 1))
                for (partitionOf in worlds) {
                    val searched = CollectModel(partitionOf, processes, polls = 2, CollectModel.Current, keep).search()

                    val world = "$processes process(es), $keep batches remembered, results in partitions $partitionOf"
                    assertThat(searched.lost).`as`(world).isNull()
                    assertThat(searched.stuck).`as`(world).isNull()
                    assertThat(searched.states).`as`(world).isGreaterThan(10_000)
                }
            }
        }
    }

    @Test
    fun `no order of events after an upgrade loses a result that was given before it`() {
        val searched = afterUpgrade(historyKnown = true)
        assertThat(searched.lost).isNull()
        assertThat(searched.stuck).isNull()
        assertThat(searched.states).isGreaterThan(10_000)

        assertThat(afterUpgrade(historyKnown = false).lost).`as`("when the server takes its history for complete").isNotNull()
    }

    /** One process acknowledges what it was given before the upgrade while another is given more. */
    private fun afterUpgrade(historyKnown: Boolean) = CollectModel(listOf(1, 0, 0), processes = 2, polls = 2, CollectModel.Current, historyStartsAfter = 2, historyKnown = historyKnown).search()

    @Test
    fun `no order of events loses a result when nodes share what they acknowledge`() {
        for (partitionOf in listOf(listOf(0, 1, 1), listOf(0, 1, 0), listOf(1, 0, 0))) {
            val searched = sharing(partitionOf, CollectModel.Current)
            assertThat(searched.lost).`as`("results in partitions $partitionOf").isNull()
            assertThat(searched.stuck).`as`("results in partitions $partitionOf").isNull()
            assertThat(searched.states).isGreaterThan(5_000)
        }
        assertThat(sharing(listOf(0, 1, 1), CollectModel.OwnNode).lost).`as`("when only the batches of the node itself count").isNotNull()
    }

    /** One poll at a time: two at once are too many orders to try them all, and left to the random ones. */
    private fun sharing(partitionOf: List<Int>, rule: CollectModel.Rule) = CollectModel(partitionOf, processes = 2, polls = 1, rule, nodes = 2).search()

    @Test
    fun `no random order of events in a larger world loses a result`() {
        for (seed in 1..WALKS) {
            val random = Random(seed)
            val partitionOf = List(8) { random.nextInt(4) }
            val keep = if (seed % 4 < 2) UnacknowledgedBatches.MAX_BATCHES else 2
            val historyStartsAfter = if (seed % 3 == 0) random.nextInt(1, 6) else 0
            val wrong = CollectModel(partitionOf, processes = 2, polls = 3, CollectModel.Current, keep, historyStartsAfter, nodes = 1 + seed % 2).walk(random, steps = 120)
            assertThat(wrong).`as`("seed $seed, $keep batches remembered, history starts after $historyStartsAfter, results in partitions $partitionOf").isNull()
        }
    }

    @Test
    fun `the model finds the loss in the rules this one replaced`() {
        val rules = mapOf(
            "the partitions the node has now (#1610)" to CollectModel.PartitionsNow,
            "the last batch recorded" to CollectModel.LastBatch,
        )
        for ((name, rule) in rules) {
            assertThat(CollectModel(listOf(0, 1, 1), processes = 1, polls = 2, rule).search().lost).`as`(name).isNotNull()
        }
    }

    private fun UnacknowledgedBatches.Acknowledged.covered() = partitions.toList()

    private companion object {
        const val WALKS = 20_000
    }
}

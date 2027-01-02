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
    fun `an ack covers the partitions of the batch it is about`() {
        val given = none.delivered(PartitionSet.of(0, 7, 63), upTo = 10)

        assertThat(given.covers(10, partition = 7)).containsExactly(0, 7, 63)
        assertThat(given.acknowledge(10, partition = 7).remaining).isEqualTo(none)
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

        val (covered, remaining) = given.acknowledge(100, partition = 8)
        assertThat(covered.toList()).containsExactly(8)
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

    // ---- every order of events -----------------------------------------------------------------

    @Test
    fun `no order of polls, lost responses, failing handlers and moving partitions loses a result`() {
        for (processes in 1..2) {
            for (keep in listOf(1, UnacknowledgedBatches.MAX_BATCHES)) {
                // Three partitions multiply the states: for one process that remembers one batch only.
                val worlds = listOfNotNull(listOf(0, 1, 1), listOf(0, 1, 0), listOf(0, 1, 2).takeIf { processes == 1 && keep == 1 })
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
    fun `no random order of events in a larger world loses a result`() {
        for (seed in 1..WALKS) {
            val random = Random(seed)
            val partitionOf = List(8) { random.nextInt(4) }
            val keep = if (seed % 2 == 0) UnacknowledgedBatches.MAX_BATCHES else 2
            val wrong = CollectModel(partitionOf, processes = 2, polls = 3, CollectModel.Current, keep).walk(random, steps = 120)
            assertThat(wrong).`as`("seed $seed, $keep batches remembered, results in partitions $partitionOf").isNull()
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

    private companion object {
        const val WALKS = 20_000
    }
}

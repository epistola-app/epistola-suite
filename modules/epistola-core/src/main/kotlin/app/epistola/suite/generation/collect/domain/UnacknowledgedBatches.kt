// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.domain

/**
 * The batches a consumer node was given and has not acknowledged in full, and the rule for what an
 * acknowledgement covers (#1610).
 *
 * An acknowledgement is only a sequence: "I handled the batch I got up to here". It does not say
 * which batch, and so not which partitions. The node may have been given several that hold that
 * result, from different partitions: a partition moved, a handler failed, a response was lost, two
 * polls of the node overlapped. [acknowledge] therefore covers
 *
 * - the result's own partition, always: whoever knows the sequence was given it, together with
 *   everything before it in that partition;
 * - another partition only when it is in **every** batch the sequence can be about.
 *
 * Whichever batch the client meant, it was given all that is covered. What is not covered is delivered
 * again. That holds for any order of polls, acknowledgements and responses, and also when two
 * processes use one node id (`UnacknowledgedBatchesTest` tries them all in a small world), as long as
 *
 * - every batch is remembered before it is sent, and stays so until it is acknowledged or its results
 *   are gone: an empty history says that nothing was given. For results from before the history
 *   started that is not so; while those wait, batches come from one partition at a time ([givenFrom]),
 *   so that none spans partitions in which an older acknowledgement could skip one;
 * - a node's acknowledgements are applied one at a time, each only if its result is not acknowledged.
 *
 * At most [MAX_BATCHES] are kept. Of the ones dropped only the highest sequence is remembered
 * ([forgottenUpTo]): an acknowledgement up to there may be about one of those, and covers its own
 * partition only.
 */
data class UnacknowledgedBatches(
    val batches: List<Batch> = emptyList(),
    val forgottenUpTo: Long = 0L,
) {
    /** The partitions a batch was read from, as far as they are not acknowledged, and its highest sequence. */
    data class Batch(val partitions: PartitionSet, val upTo: Long)

    /**
     * An acknowledgement's [partitions], and the batches [remaining] after it. It is [complete] when it
     * covers all of the batch it was about, whichever that was.
     */
    data class Acknowledged(val partitions: PartitionSet, val remaining: UnacknowledgedBatches, val complete: Boolean = true)

    /** With a batch read from [partitions] that ends at [upTo]; of them all at most [keep] are kept. */
    fun delivered(partitions: PartitionSet, upTo: Long, keep: Int = MAX_BATCHES): UnacknowledgedBatches {
        val all = longest(batches + Batch(partitions, upTo))
        if (all.size <= keep) return copy(batches = all)
        val dropped = all.minBy { it.upTo }
        return UnacknowledgedBatches(all - dropped, maxOf(forgottenUpTo, dropped.upTo))
    }

    /**
     * What acknowledging [sequence] covers: a result in [partition] that is not acknowledged yet. It may
     * be about a batch of one of the consumer's [others]: nodes can share what they acknowledge.
     */
    fun acknowledge(sequence: Long, partition: Int, others: List<UnacknowledgedBatches> = emptyList()): Acknowledged {
        val own = PartitionSet.of(partition)
        val nodes = others + this
        val about = nodes.flatMap { it.batches }.filter { partition in it.partitions && it.upTo >= sequence }
        val covered = if (about.isEmpty() || nodes.any { sequence <= it.forgottenUpTo }) own else about.map { it.partitions }.reduce(PartitionSet::intersect)
        val remaining = batches.mapNotNull { batch ->
            val left = if (batch.upTo <= sequence) batch.partitions - covered else batch.partitions
            if (left.isEmpty()) null else batch.copy(partitions = left)
        }
        return Acknowledged(covered, copy(batches = longest(remaining)), complete = about.isNotEmpty() && about.all { it.partitions == covered })
    }

    /** Of batches from the same partitions the longest says it all. */
    private fun longest(batches: List<Batch>): List<Batch> = batches.groupBy { it.partitions }.map { (_, same) -> same.maxBy { it.upTo } }

    companion object {
        /** More than one is kept only while partitions move and batches go unacknowledged. */
        const val MAX_BATCHES: Int = 8

        /**
         * Which of a node's [partitions] its next batch is read from, when its oldest result waiting is
         * [oldest], in [oldestIn], and the history starts after [historyStartsAfter]: one partition for
         * as long as results from before that are waiting, and then all of them.
         */
        fun givenFrom(partitions: PartitionSet, oldest: Long, oldestIn: Int, historyStartsAfter: Long): PartitionSet = if (oldest <= historyStartsAfter) PartitionSet.of(oldestIn) else partitions
    }
}

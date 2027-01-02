// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.domain

import kotlin.random.Random

/**
 * The collect protocol, small enough to try every order of events. Results get the
 * sequences 1, 2, … in the partitions [partitionOf] gives. Anything that can happen may happen at any
 * moment: one of the [processes] that use the node id polls, whether or not its
 * previous poll was answered; the server does one step of a poll (acknowledge, fetch, record), with
 * any partitions and any limit, which is also how a result that is emitted later looks; a response arrives, late or out of order, or is lost; a handler stops
 * partway. A client acknowledges the last result it handled of the last batch it handled any of.
 *
 * Other nodes do two things to this one: they have partitions it does not, so a fetch is from any of
 * them, and they handle and acknowledge results of their own.
 *
 * With more [nodes] the processes are divided over as many node ids, and share what they acknowledge:
 * any of them may send the last result another handled.
 *
 * With [historyStartsAfter] a run starts as an upgrade does: each process may hold, and may have
 * handled part of, a batch from any partitions that the server knows nothing about.
 */
class CollectModel(
    private val partitionOf: List<Int>,
    private val processes: Int,
    /** How many polls may be under way at the same time. */
    private val polls: Int,
    private val rule: Rule,
    /** How many batches the server remembers. */
    private val keep: Int = UnacknowledgedBatches.MAX_BATCHES,
    /** The history starts after this result: batches up to it were given without the server remembering. */
    private val historyStartsAfter: Int = 0,
    /** Whether the server knows that. */
    private val historyKnown: Boolean = true,
    private val nodes: Int = 1,
) {
    /** What acknowledging [sequence] covers, and what the server remembers after it. */
    fun interface Rule {
        fun acknowledge(memory: UnacknowledgedBatches, others: List<UnacknowledgedBatches>, sequence: Long, partition: Int, now: PartitionSet): UnacknowledgedBatches.Acknowledged
    }

    object Current : Rule {
        override fun acknowledge(memory: UnacknowledgedBatches, others: List<UnacknowledgedBatches>, sequence: Long, partition: Int, now: PartitionSet) = memory.acknowledge(sequence, partition, others)
    }

    object OwnNode : Rule {
        override fun acknowledge(memory: UnacknowledgedBatches, others: List<UnacknowledgedBatches>, sequence: Long, partition: Int, now: PartitionSet) = memory.acknowledge(sequence, partition)
    }

    object PartitionsNow : Rule {
        override fun acknowledge(memory: UnacknowledgedBatches, others: List<UnacknowledgedBatches>, sequence: Long, partition: Int, now: PartitionSet) = UnacknowledgedBatches.Acknowledged(now, memory)
    }

    object LastBatch : Rule {
        override fun acknowledge(memory: UnacknowledgedBatches, others: List<UnacknowledgedBatches>, sequence: Long, partition: Int, now: PartitionSet): UnacknowledgedBatches.Acknowledged {
            val last = memory.batches.lastOrNull()?.takeIf { partition in it.partitions && it.upTo >= sequence }
            return UnacknowledgedBatches.Acknowledged(last?.partitions ?: PartitionSet.of(), memory)
        }
    }

    private enum class Step { SENT, ACKNOWLEDGED, FETCHED, RECORDED }

    private data class Poll(val process: Int, val acknowledge: Int, val step: Step, val from: PartitionSet = PartitionSet.of(), val results: List<Int> = emptyList())

    private data class State(
        /** Per partition. */
        val cursors: List<Int>,
        /** Per node. */
        val memories: List<UnacknowledgedBatches>,
        /** One bit per result. */
        val handled: Int,
        /** What each process acknowledges on its next poll; 0 for nothing. */
        val acknowledges: List<Int>,
        val underway: Set<Poll>,
    )

    /** The number of [states] reached; one in which a cursor passed a result nobody handled, and one from which polling does not finish. */
    data class Searched(val states: Int, val lost: String?, val stuck: String?)

    private val partitions = partitionOf.max() + 1
    private val subsets = (1L until (1L shl partitions)).map(::PartitionSet)

    fun search(): Searched {
        val seen = Seen()
        val finished = Seen()
        val open = ArrayDeque(starts().filter { seen.add(encoded(it)) })
        while (open.isNotEmpty()) {
            val state = open.removeLast()
            if (lost(state)) return Searched(seen.size, lost = state.toString(), stuck = null)
            val settled = state.copy(handled = 0, acknowledges = state.acknowledges.take(1), underway = emptySet())
            if (finished.add(encoded(settled)) && !finishes(state)) return Searched(seen.size, lost = null, stuck = state.toString())
            for (next in next(state)) next().let { if (seen.add(encoded(it))) open.addLast(it) }
        }
        return Searched(seen.size, lost = null, stuck = null)
    }

    /** One random order of [steps] events, for a world too large to [search]: what went wrong in it, or null. */
    fun walk(random: Random, steps: Int): String? {
        var state = starts().random(random)
        repeat(steps) {
            state = next(state).random(random)()
            if (lost(state)) return "lost: $state"
        }
        return if (finishes(state)) null else "stuck: $state"
    }

    private fun starts(): List<State> {
        val fresh = State(List(partitions) { 0 }, List(nodes) { UnacknowledgedBatches() }, 0, List(processes) { 0 }, emptySet())
        return (0 until processes).fold(listOf(fresh)) { states, process ->
            states + states.flatMap { state ->
                subsets.flatMap { from ->
                    val before = (1..historyStartsAfter).filter { partitionOf[it - 1] in from }
                    before.indices.map { handled(state, process, before.take(it + 1)) }
                }
            }
        }
    }

    private fun lost(state: State) = (1..partitionOf.size).any { it <= state.cursors[partitionOf[it - 1]] && state.handled and (1 shl it) == 0 }

    /** Every event that can happen in [state], as what it leads to. */
    private fun next(state: State): List<() -> State> = buildList {
        if (state.underway.size < polls) {
            for (process in 0 until processes) {
                val known = if (nodes == 1) listOf(state.acknowledges[process]) else state.acknowledges.distinct()
                for (acknowledge in known) add { state.copy(underway = state.underway + Poll(process, acknowledge, Step.SENT)) }
            }
        }
        for (partition in 0 until partitions) {
            // Another node handles and acknowledges the partition's next result.
            val next = (state.cursors[partition] + 1..partitionOf.size).firstOrNull { partitionOf[it - 1] == partition } ?: continue
            add { state.copy(handled = state.handled or (1 shl next), cursors = state.cursors.mapIndexed { i, cursor -> if (i == partition) next else cursor }) }
        }
        for (poll in state.underway) {
            val others = state.underway - poll
            when (poll.step) {
                // An acknowledged poll no longer needs its number, and a recorded one not its partitions.
                Step.SENT -> for (now in if (rule == PartitionsNow) subsets else subsets.takeLast(1)) {
                    add { acknowledged(state, nodeOf(poll.process), poll.acknowledge, now).copy(underway = others + poll.copy(step = Step.ACKNOWLEDGED, acknowledge = 0)) }
                }

                Step.ACKNOWLEDGED -> for (from in subsets.map { givenFrom(state, it) }.distinct()) {
                    val pending = pending(state, from)
                    for (limit in 1..pending.size) {
                        add { state.copy(underway = others + poll.copy(step = Step.FETCHED, from = from, results = pending.take(limit))) }
                    }
                }

                Step.FETCHED -> add {
                    state.copy(memories = recorded(state, nodeOf(poll.process), poll.from, poll.results), underway = others + poll.copy(step = Step.RECORDED, from = PartitionSet.of()))
                }

                Step.RECORDED -> for (handled in 1..poll.results.size) {
                    add { handled(state, poll.process, poll.results.take(handled)).copy(underway = others) }
                }
            }
            // The connection is gone, or the server stopped.
            add { state.copy(underway = others) }
        }
    }

    /** One process that polls in peace gets everything within a poll per result, and one to acknowledge the last. */
    private fun finishes(state: State): Boolean {
        val all = subsets.last()
        var now = state
        repeat(partitionOf.size * 2 + 1) {
            now = acknowledged(now, 0, now.acknowledges[0], all)
            val from = givenFrom(now, all)
            val results = pending(now, from)
            if (results.isEmpty()) return true
            now = handled(now.copy(memories = recorded(now, 0, from, results)), 0, results)
        }
        return false
    }

    private fun givenFrom(state: State, partitions: PartitionSet): PartitionSet {
        val oldest = pending(state, partitions).firstOrNull() ?: return partitions
        val known = if (historyKnown) historyStartsAfter.toLong() else 0L
        return UnacknowledgedBatches.givenFrom(partitions, oldest.toLong(), partitionOf[oldest - 1], known)
    }

    private fun pending(state: State, from: PartitionSet) = (1..partitionOf.size).filter { partitionOf[it - 1] in from && it > state.cursors[partitionOf[it - 1]] }

    private fun nodeOf(process: Int) = process % nodes

    private fun recorded(state: State, node: Int, from: PartitionSet, results: List<Int>) = state.memories.mapIndexed { i, memory ->
        when {
            i != node -> memory
            rule == LastBatch -> UnacknowledgedBatches(listOf(UnacknowledgedBatches.Batch(from, results.last().toLong())))
            else -> memory.delivered(from, results.last().toLong(), keep)
        }
    }

    /** [state] in 64 bits, and no two alike: the order of remembered batches and of polls does not matter. */
    private fun encoded(state: State): Long {
        var bits = 1L
        fun put(value: Int, size: Int) {
            check(value < 1 shl size && bits ushr (Long.SIZE_BITS - size) == 0L) { "The world is too large to encode" }
            bits = (bits shl size) or value.toLong()
        }
        state.cursors.forEach { put(it, 2) }
        state.acknowledges.forEach { put(it, 2) }
        put(state.handled shr 1, 3)
        for (memory in state.memories) {
            put(memory.forgottenUpTo.toInt(), 2)
            for (subset in subsets) put(memory.batches.filter { it.partitions == subset }.maxOfOrNull { it.upTo.toInt() } ?: 0, 2)
            check(memory.batches.distinctBy { it.partitions }.size == memory.batches.size) { "Two batches from the same partitions" }
        }
        val polls = state.underway.map { poll ->
            val results = poll.results.fold(0) { set, result -> set or (1 shl (result - 1)) }
            (((((((poll.process shl 2) or poll.step.ordinal) shl 2) or poll.acknowledge) shl 3) or poll.from.bits.toInt()) shl 3) or results
        }
        polls.sorted().forEach { put(it, 11) }
        return bits
    }

    /** A set of non-zero longs, without an object for each. */
    private class Seen {
        private var slots = LongArray(1 shl 16)
        var size = 0
            private set

        fun add(value: Long): Boolean {
            if (size * 2 >= slots.size) {
                val before = slots
                slots = LongArray(before.size * 2)
                for (one in before) if (one != 0L) slots[slotOf(one)] = one
            }
            val slot = slotOf(value)
            if (slots[slot] == value) return false
            slots[slot] = value
            size++
            return true
        }

        private fun slotOf(value: Long): Int {
            var slot = (value * -0x61c8864680b583ebL ushr 20).toInt() and (slots.size - 1)
            while (slots[slot] != 0L && slots[slot] != value) slot = (slot + 1) and (slots.size - 1)
            return slot
        }
    }

    private fun handled(state: State, process: Int, results: List<Int>) = state.copy(
        handled = results.fold(state.handled) { bits, result -> bits or (1 shl result) },
        acknowledges = state.acknowledges.mapIndexed { i, before -> if (i == process) results.last() else before },
    )

    private fun acknowledged(state: State, node: Int, sequence: Int, now: PartitionSet): State {
        if (sequence == 0) return state
        val partition = partitionOf[sequence - 1]
        if (rule != PartitionsNow && sequence <= state.cursors[partition]) return state
        val (covered, remaining) = rule.acknowledge(state.memories[node], state.memories.filterIndexed { i, _ -> i != node }, sequence.toLong(), partition, now)
        return state.copy(
            cursors = state.cursors.mapIndexed { i, cursor -> if (i in covered) maxOf(cursor, sequence) else cursor },
            memories = state.memories.mapIndexed { i, memory -> if (i == node) remaining else memory },
        )
    }
}

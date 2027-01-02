// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.domain

/** A set of partitions as one bit each, which fits a `BIGINT` while there are [Partition.TOTAL_PARTITIONS] of them. */
@JvmInline
value class PartitionSet(val bits: Long) {
    operator fun contains(partition: Int): Boolean = bits and (1L shl partition) != 0L

    infix fun intersect(other: PartitionSet): PartitionSet = PartitionSet(bits and other.bits)

    operator fun minus(other: PartitionSet): PartitionSet = PartitionSet(bits and other.bits.inv())

    fun isEmpty(): Boolean = bits == 0L

    /** In ascending order. */
    fun toList(): List<Int> = (0 until Long.SIZE_BITS).filter { it in this }

    companion object {
        init {
            check(Partition.TOTAL_PARTITIONS <= Long.SIZE_BITS) { "A PartitionSet holds ${Long.SIZE_BITS} partitions, not ${Partition.TOTAL_PARTITIONS}" }
        }

        fun of(partitions: Iterable<Int>): PartitionSet = PartitionSet(partitions.fold(0L) { bits, partition -> bits or (1L shl partition) })

        fun of(vararg partitions: Int): PartitionSet = of(partitions.asIterable())
    }
}

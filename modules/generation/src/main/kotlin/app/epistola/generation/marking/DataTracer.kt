// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.marking

import app.epistola.generation.expression.ExpressionEvaluator
import app.epistola.generation.expression.ExpressionLimitException
import java.util.Collections
import java.util.IdentityHashMap

/**
 * One read of the data by an expression.
 *
 * @property value What was read; null when there is nothing at [pointer]
 * @property presented Whether the value can reach the page, rather than only decide what does. True
 *   when that cannot be told
 * @property faults What is wrong with the data at [pointer]
 */
class DataUse(
    val pointer: String,
    val value: Any?,
    val presented: Boolean,
    val faults: List<DataFault>,
) {
    internal fun decidingIf(deciding: Boolean): DataUse = if (deciding && presented) DataUse(pointer, value, presented = false, faults) else this

    /** This read of a list to take the item at [index] from it, which a list with too few items may still have. */
    internal fun takingItem(index: Int): DataUse = if (value is TracedList && index < value.size) withoutLackingItems() else this

    internal fun withoutLackingItems(): DataUse = if (faults.none { it.lacking is DataFault.Lacking.Items }) {
        this
    } else {
        DataUse(pointer, value, presented, faults.filterNot { it.lacking is DataFault.Lacking.Items })
    }
}

/** Each use once; the value is left out, since comparing objects of the data would read them. */
private fun List<DataUse>.distinctUses(): List<DataUse> = distinctBy { Triple(it.pointer, it.presented, it.faults) }

/**
 * A value together with the reads it came from: the outcome of a traced expression, and what a loop
 * variable or a stencil parameter holds in a marked render, so its origin is known where it is used.
 */
class Traced(val value: Any?, val uses: List<DataUse>) {
    /** Every read, in order, also when it was made before. */
    internal var reads: List<DataUse> = uses
        private set

    /** The objects the expression built, by what it gave for them. */
    private var built: Map<Any, BuiltObject> = emptyMap()

    internal constructor(value: Any?, uses: List<DataUse>, reads: List<DataUse>, built: Map<Any, BuiltObject>) : this(value, uses) {
        this.reads = reads
        this.built = built
    }

    /** [item] as the object this expression built, or one before it did; null when it is something else. */
    internal fun builtObject(item: Any?): BuiltObject? = item as? BuiltObject ?: item?.let(built::get)

    /** The value to show: null when it stands for data that is not there. */
    val shown: Any? get() = value.takeUnless { it is AbsentValue }

    val missing: List<DataFault> by lazy { faults(DataFault.Kind.MISSING) }
    val invalid: List<DataFault> by lazy { faults(DataFault.Kind.INVALID) }

    val usesData: Boolean get() = uses.isNotEmpty()

    /** Whether the value itself comes from the data. */
    val presented: Boolean get() = uses.any { it.presented }

    /** Whether data decided the value without being it. */
    val evaluated: Boolean get() = uses.any { !it.presented }

    /** The faults of [kind], each at its most precise: `/customer/name` rather than also `/customer`. */
    private fun faults(kind: DataFault.Kind): List<DataFault> {
        val all = uses.flatMapTo(LinkedHashSet()) { it.faults }.filter { it.kind == kind }
        val around = DataPointers.ancestors(all.map { it.pointer })
        return all.filterNot { it.pointer in around }
    }

    /** The places in the data this came from, each at its most precise. */
    fun pointers(): Set<String> {
        val all = uses.mapTo(LinkedHashSet()) { it.pointer }
        return all - DataPointers.ancestors(all)
    }
}

/**
 * Follows the data through a render's expressions, so that each place in the document knows which data
 * it shows or depends on, and what is wrong with that data.
 *
 * The data is wrapped once ([wrap]); the wrappers are ordinary maps and lists to an expression
 * evaluator, and report what is read from them while an expression is being evaluated ([trace]).
 * Reading them at any other time reports nothing.
 *
 * For one render on one thread.
 */
class DataTracer(faults: List<DataFault>, private val maxReads: Int = MAX_READS) {
    private val faultsAt: Map<String, List<DataFault>> = faults.groupBy { it.pointer }
    private val faultsIn: Map<String, List<DataFault>> = faults.filter { it.pointer.isNotEmpty() }.groupBy { it.pointer.substringBeforeLast('/') }
    private var recording: MutableList<DataUse>? = null
    private var built: MutableMap<Any, BuiltObject> = IdentityHashMap()

    /** Whether what is read now only decides something. Set by the evaluator that knows. */
    internal var deciding: Boolean = false

    /** Whether what is read now is the evaluator's own business, such as checking or converting values. */
    internal var paused: Boolean = false

    /** The data of a render, traced. */
    fun wrap(data: Map<String, Any?>): Map<String, Any?> = data as? TracedObject ?: TracedObject(this, "", data)

    internal fun marks(kind: DataFault.Kind): Boolean = faultsAt.values.any { faults -> faults.any { it.kind == kind } }

    /** Runs [evaluation], which returns a value, and collects what it reads. */
    fun trace(evaluation: () -> Any?): Traced {
        val outer = recording
        val outerDeciding = deciding
        val outerPaused = paused
        val outerBuilt = built
        val uses = mutableListOf<DataUse>()
        try {
            recording = uses
            built = IdentityHashMap()
            deciding = false
            paused = false
            val value = evaluation()
            return Traced(value, uses.distinctUses(), uses, built)
        } finally {
            recording = outer
            built = outerBuilt
            deciding = outerDeciding
            paused = outerPaused
        }
    }

    /** How much was read so far, to tell later what was read [since]. */
    internal fun position(): Int = recording?.size ?: 0

    internal fun since(position: Int): List<DataUse> = recording?.let { it.subList(position, it.size).toList() }.orEmpty()

    /** What was read since [position] was a list, to take the item at [index] from it. */
    internal fun tookItem(position: Int, index: Int) {
        recording?.let { it.subList(position, it.size).replaceAll { use -> use.takingItem(index) } }
    }

    /** For an evaluator that goes through a list only by the index of an item: lists it got an item from lack nothing for it. */
    internal fun tookItems() {
        val reads = recording ?: return
        reads.forEachIndexed { at, use ->
            val list = use.value as? TracedList ?: return@forEachIndexed
            if (reads.drop(at + 1).any { it.pointer.startsWith("${list.pointer}/") }) reads[at] = use.withoutLackingItems()
        }
    }

    /** The expression built [value], each member from [uses] of its own. */
    internal fun built(value: Map<*, *>, uses: List<List<DataUse>>) {
        // Told apart by their order; when that does not add up, each member may have come from any of them.
        val ofMember = if (uses.size == value.size) uses else List(value.size) { uses.flatten() }
        built[value] = BuiltObject(this, value.entries.mapIndexed { at, (key, member) -> key.toString() to BuiltObject.Member(withBuiltObjects(member), ofMember[at]) }.toMap(LinkedHashMap()))
    }

    private fun withBuiltObjects(value: Any?): Any? = when (value) {
        is TracedNode -> value
        is Map<*, *> -> built[value] ?: value
        is List<*> -> if (value.any { it is Map<*, *> && it in built }) value.map(::withBuiltObjects) else value
        else -> value
    }

    /** [outcome] without what was read only for the objects it built, which mark that themselves. */
    internal fun aroundItems(outcome: Traced, items: List<Any?>): Traced {
        val inside = Collections.newSetFromMap(IdentityHashMap<DataUse, Boolean>())
        items.forEach { item -> outcome.builtObject(item)?.uses?.let(inside::addAll) }
        return if (inside.isEmpty()) outcome else Traced(outcome.value, outcome.reads.filterNot { it in inside }.distinctUses())
    }

    /** Runs [block] without recording what it reads. */
    internal fun <T> untraced(block: () -> T): T {
        val outer = recording
        recording = null
        try {
            return block()
        } finally {
            recording = outer
        }
    }

    /** [outcome] as text, counting everything inside an object or list that is written out as read. */
    fun text(outcome: Traced): Pair<Traced, String> {
        val value = outcome.shown
        if (value !is Map<*, *> && value !is List<*>) return outcome to ExpressionEvaluator.valueToString(value)
        var text = ""
        val written = trace { text = ExpressionEvaluator.valueToString(value) }
        val whole = Traced(value, (outcome.uses + written.uses).distinctUses())
        return whole to if (whole.invalid.isEmpty()) text else untraced { json(value) }
    }

    /** [outcome] including everything inside its value, for a value that is rendered as a whole. */
    fun whole(outcome: Traced): Traced = Traced(outcome.value, (outcome.uses + trace { touch(outcome.shown) }.uses).distinctUses())

    private fun touch(value: Any?) {
        when (value) {
            is Map<*, *> -> value.values.forEach(::touch)
            is Iterable<*> -> value.forEach(::touch)
        }
    }

    /**
     * The items a list expression gave, each as the value of the loop variable: an object of the data
     * knows its own place, any other value takes the reads it was found in.
     */
    fun items(outcome: Traced, items: List<Any?>): List<Any?> = untraced {
        val list = items as? TracedNode
        val origins by lazy { ScalarOrigins(outcome, items) }
        items.mapIndexed { index, item ->
            when (item) {
                is TracedNode -> item
                is AbsentValue -> Traced(item, listOf(DataUse(item.fault.pointer, null, presented = true, listOf(item.fault))))
                else -> outcome.builtObject(item) ?: Traced(item, if (list != null) usesInList(list, index, item) else origins.next(item))
            }
        }
    }

    private fun usesInList(list: TracedNode, index: Int, item: Any?): List<DataUse> {
        val at = DataPointers.child(list.pointer, index)
        return listOf(DataUse(at, item, presented = true, wholeFaults(at)))
    }

    /**
     * Which reads each text, number or boolean among [items] came from, asked for in their order. Values
     * are looked up once for all items, and items share what they were found in: a list of the same value
     * a thousand times must not keep a thousand reads for each.
     */
    private class ScalarOrigins(private val outcome: Traced, items: List<Any?>) {
        private val reads: Map<Any, List<DataUse>> = outcome.uses.filter { it.presented && isScalar(it.value) }.groupBy { it.value!! }
        private val total: Map<Any?, Int> = items.filter(::isScalar).groupingBy { it }.eachCount()
        private val seen = HashMap<Any?, Int>()

        fun next(item: Any?): List<DataUse> {
            if (!isScalar(item)) return outcome.uses
            val found = reads[item] ?: return outcome.uses
            val nth = seen.merge(item, 1, Int::plus)!! - 1
            // Read as often as it occurs, so in the same order; otherwise it may be any of them.
            return if (found.size == total[item]) listOf(found[nth]) else found
        }

        private fun isScalar(value: Any?) = value is String || value is Number || value is Boolean
    }

    /**
     * The loop variable of the one item that stands in for [fault]: every value read from it is at
     * fault. A list that lacks items names the item's own place in it.
     */
    fun placeholderItem(fault: DataFault, index: Int): Traced {
        val inList = fault.kind == DataFault.Kind.MISSING && (fault.lacking is DataFault.Lacking.Items)
        val own = if (inList) DataFault(DataPointers.child(fault.pointer, index), fault.kind) else DataFault(fault.pointer, fault.kind)
        return Traced(AbsentValue(this, own, named = inList), listOf(DataUse(own.pointer, null, presented = true, listOf(own))))
    }

    internal fun read(pointer: String, value: Any?, faults: List<DataFault> = wholeFaults(pointer)) {
        if (!paused) record(DataUse(pointer, value, presented = !deciding, faults))
    }

    internal fun readIfAtFault(pointer: String, value: Any?) {
        wholeFaults(pointer).takeIf { it.isNotEmpty() }?.let { read(pointer, value, it) }
    }

    /** The faults of the value at [pointer] itself. An object with too few members is fine for the ones it has. */
    private fun wholeFaults(pointer: String): List<DataFault> = faultsAt[pointer]?.filterNot { it.lacking == DataFault.Lacking.Members }.orEmpty()

    internal fun readAgain(uses: List<DataUse>) {
        if (!paused) uses.forEach { record(it.decidingIf(deciding)) }
    }

    /** What an expression reads is kept until it is done, unlike the values themselves, so it is bounded. */
    private fun record(use: DataUse) {
        val reads = recording ?: return
        if (reads.size >= maxReads) throw ExpressionLimitException("it reads the data more than $maxReads times, too often for a preview that marks it")
        reads += use
    }

    /** What a variable holds, without reading it. */
    internal fun peek(held: Any?): Any? = if (held is Traced) held.value else held

    /** Reads the variable a [Traced] or a part of the data is held in. */
    internal fun readVariable(held: Any?): Any? = when (held) {
        is Traced -> {
            readAgain(held.uses)
            held.value
        }

        is TracedNode -> held.also { read(it.pointer, it) }

        else -> held
    }

    /** The value at [pointer], where the data holds [raw]. */
    internal fun child(pointer: String, raw: Any?): Any? {
        faultsAt[pointer]?.firstOrNull { it.kind == DataFault.Kind.MISSING && (it.lacking == null || raw == null) }
            ?.let { return AbsentValue(this, it, named = true) }
        return when (raw) {
            is Map<*, *> ->
                @Suppress("UNCHECKED_CAST")
                TracedObject(this, pointer, raw as Map<String, Any?>)

            is List<*> -> TracedList(this, pointer, raw)

            else -> raw
        }
    }

    /** Reports the faults of members that are not there, for a read of all of the object at [pointer]. */
    internal fun readAbsentMembers(pointer: String, present: Set<String>) {
        if (recording == null || paused) return
        val absent = faultsIn[pointer] ?: return
        val there = present.mapTo(HashSet()) { DataPointers.child(pointer, it) }
        absent.filter { it.pointer !in there }.groupBy { it.pointer }.forEach { (at, faults) -> read(at, null, faults) }
    }

    internal fun faultLackingMembers(pointer: String): List<DataFault> = faultsAt[pointer].orEmpty().filter { it.lacking == DataFault.Lacking.Members }

    /** [value] as it was supplied. */
    private fun json(value: Any?): String = when (value) {
        null -> "null"
        is String -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        is Map<*, *> -> value.entries.joinToString(", ", "{", "}") { (key, member) -> "\"$key\": ${json(member)}" }
        is Iterable<*> -> value.joinToString(", ", "[", "]") { json(it) }
        else -> value.toString()
    }

    companion object {
        /** Reads one expression may make: ample for a total over a hundred thousand rows. */
        const val MAX_READS = 500_000
    }
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.marking

import app.epistola.generation.expression.ExpressionEvaluator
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
 * Stands where the data has nothing (or nothing usable) and something is needed. Any member of it is
 * just as absent, so an expression that goes on into a missing object still names what it wanted.
 */
class AbsentValue internal constructor(
    private val tracer: DataTracer,
    internal val fault: DataFault,
    /** False when every member is absent because of [fault] itself, which then stays the one named. */
    private val named: Boolean,
) : AbstractMap<String, Any?>() {
    override val entries: Set<Map.Entry<String, Any?>> get() = emptySet()

    override fun get(key: String): Any {
        val member = if (named) AbsentValue(tracer, DataFault(DataPointers.child(fault.pointer, key), fault.kind), named = true) else this
        tracer.read(member.fault.pointer, null, listOf(member.fault))
        return member
    }

    override fun toString(): String = ""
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
class DataTracer(faults: List<DataFault>) {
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
        items.mapIndexed { index, item ->
            when (item) {
                is TracedNode -> item
                is AbsentValue -> Traced(item, listOf(DataUse(item.fault.pointer, null, presented = true, listOf(item.fault))))
                else -> outcome.builtObject(item) ?: Traced(item, usesOfItem(outcome, items, index, item))
            }
        }
    }

    private fun usesOfItem(outcome: Traced, items: List<Any?>, index: Int, item: Any?): List<DataUse> {
        if (items is TracedList) return listOf(DataUse(DataPointers.child(items.pointer, index), item, presented = true, wholeFaults(DataPointers.child(items.pointer, index))))
        val found = if (item is String || item is Number || item is Boolean) outcome.uses.filter { it.presented && it.value == item } else emptyList()
        return found.ifEmpty { outcome.uses }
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
        if (!paused) recording?.add(DataUse(pointer, value, presented = !deciding, faults))
    }

    internal fun readIfAtFault(pointer: String, value: Any?) {
        wholeFaults(pointer).takeIf { it.isNotEmpty() }?.let { read(pointer, value, it) }
    }

    /** The faults of the value at [pointer] itself. An object with too few members is fine for the ones it has. */
    private fun wholeFaults(pointer: String): List<DataFault> = faultsAt[pointer].orEmpty().filterNot { it.lacking == DataFault.Lacking.Members }

    internal fun readAgain(uses: List<DataUse>) {
        if (!paused) uses.forEach { recording?.add(it.decidingIf(deciding)) }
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
}

/** A part of the data that knows its place in it. */
internal sealed interface TracedNode {
    val pointer: String
}

internal class TracedObject(
    private val tracer: DataTracer,
    override val pointer: String,
    private val raw: Map<String, Any?>,
) : AbstractMap<String, Any?>(),
    TracedNode {
    private val children = HashMap<String, Any?>()

    override val size: Int get() = raw.size

    /** The names it has. Who asks for them goes through all of its members, so the ones it lacks count too. */
    override val keys: Set<String>
        get() {
            readAbsentMembers()
            return present
        }

    /** The names it has, without going through its members. */
    val present: Set<String> get() = raw.keys

    override fun isEmpty(): Boolean = raw.isEmpty()

    override fun containsKey(key: String): Boolean = raw.containsKey(key)

    override fun get(key: String): Any? {
        val at = DataPointers.child(pointer, key)
        val value = children.getOrPut(key) { tracer.child(at, raw[key]) }
        tracer.read(at, value)
        // Nothing names the data as a whole, so what is wrong with it goes with each of its members.
        if (pointer.isEmpty()) tracer.readIfAtFault(pointer, null)
        // A member the object does not have may be one of those it has too few of.
        if (!raw.containsKey(key)) tracer.faultLackingMembers(pointer).takeIf { it.isNotEmpty() }?.let { tracer.read(pointer, null, it) }
        return value
    }

    override val entries: Set<Map.Entry<String, Any?>>
        get() {
            readAbsentMembers()
            return raw.keys.mapTo(LinkedHashSet()) { Member(it) }
        }

    private fun readAbsentMembers() {
        tracer.readAbsentMembers(pointer, raw.keys)
        tracer.faultLackingMembers(pointer).takeIf { it.isNotEmpty() }?.let { tracer.read(pointer, null, it) }
    }

    private inner class Member(override val key: String) : Map.Entry<String, Any?> {
        override val value: Any? get() = this@TracedObject[key]

        override fun equals(other: Any?): Boolean = other is Map.Entry<*, *> && other.key == key && other.value == value

        override fun hashCode(): Int = key.hashCode() xor (value?.hashCode() ?: 0)

        override fun toString(): String = "$key=$value"
    }
}

internal class TracedList(
    private val tracer: DataTracer,
    override val pointer: String,
    private val raw: List<Any?>,
) : AbstractList<Any?>(),
    TracedNode {
    private val children = arrayOfNulls<Any?>(raw.size)
    private val wrapped = BooleanArray(raw.size)

    override val size: Int get() = raw.size

    override fun get(index: Int): Any? {
        val at = DataPointers.child(pointer, index)
        if (!wrapped[index]) {
            children[index] = tracer.child(at, raw[index])
            wrapped[index] = true
        }
        val value = children[index]
        // Passing over an object on the way to one of its members is not a use of all of it, unless it is at fault itself.
        if (value !is TracedNode) tracer.read(at, value) else tracer.readIfAtFault(at, value)
        return value
    }
}

/** An object an expression built from the data, such as `{"total": price * 2}`, that knows what each member came from. */
internal class BuiltObject(private val tracer: DataTracer, private val members: Map<String, Member>) : AbstractMap<String, Any?>() {
    class Member(val value: Any?, val uses: List<DataUse>)

    val uses: List<DataUse> get() = members.values.flatMap { it.uses }

    override val size: Int get() = members.size

    override fun containsKey(key: String): Boolean = members.containsKey(key)

    override fun get(key: String): Any? = members[key]?.let { member -> member.value.also { tracer.readAgain(member.uses) } }

    override val entries: Set<Map.Entry<String, Any?>>
        get() = members.keys.mapTo(LinkedHashSet()) { java.util.AbstractMap.SimpleImmutableEntry(it, get(it)) }
}

/**
 * What an expression sees at its top level in a marked render: the names in [variables] (loop
 * variables, stencil parameters, `sys`) over the names of [data].
 *
 * @param nullIsAbsent Whether a variable without a value is not there at all
 */
internal class TracedScope(
    private val tracer: DataTracer,
    private val variables: Map<String, Any?>,
    private val data: Map<String, Any?>,
    private val nullIsAbsent: Boolean = false,
) : AbstractMap<String, Any?>() {
    override val keys: Set<String> get() = data.keys + variables.keys.filter(::has)
    override val size: Int get() = present.size

    override fun isEmpty(): Boolean = present.isEmpty()

    override fun containsKey(key: String): Boolean = if (key in variables) has(key) else data.containsKey(key)

    override fun get(key: String): Any? = if (key in variables) tracer.readVariable(variables[key]) else data[key]

    override val entries: Set<Map.Entry<String, Any?>>
        get() = keys.mapTo(LinkedHashSet()) { java.util.AbstractMap.SimpleImmutableEntry(it, get(it)) }

    /** The names there are, without going through the members of the data. */
    private val present: Set<String> get() = ((data as? TracedObject)?.present ?: data.keys) + variables.keys.filter(::has)

    private fun has(key: String): Boolean = !nullIsAbsent || variables[key].let { if (it is Traced) it.value else it } != null
}

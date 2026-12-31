// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.marking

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

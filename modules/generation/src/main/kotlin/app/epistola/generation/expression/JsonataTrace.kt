// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.expression

import app.epistola.generation.marking.DataTracer
import app.epistola.generation.marking.DataUse
import com.dashjoin.jsonata.Jsonata.EntryCallback
import com.dashjoin.jsonata.Jsonata.ExitCallback
import com.dashjoin.jsonata.Jsonata.Frame
import com.dashjoin.jsonata.Parser.Symbol
import com.dashjoin.jsonata.Utils
import java.lang.reflect.Field
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Tells a [DataTracer] what one JSONata evaluation reads, and which of it only decides the result:
 * the condition of `? :`, a `[filter]`, the terms of a sort. Everything else can reach the result.
 *
 * It listens on JSONata's own evaluation callbacks, so it sees the expression as it is evaluated: the
 * branch not taken is not read.
 */
internal class JsonataTrace(private val tracer: DataTracer, private val variables: Map<String, Any?>) {
    private val decidingSymbols: MutableSet<Symbol> = Collections.newSetFromMap(IdentityHashMap())
    private val evaluating = ArrayDeque<Evaluating>()
    private var decidingDepth = 0

    /** Runs [evaluation], recording only between the outermost entry and exit of the expression. */
    fun run(evaluation: () -> Any?): Any? {
        tracer.paused = true
        try {
            return evaluation()
        } finally {
            tracer.paused = false
            tracer.deciding = false
        }
    }

    /** Listens on [frame], after the callbacks already there, which keep an expression within its bounds. */
    fun attach(frame: Frame) {
        variables.forEach { (name, held) -> frame.bind(name, tracer.peek(held)) }
        val entry = frame.lookup(ENTRY) as? EntryCallback
        val exit = frame.lookup(EXIT) as? ExitCallback
        frame.setEvaluateEntryCallback { symbol, input, environment ->
            entry?.callback(symbol, input, environment)
            enter(symbol)
        }
        frame.setEvaluateExitCallback { symbol, input, environment, result ->
            exit?.callback(symbol, input, environment, result)
            exit(symbol, result)
        }
    }

    private fun enter(symbol: Symbol) {
        evaluating.addLast(Evaluating(symbol, tracer.position()))
        if (symbol in decidingSymbols) decidingDepth++
        decidingSymbols += SymbolParts.deciding(symbol)
        tracer.paused = false
        tracer.deciding = decidingDepth > 0
        SymbolParts.variable(symbol)?.takeIf { it in variables }?.let { tracer.readVariable(variables[it]) }
    }

    private fun exit(symbol: Symbol, result: Any?) {
        val done = evaluating.removeLast()
        SymbolParts.firstIndex(symbol)?.let { tracer.tookItem(done.position, it) }
        if (result is Map<*, *> && done.isObject) tracer.built(result, done.memberUses)
        // JSONata leaves out a member without a value.
        if (result != null && !(Utils.isSequence(result) && (result as List<*>).isEmpty())) {
            evaluating.lastOrNull()?.takeIf { symbol in it.members }?.memberUses?.add(tracer.since(done.position))
        }
        if (symbol in decidingSymbols) decidingDepth--
        tracer.deciding = decidingDepth > 0
        tracer.paused = evaluating.isEmpty()
    }

    /** A part of the expression being evaluated, since [position] in what is read. */
    private class Evaluating(symbol: Symbol, val position: Int) {
        /** The values of the members, when this builds an object. */
        val members: List<Symbol> = SymbolParts.members(symbol)
        val isObject: Boolean get() = members.isNotEmpty()

        /** What each of the members that have a value was made from, in their order. */
        val memberUses = mutableListOf<List<DataUse>>()
    }

    private companion object {
        const val ENTRY = "__evaluate_entry"
        const val EXIT = "__evaluate_exit"
    }
}

/**
 * The parts of a parsed expression JSONata keeps to itself, read by reflection. Were a field renamed,
 * nothing would be known to decide only, and every use would count as presented: the safe side, and
 * `JsonataTraceTest` fails.
 */
private object SymbolParts {
    private val type = field("type")
    private val value = field("value")
    private val condition = field("condition")
    private val predicate = field("predicate")
    private val steps = field("steps")
    private val terms = field("terms")
    private val expression = field("expression")

    /** The parts of [symbol] whose value decides its result without being it. */
    fun deciding(symbol: Symbol): List<Symbol> = buildList {
        if (type(symbol) == "condition") (condition(symbol) as? Symbol)?.let(::add)
        addAll(filters(symbol))
        symbols(steps(symbol)).forEach { step ->
            addAll(filters(step))
            symbols(terms(step)).mapNotNullTo(this) { expression(it) as? Symbol }
        }
    }

    /** The name of the variable [symbol] reads, or null when it is something else. */
    fun variable(symbol: Symbol): String? = if (type(symbol) == "variable") value(symbol) as? String else null

    /** The index in `list[0]`. One from the end depends on the whole list, so it is left out. */
    fun firstIndex(symbol: Symbol): Int? {
        if (type(symbol) != "name" && type(symbol) != "variable") return null
        val filter = (symbols(predicate(symbol)) + symbols(symbol.stages)).firstOrNull()?.expr as? Symbol ?: return null
        return if (type(filter) == "number") (value(filter) as? Number)?.toInt()?.takeIf { it >= 0 } else null
    }

    /** The values of the object [symbol] builds: `{"name": value}`, also when it groups a list. */
    fun members(symbol: Symbol): List<Symbol> = ((symbol.group ?: symbol).lhsObject).orEmpty().mapNotNull { it.getOrNull(1) }

    private fun filters(symbol: Symbol): List<Symbol> = (symbols(predicate(symbol)) + symbols(symbol.stages)).mapNotNull { it.expr as? Symbol }

    private fun symbols(list: Any?): List<Symbol> = (list as? List<*>)?.filterIsInstance<Symbol>().orEmpty()

    private operator fun Field?.invoke(symbol: Symbol): Any? = this?.get(symbol)

    private fun field(name: String): Field? = runCatching { Symbol::class.java.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
}

// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.validation

import com.networknt.schema.regex.RegularExpression
import com.networknt.schema.regex.RegularExpressionFactory
import com.networknt.schema.regex.RegularExpressions
import java.util.regex.Pattern

/**
 * Evaluates a JSON Schema's `pattern`, `patternProperties` and `format: regex` keywords with a step
 * budget.
 *
 * Data contracts are author-supplied, so their regular expressions are untrusted. `java.util.regex`
 * backtracks without limit, and a pattern such as `^(a|aa){0,10000}$` keeps the thread at full CPU
 * for days on a short input. A virtual thread doing that never yields its carrier thread.
 *
 * Each character the matcher reads costs one step, and backtracking reads characters again. The
 * steps of every match in one validation run are counted together ([RegexBudget.run]); a match
 * outside a run gets a budget of its own. Over budget, matching throws
 * [RegexBudgetExceededException], which [JsonSchemaValidator] reports as invalid.
 *
 * Patterns compile exactly as networknt's JDK engine compiles them, so `$` and `\p{…}` keep their
 * JSON Schema meaning.
 */
internal class BoundedRegularExpressionFactory : RegularExpressionFactory {
    override fun getRegularExpression(regex: String): RegularExpression {
        val pattern = compile(regex)
        return RegularExpression { value -> RegexBudget.match(pattern, value) }
    }

    companion object {
        /** Compiles [regex] as the validator does; throws [java.util.regex.PatternSyntaxException]. */
        fun compile(regex: String): Pattern = Pattern.compile(
            RegularExpressions.replaceLongformCharacterProperties(RegularExpressions.replaceDollarAnchors(regex)),
        )
    }
}

/** Thrown when evaluating a schema's regular expressions takes more steps than [RegexBudget.MAX_STEPS]. */
internal class RegexBudgetExceededException(val pattern: String) : RuntimeException("Evaluating the regular expression \"${pattern.take(80)}\" is too expensive")

internal object RegexBudget {
    /**
     * Steps per validation run. A linear pattern reads each character once, so a megabyte of text
     * costs about a million steps; ten million take well under a second on current hardware.
     */
    const val MAX_STEPS = 10_000_000L

    private val current = ThreadLocal<Counter>()

    /** Runs [block] with one shared step budget for every regular expression it evaluates. */
    fun <T> run(block: () -> T): T {
        if (current.get() != null) return block()
        current.set(Counter())
        try {
            return block()
        } finally {
            current.remove()
        }
    }

    fun match(pattern: Pattern, value: String): Boolean {
        val counter = current.get() ?: Counter()
        return pattern.matcher(CountingCharSequence(value, counter, pattern)).find()
    }

    private class Counter {
        var steps = 0L
    }

    private class CountingCharSequence(
        private val text: CharSequence,
        private val counter: Counter,
        private val pattern: Pattern,
    ) : CharSequence {
        override val length: Int get() = text.length

        override fun get(index: Int): Char {
            if (++counter.steps > MAX_STEPS) throw RegexBudgetExceededException(pattern.pattern())
            return text[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = CountingCharSequence(text.subSequence(startIndex, endIndex), counter, pattern)

        override fun toString(): String = text.toString()
    }
}

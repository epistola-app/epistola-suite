// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.pdf

import java.time.Duration

/**
 * The budget of one render as a whole (EPIS-2026-009).
 *
 * Expressions are bounded one at a time; a document was not. A loop renders every element of its
 * array and nested loops multiply, and layout time grows quadratically with the number of
 * elements: 20,000 paragraphs take about ten seconds and 80,000 several minutes, and a template looping over request data lets any
 * caller choose that number. So a render stops once it has rendered [maxElements] nodes and loop
 * iterations, or once it has run for [timeout].
 */
data class RenderLimits(
    /** Nodes rendered plus loop iterations, per rendering pass. */
    val maxElements: Int = DEFAULT_MAX_ELEMENTS,
    /** How long one render may take in all, checked between nodes and between laid-out elements. */
    val timeout: Duration = DEFAULT_TIMEOUT,
) {
    init {
        require(maxElements > 0) { "maxElements must be positive" }
        require(!timeout.isNegative && !timeout.isZero) { "timeout must be positive" }
    }

    companion object {
        const val DEFAULT_MAX_ELEMENTS = 20_000
        val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(15)
        val DEFAULT = RenderLimits()
    }
}

/**
 * A render stopped by its [RenderLimits].
 *
 * @property timedOut Whether it ran past [RenderLimits.timeout]. That depends on how busy the machine is,
 *   so the same document may render the next time; one with too many elements never will.
 */
class RenderLimitExceededException(message: String, val timedOut: Boolean = false) : RuntimeException(message)

/**
 * What one rendering pass has spent of its [RenderLimits]. Created per pass, so a two-pass render
 * counts each pass on its own; the deadline is the render's, shared by its passes. Monotonic time,
 * not application time: this measures how long the work runs.
 */
class RenderBudget internal constructor(
    private val maxElements: Int,
    private val deadlineNanos: Long?,
    private val timeout: Duration?,
) {
    private var elements = 0

    /** Counts one rendered node or loop iteration, and checks the deadline. */
    fun charge() {
        if (++elements > maxElements) {
            throw RenderLimitExceededException(
                "The document is too large to render: it has more than $maxElements elements. Make the data or the template's loops smaller.",
            )
        }
        checkDeadline()
    }

    /** Throws once the render has run past its deadline. */
    fun checkDeadline() {
        if (deadlineNanos != null && System.nanoTime() - deadlineNanos > 0) {
            throw RenderLimitExceededException("The document took longer than ${timeout!!.toSeconds()} seconds to render, so it was stopped.", timedOut = true)
        }
    }

    internal companion object {
        fun of(limits: RenderLimits, deadlineNanos: Long): RenderBudget = RenderBudget(limits.maxElements, deadlineNanos, limits.timeout)

        /** For a render context built outside [DirectPdfRenderer.render] (tests, measuring). */
        fun unlimited(): RenderBudget = RenderBudget(Int.MAX_VALUE, null, null)
    }
}

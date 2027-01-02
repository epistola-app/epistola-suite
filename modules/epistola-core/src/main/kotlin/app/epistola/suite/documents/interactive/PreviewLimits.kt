// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.interactive

import app.epistola.suite.common.ids.GenerationRequestKey
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import java.time.Duration
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger

/**
 * Who may preview a form right now, on this node. Checking the data comes first and is all a refused
 * preview costs: each form one at a time and [checksPerMinute] a minute. Then who may render: each form
 * one at a time and [perMinute] a minute, and all forms together at most [nodeConcurrency] at once. A preview renders on the request
 * thread, outside the job queue and its admission control, so the node-wide bound is what keeps
 * previews from crowding out the queue's renders. The per-form counters live in bounded caches, so
 * forms nobody previews any more cost nothing.
 */
class PreviewLimits(
    private val perMinute: Int,
    private val checksPerMinute: Int,
    nodeConcurrency: Int,
    ticker: Ticker = Ticker.systemTicker(),
) {
    private val node = Semaphore(nodeConcurrency)
    private val inFlight = Caffeine.newBuilder().maximumSize(MAX_TRACKED_FORMS).expireAfterAccess(Duration.ofMinutes(10)).ticker(ticker)
        .build<GenerationRequestKey, Semaphore>()
    private val renders = countsPerMinute(ticker)
    private val checks = countsPerMinute(ticker)

    /**
     * Runs [check] on [form]'s data when the form may have it checked, and returns its result; null when
     * it may not. It takes no slot of the node, so a wrong value is pointed out however busy the node is.
     */
    fun <T : Any> withinCheckLimits(form: GenerationRequestKey, check: () -> T): T? {
        if (countOver(checks, form, checksPerMinute)) return null
        return oneAtATime(form, check)
    }

    /** Runs [render] when [form] is within every limit, and returns its result; null when it is not. */
    fun <T : Any> withinLimits(form: GenerationRequestKey, render: () -> T): T? {
        if (countOver(renders, form, perMinute)) return null
        return oneAtATime(form) {
            if (!node.tryAcquire()) return@oneAtATime null
            try {
                render()
            } finally {
                node.release()
            }
        }
    }

    private fun countOver(counts: Cache<GenerationRequestKey, AtomicInteger>, form: GenerationRequestKey, limit: Int): Boolean = counts.get(form) { AtomicInteger() }.incrementAndGet() > limit

    private fun <T : Any> oneAtATime(form: GenerationRequestKey, work: () -> T?): T? {
        val gate = inFlight.get(form) { Semaphore(1) }
        if (!gate.tryAcquire()) return null
        try {
            return work()
        } finally {
            gate.release()
        }
    }

    private companion object {
        const val MAX_TRACKED_FORMS = 10_000L

        fun countsPerMinute(ticker: Ticker): Cache<GenerationRequestKey, AtomicInteger> = Caffeine.newBuilder()
            .maximumSize(MAX_TRACKED_FORMS).expireAfterWrite(Duration.ofMinutes(1)).ticker(ticker).build()
    }
}

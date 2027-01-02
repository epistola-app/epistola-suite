// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component

/**
 * Whether consumers of the collect feed get on. See `docs/collect.md`, "What to watch".
 *
 * Tags are an outcome only, never a tenant, a consumer or a node.
 */
@Component
class CollectMetrics(private val meterRegistry: MeterRegistry) {

    enum class Acknowledgement(val outcome: String) {
        /** It covered the batch it was about, up to the result it named. */
        APPLIED("applied"),

        /** Which batch it was about was not certain: it covered what it certainly was, the rest is delivered again. */
        PARTIAL("partial"),

        /** Its result was acknowledged already. Clients repeat theirs on every poll. */
        REPEATED("repeated"),

        /** It named no result of this tenant that is still kept. */
        UNKNOWN("unknown"),
    }

    fun acknowledged(how: Acknowledgement) = count(ACKNOWLEDGEMENTS, "Acknowledgements by collector nodes, by what they did", how.outcome)

    /** A batch was delivered; [again] when it ends where one the node has not acknowledged ends. */
    fun delivered(again: Boolean) = count(DELIVERIES, "Batches given to collector nodes: new ones, and ones given again", if (again) "again" else "new")

    private fun count(name: String, description: String, outcome: String) = Counter.builder(name)
        .description(description)
        .tag("outcome", outcome)
        .register(meterRegistry)
        .increment()

    companion object {
        const val ACKNOWLEDGEMENTS: String = "epistola.collect.acknowledgements"
        const val DELIVERIES: String = "epistola.collect.deliveries"
    }
}

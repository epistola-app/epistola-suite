// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect.maintenance

import app.epistola.suite.cluster.schedules.ClusterScheduledTask
import app.epistola.suite.cluster.schedules.ClusterScheduledTaskDefinition
import app.epistola.suite.cluster.schedules.ClusterScheduledTaskExecutionScope
import app.epistola.suite.cluster.schedules.ClusterScheduledTaskHandler
import app.epistola.suite.cluster.schedules.ClusterScheduledTaskSchedule
import app.epistola.suite.generation.collect.CollectProperties
import app.epistola.suite.observability.recordScheduledTask
import io.micrometer.core.instrument.MeterRegistry
import org.jdbi.v3.core.Jdbi
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.stereotype.Component

/**
 * Daily DELETE for `consumer_node_assignments` rows whose last heartbeat is
 * older than [CollectProperties.staleNodeRetentionHours]. Without this the table only ever grows: every
 * pod that ever polled — including renamed instances, decommissioned hosts,
 * CI runners — leaves a permanent ghost row. They're already excluded from
 * ring computation by [TouchConsumerNode]'s `last_seen_at > active_since`
 * filter, but they accumulate in queries and admin views.
 *
 * Runs at the configured cron (default 03:00 server-local) instead of a fixed
 * interval so the work happens during a quiet window. The DELETE itself is a
 * single bounded statement on an indexed column — fast even on large tables.
 *
 * Disable with `epistola.collect.reaper.enabled=false`. Tune retention with
 * `epistola.collect.stale-node-retention-hours` (default 24).
 */
@Component
@ConditionalOnProperty(
    name = ["epistola.collect.reaper.enabled"],
    havingValue = "true",
    matchIfMissing = true,
)
class StaleConsumerNodeReaper(
    private val jdbi: Jdbi,
    private val meterRegistry: MeterRegistry,
    private val collect: CollectProperties,
) : ClusterScheduledTaskHandler {
    private val log = LoggerFactory.getLogger(javaClass)
    override val taskType: String = TASK_TYPE

    @Bean
    fun staleConsumerNodeReaperScheduledTaskDefinition(): ClusterScheduledTaskDefinition = ClusterScheduledTaskDefinition(
        taskKey = TASK_KEY,
        routingKey = ROUTING_KEY,
        taskType = TASK_TYPE,
        schedule = ClusterScheduledTaskSchedule.Cron(collect.reaper.cron),
        executionScope = ClusterScheduledTaskExecutionScope.SINGLE_OWNER,
    )

    override fun handle(task: ClusterScheduledTask) {
        reap()
    }

    fun reap() = meterRegistry.recordScheduledTask("stale-consumer-reaper") {
        val deleted = deleteStaleNodes()
        if (deleted > 0) {
            log.info("Reaped stale consumer_node_assignments rows count={} retentionHours={}", deleted, collect.staleNodeRetentionHours)
        } else {
            log.debug("No stale consumer_node_assignments rows to reap (retentionHours={})", collect.staleNodeRetentionHours)
        }
    }

    /**
     * A node that was given results it has not acknowledged is kept for as long as those results are:
     * a paused one may still acknowledge them, and what that covers follows from what it was given
     * (`UnacknowledgedBatches`).
     *
     * Public for the integration test — lets it trigger the DELETE directly
     * without waiting for the cron, and observe the row count returned.
     */
    fun deleteStaleNodes(): Int = jdbi.withHandle<Int, Exception> { handle ->
        handle.createUpdate(
            """
            DELETE FROM consumer_node_assignments
            WHERE last_seen_at < now() - make_interval(hours => :retentionHours)
              AND COALESCE(
                    GREATEST(forgotten_up_to, (SELECT max(up_to) FROM unnest(unacknowledged_up_to) AS up_to))
                        < (SELECT min(sequence) FROM generation_results),
                    unacknowledged_up_to IS NULL OR cardinality(unacknowledged_up_to) = 0
                  )
            """,
        )
            .bind("retentionHours", collect.staleNodeRetentionHours.toInt())
            .execute()
    }

    companion object {
        const val TASK_KEY = "core.stale-consumer-node-reaper"
        const val ROUTING_KEY = "system:core.stale-consumer-node-reaper"
        const val TASK_TYPE = "core.stale-consumer-node-reaper"
    }
}

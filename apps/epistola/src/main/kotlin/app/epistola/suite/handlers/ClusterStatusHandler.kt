// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.cluster.ClusterNode
import app.epistola.suite.cluster.ClusterProperties
import app.epistola.suite.cluster.ForgetClusterNode
import app.epistola.suite.cluster.ListClusterNodes
import app.epistola.suite.cluster.RecordClusterHeartbeat
import app.epistola.suite.cluster.schedules.ClusterScheduledTask
import app.epistola.suite.cluster.schedules.ClusterScheduledTaskExecutionScope
import app.epistola.suite.cluster.schedules.ClusterScheduledTaskNodeState
import app.epistola.suite.cluster.schedules.ListClusterScheduledTaskNodeStates
import app.epistola.suite.cluster.schedules.ListClusterScheduledTasks
import app.epistola.suite.cluster.timers.ClusterTimer
import app.epistola.suite.cluster.timers.ListClusterTimers
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.isHtmx
import app.epistola.suite.htmx.page
import app.epistola.suite.i18n.Translator
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.PlatformRole
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.requirePlatformRole
import app.epistola.suite.time.EpistolaClock
import app.epistola.suite.validation.ValidationException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse

/**
 * Renders the Operations -> Cluster page.
 *
 * The page combines the live node registry with mediator queries for timers and
 * scheduled tasks. Recording a heartbeat here keeps the current node fresh when
 * an operator opens the page, while timer/task reads stay on the public
 * command-query boundary instead of depending on internal registries.
 */
@Component
class ClusterStatusHandler(
    private val properties: ClusterProperties,
    private val translator: Translator,
) {

    fun dashboard(request: ServerRequest): ServerResponse {
        val report = loadReport()

        return ServerResponse.ok().page("cluster/dashboard") {
            "pageTitle" to translator.t("ep.app.operations.cluster-page-title")
            "platformPage" to translator.t("ep.app.shell.cluster")
            "report" to report
        }
    }

    fun refresh(request: ServerRequest): ServerResponse {
        val report = loadReport()

        return request.htmx {
            fragment("cluster/dashboard", "results") {
                "report" to report
            }
            onFullPage { redirect(PAGE) }
        }
    }

    /**
     * Starts the content collector by hand for every tenant (ADR 0033): what the nightly run would
     * take, now. Answers with the line that says what it took.
     */
    fun collectStorage(request: ServerRequest): ServerResponse {
        val collection = app.epistola.suite.catalog.revisions.CollectResourceContents.execute()
        return request.htmx {
            fragment("cluster/dashboard", "storage-collect-result") {
                "collection" to collection
            }
            onFullPage { redirect(PAGE) }
        }
    }

    /**
     * Removes a stale node from the registry, then re-renders the table.
     *
     * The command re-checks liveness inside the delete, so a node that heartbeats between
     * the page render and this call is refused rather than removed.
     */
    fun forgetNode(request: ServerRequest): ServerResponse {
        val nodeId = request.pathVariable("nodeId")

        try {
            ForgetClusterNode(nodeId = nodeId).execute()
        } catch (e: ValidationException) {
            // 422 rather than a 500: the request was rejected on its merits (still live,
            // or already gone), so retrying is pointless. The confirm dialog reads
            // `detail` and, on a 4xx, replaces Delete with Cancel.
            val detail = e.message
            return if (request.isHtmx) {
                ServerResponse.status(HttpStatus.UNPROCESSABLE_CONTENT)
                    .header("Content-Type", "application/json")
                    .body(mapOf("detail" to detail, "error" to detail))
            } else {
                ServerResponse.status(HttpStatus.SEE_OTHER)
                    .header("Location", PAGE)
                    .build()
            }
        }

        val report = loadReport()
        return request.htmx {
            fragment("cluster/dashboard", "results") {
                "report" to report
            }
            onFullPage { redirect(PAGE) }
        }
    }

    private fun loadReport(): ClusterStatusReport {
        // The reads check this too (ClusterInspection); checked first here so a refused request
        // records no heartbeat.
        requirePlatformRole(PlatformRole.INSTALLATION_ADMINISTRATOR, setOf(PlatformRole.PLATFORM_OBSERVER))
        val currentNode = RecordClusterHeartbeat.execute()
        val now = EpistolaClock.offsetDateTime()
        // The registry is the installation's: forgetting a node is the installation administrator's.
        val mayForget = SecurityContext.currentOrNull()?.hasPlatformRole(PlatformRole.INSTALLATION_ADMINISTRATOR) == true
        var forgetWithheld = false
        val nodes = ListClusterNodes.query().map { node ->
            val ageMs = java.time.Duration.between(node.lastSeenAt, now).toMillis().coerceAtLeast(0)
            ClusterNodeStatus(
                node = node,
                isCurrent = node.nodeId == currentNode.nodeId,
                isActive = ageMs <= properties.idleTimeoutMs,
                ageSeconds = ageMs / MILLIS_PER_SECOND,
                // Not simply `!isActive`: a node lagging its heartbeat is still alive, and
                // forgetting it deletes registrations only a restart re-creates. The button
                // appears only once the command would actually accept it.
                isForgettable = (node.nodeId != currentNode.nodeId && ageMs >= properties.forgettableNodeAge().toMillis())
                    .also { if (it && !mayForget) forgetWithheld = true } && mayForget,
            )
        }
        val scheduledTaskNodeStates = ListClusterScheduledTaskNodeStates.query()
        val scheduledTaskNodeStatesByTask = scheduledTaskNodeStates.groupBy { it.taskKey }

        return ClusterStatusReport(
            nodes = nodes,
            timers = ListClusterTimers().query(),
            scheduledTasks = ListClusterScheduledTasks.query().map { task ->
                val statesByNode = scheduledTaskNodeStatesByTask[task.taskKey].orEmpty().associateBy { it.nodeId }
                val nodeStates = if (task.executionScope == ClusterScheduledTaskExecutionScope.EACH_CAPABLE_NODE) {
                    nodes
                        .filter { task.requiredCapability in it.node.capabilities }
                        .sortedBy { it.node.nodeId }
                        .map { node ->
                            val state = statesByNode[node.node.nodeId]
                            ClusterScheduledTaskNodeStatus(
                                nodeId = node.node.nodeId,
                                nodeStatusLabel = node.statusLabel,
                                taskStatusLabel = taskStatusLabel(node, state, now),
                                nextDueAt = state?.nextDueAt ?: task.nextDueAt,
                                leaseExpiresAt = state?.leaseExpiresAt,
                                consecutiveFailures = state?.consecutiveFailures ?: 0,
                            )
                        }
                } else {
                    emptyList()
                }
                ClusterScheduledTaskStatus(
                    task = task,
                    nodeStates = nodeStates,
                )
            },
            heartbeatIntervalMs = properties.heartbeatIntervalMs,
            idleTimeoutMs = properties.idleTimeoutMs,
            activeCount = nodes.count { it.isActive },
            staleCount = nodes.count { !it.isActive },
            forgetWithheld = forgetWithheld,
            mayCollect = mayForget,
        )
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1_000L
        const val PAGE = "/platform/cluster"
    }

    private fun taskStatusLabel(
        node: ClusterNodeStatus,
        state: ClusterScheduledTaskNodeState?,
        now: java.time.OffsetDateTime,
    ): String = when {
        !node.isActive -> "stale"
        state?.leaseExpiresAt?.isAfter(now) == true -> "leased"
        (state?.consecutiveFailures ?: 0) > 0 -> "retrying"
        state == null -> "pending"
        else -> "scheduled"
    }
}

/**
 * Read model consumed by the cluster dashboard template.
 */
data class ClusterStatusReport(
    val nodes: List<ClusterNodeStatus>,
    val timers: List<ClusterTimer>,
    val scheduledTasks: List<ClusterScheduledTaskStatus>,
    val heartbeatIntervalMs: Long,
    val idleTimeoutMs: Long,
    val activeCount: Int,
    val staleCount: Int,
    /**
     * A node could be forgotten, but the viewer is not the installation administrator: the page says
     * so, rather than leaving the reader to wonder why no row offers Forget.
     */
    val forgetWithheld: Boolean = false,
    /**
     * The viewer may collect stored content now: the installation administrator. The platform
     * observer reads the page only, and is told who collects instead of finding no button.
     */
    val mayCollect: Boolean = false,
) {
    val totalCount: Int = nodes.size
    val heartbeatIntervalSeconds: Long = heartbeatIntervalMs / 1_000L
    val idleTimeoutSeconds: Long = idleTimeoutMs / 1_000L
}

/**
 * Presentation state for one scheduled task and its per-node execution state.
 */
data class ClusterScheduledTaskStatus(
    val task: ClusterScheduledTask,
    val nodeStates: List<ClusterScheduledTaskNodeStatus>,
) {
    val eachCapableNode: Boolean = task.executionScope == ClusterScheduledTaskExecutionScope.EACH_CAPABLE_NODE
    val effectiveNextDueAt: java.time.OffsetDateTime = nodeStates.minOfOrNull { it.nextDueAt } ?: task.nextDueAt

    /** Lifecycle label shown in Operations. */
    val statusLabel: String = if (task.enabled) "active" else "disabled"
}

/**
 * Presentation state for one node that is relevant to an all-node scheduled task.
 */
data class ClusterScheduledTaskNodeStatus(
    val nodeId: String,
    val nodeStatusLabel: String,
    val taskStatusLabel: String,
    val nextDueAt: java.time.OffsetDateTime,
    val leaseExpiresAt: java.time.OffsetDateTime?,
    val consecutiveFailures: Int,
)

/**
 * Presentation state for one registered cluster node.
 */
data class ClusterNodeStatus(
    val node: ClusterNode,
    val isCurrent: Boolean,
    val isActive: Boolean,
    val ageSeconds: Long,
    /**
     * Whether the Forget action is offered for this row: the node is old enough to forget and the
     * viewer is an installation administrator.
     *
     * Deliberately a much older threshold than [isActive]'s: see
     * [app.epistola.suite.cluster.ClusterProperties.forgettableNodeAge]. A row can read
     * `stale` for a long time before it becomes forgettable, which is intended — the badge
     * answers "is work routed here", the button answers "is this safe to delete".
     */
    val isForgettable: Boolean = false,
) {
    val statusLabel: String = if (isActive) "active" else "stale"
    val capabilitiesLabel: String = node.capabilities.ifEmpty { listOf("suite") }.joinToString(", ")
    val versionLabel: String = node.version ?: "-"

    /**
     * Coarse, two-unit relative age.
     *
     * A stale node can be weeks old, and a minutes-only form rendered that as "33474m ago".
     * The exact timestamp is always on the cell's `title`, so this only has to be scannable.
     */
    val ageLabel: UiText = when {
        ageSeconds < 1 -> UiText("ep.app.cluster.age-now")

        ageSeconds < SECONDS_PER_MINUTE -> UiText("ep.app.cluster.age-seconds", ageSeconds)

        ageSeconds < SECONDS_PER_HOUR -> UiText("ep.app.cluster.age-minutes", ageSeconds / SECONDS_PER_MINUTE)

        ageSeconds < SECONDS_PER_DAY -> {
            val hours = ageSeconds / SECONDS_PER_HOUR
            val minutes = (ageSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
            if (minutes == 0L) UiText("ep.app.cluster.age-hours", hours) else UiText("ep.app.cluster.age-hours-minutes", hours, minutes)
        }

        else -> {
            val days = ageSeconds / SECONDS_PER_DAY
            val hours = (ageSeconds % SECONDS_PER_DAY) / SECONDS_PER_HOUR
            if (hours == 0L) UiText("ep.app.cluster.age-days", days) else UiText("ep.app.cluster.age-days-hours", days, hours)
        }
    }

    private companion object {
        const val SECONDS_PER_MINUTE = 60L
        const val SECONDS_PER_HOUR = 3_600L
        const val SECONDS_PER_DAY = 86_400L
    }
}

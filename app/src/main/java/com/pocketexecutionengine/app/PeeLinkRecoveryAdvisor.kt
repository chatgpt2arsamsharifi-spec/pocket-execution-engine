package com.pocketexecutionengine.app

import java.time.Duration
import java.time.Instant

enum class PeeLinkRecoveryKind(val label: String, val rank: Int) {
    INTERRUPTED_APPROVAL("approval required", 0),
    STALE_EXECUTION("stale execution", 1),
    STALE_CLAIM("stale claim", 2),
    INVALID_TASK("invalid Task", 3),
    WORKER_ERROR("worker error", 4),
    FAILED_RESULT("failed Result", 5),
    DEPENDENCY_CYCLE("dependency cycle", 5),
    DEPENDENCY_BLOCKED("dependency blocked", 6),
    PERMISSION_REQUIRED("permission required", 7),
    RETRY_WAIT("retry scheduled", 8),
    DEPENDENCY_WAIT("waiting for dependency", 9),
    SCHEDULED("scheduled", 10),
    QUEUED("queued", 11)
}

data class PeeLinkRecoveryAdvice(
    val taskId: String,
    val kind: PeeLinkRecoveryKind,
    val reason: String,
    val nextStep: String
)

/** Deterministic, read-only recovery guidance. */
object PeeLinkRecoveryAdvisor {
    private const val MAX_RECOMMENDATIONS = 100
    private val staleAfter = PeeLinkTaskHealthInspector.DEFAULT_STALE_AFTER

    fun analyze(
        graph: PeeLinkTaskGraphSnapshot?,
        activity: List<PeeLinkQueueActivity>,
        now: Instant
    ): List<PeeLinkRecoveryAdvice> {
        val latestEvents = activity.groupBy { it.taskId }
            .mapValues { (_, events) -> events.maxByOrNull { it.updatedAt }!! }
        val candidates = LinkedHashMap<String, PeeLinkRecoveryAdvice>()

        fun add(advice: PeeLinkRecoveryAdvice) {
            val current = candidates[advice.taskId]
            if (current == null || advice.kind.rank < current.kind.rank) {
                candidates[advice.taskId] = advice
            }
        }

        graph?.nodes?.forEach { node ->
            when (node.state) {
                PeeLinkGraphState.CYCLIC -> add(PeeLinkRecoveryAdvice(
                    node.taskId, PeeLinkRecoveryKind.DEPENDENCY_CYCLE,
                    "This Task is part of a dependency cycle, so its prerequisites can never become ready.",
                    "Edit the depends_on links to break the cycle, then publish a corrected Task."
                ))
                PeeLinkGraphState.BLOCKED -> add(PeeLinkRecoveryAdvice(
                    node.taskId, PeeLinkRecoveryKind.DEPENDENCY_BLOCKED,
                    "At least one prerequisite is terminal or otherwise blocks this Task.",
                    "Inspect each prerequisite Result. Resolve the failed prerequisite or create a new Task with corrected dependencies."
                ))
                PeeLinkGraphState.PERMISSION_WAIT -> add(PeeLinkRecoveryAdvice(
                    node.taskId, PeeLinkRecoveryKind.PERMISSION_REQUIRED,
                    "The Task is waiting for a required device-level permission or matching Task grant.",
                    "Review the operation and repository, then enable only the required device permission and submit a Task with the matching explicit grant."
                ))
                PeeLinkGraphState.WAITING -> add(PeeLinkRecoveryAdvice(
                    node.taskId, PeeLinkRecoveryKind.DEPENDENCY_WAIT,
                    "One or more prerequisite Results are missing or not completed.",
                    "Inspect dependency Task IDs and wait for every prerequisite to publish a completed Result."
                ))
                PeeLinkGraphState.SCHEDULED -> add(PeeLinkRecoveryAdvice(
                    node.taskId, PeeLinkRecoveryKind.SCHEDULED,
                    "The Task has a future not_before time.",
                    "Wait until the scheduled time. If it appears overdue, check the device clock, network availability, and next WorkManager queue check."
                ))
                PeeLinkGraphState.READY -> Unit
            }
        }

        latestEvents.values.forEach { event ->
            val ageSeconds = Duration.between(event.updatedAt, now).seconds
            when (event.status) {
                "needs_approval" -> add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.INTERRUPTED_APPROVAL,
                    "The previous execution may have produced side effects, but its final Result was not safely persisted.",
                    "Inspect workspace changes and external side effects first. Approve a one-time rerun only if repeating the operation is safe."
                ))
                "claimed", "remote_claimed" -> if (ageSeconds >= staleAfter.seconds) add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.STALE_CLAIM,
                    "The claim has had no newer local lifecycle event for at least ${staleAfter.toMinutes()} minutes.",
                    "Inspect the claim marker, device owner, network, and queue worker state. Do not delete or steal a claim until ownership is confirmed."
                ))
                "running" -> if (ageSeconds >= staleAfter.seconds) add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.STALE_EXECUTION,
                    "Execution has had no newer local lifecycle event for at least ${staleAfter.toMinutes()} minutes.",
                    "Inspect the Result, device activity, and workspace for partial effects. Do not trigger another run while the outcome is uncertain."
                ))
                "stale_claim_review" -> add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.STALE_CLAIM,
                    "PEE flagged a claim for manual review.",
                    "Verify the recorded owner and device state before manually resolving any repository claim marker."
                ))
                "invalid_task" -> add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.INVALID_TASK,
                    "The inbox Task did not pass protocol or security validation.",
                    "Check protocol_version, Task ID, expiry, permission booleans, operation type, and schema fields; publish a corrected Task rather than weakening device validation."
                ))
                "failed" -> add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.FAILED_RESULT,
                    "The Task reached a failed Result.",
                    "Inspect the Result errors and test results. Correct the underlying cause and create a new Task; do not repeat work unless its retry policy explicitly allows it."
                ))
                "worker_error" -> add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.WORKER_ERROR,
                    "The local queue worker recorded an operational error.",
                    "Check the latest diagnostics, GitHub connectivity, WorkManager state, and Android battery restrictions before changing the Task."
                ))
                "retry_wait" -> add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.RETRY_WAIT,
                    "The Task is waiting for its explicitly configured retry time.",
                    "Check retry_policy and the next retry timestamp. Let the scheduled retry occur; transport errors should resume from the cached Result."
                ))
                "permission_wait" -> add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.PERMISSION_REQUIRED,
                    "The Task is waiting for an explicit device-level permission.",
                    "Review the requested operation and enable only the required device permission, then run Check now."
                ))
                "scheduled_wait" -> add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.SCHEDULED,
                    "The Task is waiting for its not_before time.",
                    "Wait until the scheduled time. If overdue, check device clock, network availability, and the next WorkManager queue check."
                ))
                "dependency_wait" -> add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.DEPENDENCY_WAIT,
                    "The worker is waiting for prerequisite Results.",
                    "Inspect the referenced prerequisite Tasks and wait until all required Results are completed."
                ))
                "queued" -> add(PeeLinkRecoveryAdvice(
                    event.taskId, PeeLinkRecoveryKind.QUEUED,
                    "The Task is queued but has no later lifecycle transition recorded.",
                    "Confirm the queue is enabled, the selected repository and branch are correct, network access is available, and run Check now."
                ))
            }
        }

        return candidates.values
            .sortedWith(compareBy<PeeLinkRecoveryAdvice> { it.kind.rank }.thenBy { it.taskId })
            .take(MAX_RECOMMENDATIONS)
    }
}

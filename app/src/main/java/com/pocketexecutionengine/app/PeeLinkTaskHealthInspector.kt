package com.pocketexecutionengine.app

import java.time.Duration
import java.time.Instant

data class PeeLinkStalledTaskCandidate(
    val taskId: String,
    val lastKnownStatus: String,
    val lastUpdatedAt: Instant,
    val ageSeconds: Long
)

/**
 * Observational-only detector for Task claims/executions with no later local
 * lifecycle event. It never mutates the queue, cancels work, or authorizes reruns.
 */
object PeeLinkTaskHealthInspector {
    val DEFAULT_STALE_AFTER: Duration = Duration.ofMinutes(12)
    private val IN_PROGRESS_STATES = setOf("claimed", "running", "remote_claimed")

    fun findPotentiallyStalled(
        events: List<PeeLinkQueueActivity>,
        now: Instant,
        staleAfter: Duration = DEFAULT_STALE_AFTER
    ): List<PeeLinkStalledTaskCandidate> {
        require(!staleAfter.isNegative && !staleAfter.isZero) {
            "Stale detection interval must be positive"
        }
        return events.groupBy { it.taskId }
            .mapNotNull { (taskId, taskEvents) ->
                val latest = taskEvents.maxByOrNull { it.updatedAt } ?: return@mapNotNull null
                if (latest.status !in IN_PROGRESS_STATES) return@mapNotNull null
                val age = Duration.between(latest.updatedAt, now).seconds
                if (age < staleAfter.seconds) return@mapNotNull null
                PeeLinkStalledTaskCandidate(
                    taskId = taskId,
                    lastKnownStatus = latest.status,
                    lastUpdatedAt = latest.updatedAt,
                    ageSeconds = age
                )
            }
            .sortedWith(
                compareByDescending<PeeLinkStalledTaskCandidate> { it.ageSeconds }
                    .thenBy { it.taskId }
            )
    }
}

package com.pocketexecutionengine.app

import java.time.Instant

/**
 * Deterministic, side-effect-free queue ordering. Dependency status is supplied
 * by the transport adapter so this policy can be tested without Android/GitHub.
 */
object PeeLinkTaskScheduler {
    fun earliestWakeAt(
        tasks: List<PeeLinkTask>,
        retryAtByTaskId: Map<String, Instant>,
        now: Instant
    ): Instant? = (
        tasks.mapNotNull { it.notBefore?.takeIf { at -> at.isAfter(now) } } +
            tasks.mapNotNull { retryAtByTaskId[it.taskId]?.takeIf { at -> at.isAfter(now) } }
        ).minOrNull()

    /** True when a Task completed in this cycle can release a previously waiting dependent. */
    fun hasNewlySatisfiedDependencies(
        waitingReports: Collection<PeeLinkDependencyReport>,
        completedTaskIds: Set<String>
    ): Boolean = completedTaskIds.isNotEmpty() && waitingReports.any { report ->
        report.state == PeeLinkDependencyState.WAITING &&
            report.waitingFor.any { dependencyId -> dependencyId in completedTaskIds }
    }

    fun orderEligible(
        tasks: List<PeeLinkTask>,
        now: Instant,
        dependencyCompleted: (String) -> Boolean
    ): List<PeeLinkTask> =
        tasks.asSequence()
            .filter { task -> task.notBefore == null || !task.notBefore.isAfter(now) }
            .filter { task ->
                (0 until task.dependsOn.length()).all { index ->
                    dependencyCompleted(task.dependsOn.getString(index))
                }
            }
            .sortedWith(
                compareByDescending<PeeLinkTask> { it.priority }
                    .thenBy { it.createdAt }
                    .thenBy { it.taskId }
            )
            .toList()
}

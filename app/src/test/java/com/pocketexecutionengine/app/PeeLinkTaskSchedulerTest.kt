package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PeeLinkTaskSchedulerTest {
    private val now = Instant.parse("2026-12-11T12:00:00Z")

    private fun task(
        id: String,
        priority: Int = 50,
        createdOffset: Long = 0,
        notBefore: Instant? = null,
        dependsOn: JSONArray = JSONArray()
    ): PeeLinkTask {
        val createdAt = if (notBefore != null && notBefore.isBefore(now)) {
            notBefore.minusSeconds(60)
        } else {
            now.minusSeconds(createdOffset)
        }
        return PeeLinkTask(
            protocolVersion = "1.0",
            taskId = id,
            idempotencyKey = "idem-$id",
            createdAt = createdAt,
            expiresAt = now.plusSeconds(3600),
            operationType = "run_python",
            projectReference = JSONObject().put("workspace", "default"),
            inputManifest = JSONObject(),
            executionSteps = JSONArray(),
            requestedTests = JSONArray(),
            outputRequirements = JSONObject(),
            permissionManifest = JSONObject(),
            retryPolicy = JSONObject(),
            priority = priority,
            notBefore = notBefore,
            dependsOn = dependsOn
        )
    }

    @Test
    fun choosesEarliestFutureTaskOrRetryWakeAndIgnoresPastTimes() {
        val scheduled = task("task-scheduled-0001", notBefore = now.plusSeconds(600))
        val retrying = task("task-retry-0001")
        val earlier = now.plusSeconds(120)
        val result = PeeLinkTaskScheduler.earliestWakeAt(
            listOf(scheduled, retrying),
            mapOf(retrying.taskId to earlier),
            now
        )
        assertEquals(earlier, result)
        assertEquals(
            null,
            PeeLinkTaskScheduler.earliestWakeAt(
                listOf(task("task-past-0001", notBefore = now.minusSeconds(1))),
                emptyMap(),
                now
            )
        )
    }

    @Test
    fun detectsWhenCompletionCanReleaseWaitingDependent() {
        val waiting = PeeLinkDependencyReport(
            state = PeeLinkDependencyState.WAITING,
            waitingFor = listOf("task-parent-0001", "task-parent-0002"),
            blockedBy = emptyList()
        )
        assertTrue(
            PeeLinkTaskScheduler.hasNewlySatisfiedDependencies(
                listOf(waiting), setOf("task-parent-0002")
            )
        )
        assertTrue(
            !PeeLinkTaskScheduler.hasNewlySatisfiedDependencies(
                listOf(waiting), setOf("task-unrelated-0001")
            )
        )
        assertTrue(
            !PeeLinkTaskScheduler.hasNewlySatisfiedDependencies(
                listOf(waiting.copy(state = PeeLinkDependencyState.BLOCKED)),
                setOf("task-parent-0001")
            )
        )
    }

    @Test
    fun ordersByPriorityThenCreationTimeThenTaskId() {
        val tasks = listOf(
            task("task-low-0001", priority = 10),
            task("task-mid-0001", priority = 50, createdOffset = 5),
            task("task-high-0002", priority = 90),
            task("task-high-0001", priority = 90, createdOffset = 10)
        )
        val ordered = PeeLinkTaskScheduler.orderEligible(tasks, now) { true }
        assertEquals(
            listOf("task-high-0001", "task-high-0002", "task-mid-0001", "task-low-0001"),
            ordered.map { it.taskId }
        )
    }

    @Test
    fun waitingAgeGraduallyRaisesPriorityAndPreventsStarvation() {
        val oldLowPriority = task(
            "task-aged-low-0001",
            priority = 10,
            createdOffset = 100 * 60L
        )
        val freshHighPriority = task("task-fresh-high-0001", priority = 90)
        val ordered = PeeLinkTaskScheduler.orderEligible(
            listOf(freshHighPriority, oldLowPriority), now
        ) { true }
        assertEquals(
            listOf(oldLowPriority.taskId, freshHighPriority.taskId),
            ordered.map { it.taskId }
        )
        assertEquals(100, PeeLinkTaskScheduler.effectivePriority(oldLowPriority, now))
    }

    @Test
    fun newHighPriorityTaskStillBeatsFreshLowPriorityTask() {
        val low = task("task-fresh-low-0001", priority = 10)
        val high = task("task-fresh-high-0002", priority = 90)
        val ordered = PeeLinkTaskScheduler.orderEligible(listOf(low, high), now) { true }
        assertEquals(listOf(high.taskId, low.taskId), ordered.map { it.taskId })
    }

    @Test
    fun futureCreationTimeDoesNotGrantNegativeAgeBonus() {
        val slightlyFuture = task("task-future-created-0001", priority = 20, createdOffset = -30)
        assertEquals(20, PeeLinkTaskScheduler.effectivePriority(slightlyFuture, now))
    }

    @Test
    fun defersFutureTasksAndTasksWithIncompleteDependencies() {
        val ready = task("task-ready-0001")
        val scheduled = task("task-later-0001", notBefore = now.plusSeconds(60))
        val dependent = task(
            "task-depend-0001",
            dependsOn = JSONArray().put("task-parent-0001")
        )
        val ordered = PeeLinkTaskScheduler.orderEligible(
            listOf(scheduled, dependent, ready),
            now
        ) { false }
        assertEquals(listOf("task-ready-0001"), ordered.map { it.taskId })
    }

    @Test
    fun releasesDependentTaskOnlyAfterDependencyCompletes() {
        val dependent = task(
            "task-depend-0001",
            dependsOn = JSONArray().put("task-parent-0001")
        )
        val ordered = PeeLinkTaskScheduler.orderEligible(listOf(dependent), now) {
            it == "task-parent-0001"
        }
        assertEquals(1, ordered.size)
        assertTrue(ordered.single().taskId == "task-depend-0001")
    }
}

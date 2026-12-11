package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class PeeLinkDependencyResolverTest {
    private val now = Instant.parse("2026-12-11T12:00:00Z")

    private fun task(vararg dependencies: String) = PeeLinkTask(
        protocolVersion = "1.0",
        taskId = "task-dependent-0001",
        idempotencyKey = "idem-dependent-0001",
        createdAt = now.minusSeconds(1),
        expiresAt = now.plusSeconds(3600),
        operationType = "run_python",
        projectReference = JSONObject().put("workspace", "default"),
        inputManifest = JSONObject(),
        executionSteps = JSONArray(),
        requestedTests = JSONArray(),
        outputRequirements = JSONObject(),
        permissionManifest = JSONObject(),
        retryPolicy = JSONObject(),
        dependsOn = JSONArray().apply { dependencies.forEach { put(it) } }
    )

    private fun graphTask(id: String, vararg dependencies: String) = task(*dependencies).copy(
        taskId = id,
        idempotencyKey = "idem-$id"
    )

    private fun result(
        taskId: String,
        status: PeeLinkStatus,
        retryable: Boolean = false
    ) = PeeLinkResult(
        taskId = taskId,
        status = status,
        startedAt = null,
        completedAt = now,
        executionDurationMs = 0,
        exitCode = null,
        structuredLogs = JSONArray(),
        errors = JSONArray(),
        testResults = JSONArray(),
        changedFiles = JSONArray(),
        artifactManifest = JSONArray(),
        retryable = retryable
    )

    @Test
    fun taskWithoutDependenciesIsReady() {
        val report = PeeLinkDependencyResolver.resolve(task()) { null }
        assertEquals(PeeLinkDependencyState.READY, report.state)
    }

    @Test
    fun allDependenciesMustCompleteSuccessfully() {
        val dependent = task("task-parent-0001", "task-parent-0002")
        val report = PeeLinkDependencyResolver.resolve(dependent) { id ->
            result(id, PeeLinkStatus.COMPLETED)
        }
        assertEquals(PeeLinkDependencyState.READY, report.state)
        assertEquals(emptyList<String>(), report.waitingFor)
        assertEquals(emptyList<String>(), report.blockedBy)
    }

    @Test
    fun missingRunningNeedsApprovalAndRetryableFailureRemainWaiting() {
        val dependent = task(
            "task-missing-0001",
            "task-running-0001",
            "task-review-0001",
            "task-retry-0001"
        )
        val report = PeeLinkDependencyResolver.resolve(dependent) { id ->
            when (id) {
                "task-running-0001" -> result(id, PeeLinkStatus.RUNNING)
                "task-review-0001" -> result(id, PeeLinkStatus.NEEDS_APPROVAL)
                "task-retry-0001" -> result(id, PeeLinkStatus.FAILED, retryable = true)
                else -> null
            }
        }
        assertEquals(PeeLinkDependencyState.WAITING, report.state)
        assertEquals(4, report.waitingFor.size)
        assertEquals(emptyList<String>(), report.blockedBy)
    }

    @Test
    fun cancelledOrTerminallyFailedDependencyBlocksTask() {
        val dependent = task("task-cancelled-0001", "task-failed-0001")
        val report = PeeLinkDependencyResolver.resolve(dependent) { id ->
            when (id) {
                "task-cancelled-0001" -> result(id, PeeLinkStatus.CANCELLED)
                else -> result(id, PeeLinkStatus.FAILED, retryable = false)
            }
        }
        assertEquals(PeeLinkDependencyState.BLOCKED, report.state)
        assertEquals(listOf("task-cancelled-0001", "task-failed-0001"), report.blockedBy)
    }


    @Test
    fun cycleReportBecomesTerminalBlockedStateWithNamedPrerequisites() {
        val waiting = PeeLinkDependencyResolver.resolve(task("task-cycle-parent-0001")) { null }
        val blocked = PeeLinkDependencyResolver.blockedByCycle(
            waiting,
            listOf("task-cycle-parent-0001", "task-cycle-parent-0001")
        )
        assertEquals(PeeLinkDependencyState.BLOCKED, blocked.state)
        assertEquals(listOf("task-cycle-parent-0001"), blocked.blockedBy)
        assertEquals("dependency_cycle", blocked.blockedReason)
    }

    @Test
    fun cycleReportRejectsEmptyCycleMembership() {
        val waiting = PeeLinkDependencyResolver.resolve(task()) { null }
        try {
            PeeLinkDependencyResolver.blockedByCycle(waiting, emptyList())
            throw AssertionError("Expected empty cycle rejection")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun detectsTwoTaskDependencyCycle() {
        val tasks = listOf(
            graphTask("task-cycle-a-0001", "task-cycle-b-0001"),
            graphTask("task-cycle-b-0001", "task-cycle-a-0001")
        )
        assertEquals(
            setOf("task-cycle-a-0001", "task-cycle-b-0001"),
            PeeLinkDependencyResolver.findCyclicTaskIds(tasks)
        )
    }

    @Test
    fun detectsCycleMembersButNotDownstreamTasks() {
        val tasks = listOf(
            graphTask("task-cycle-a-0001", "task-cycle-b-0001"),
            graphTask("task-cycle-b-0001", "task-cycle-c-0001"),
            graphTask("task-cycle-c-0001", "task-cycle-a-0001"),
            graphTask("task-downstream-0001", "task-cycle-a-0001"),
            graphTask("task-independent-0001", "task-not-in-inbox-0001")
        )
        assertEquals(
            setOf("task-cycle-a-0001", "task-cycle-b-0001", "task-cycle-c-0001"),
            PeeLinkDependencyResolver.findCyclicTaskIds(tasks)
        )
    }

    @Test
    fun detectsSeparateCyclesWithoutConflatingAcyclicTasks() {
        val tasks = listOf(
            graphTask("task-cycle-a-0001", "task-cycle-b-0001"),
            graphTask("task-cycle-b-0001", "task-cycle-a-0001"),
            graphTask("task-cycle-c-0001", "task-cycle-d-0001"),
            graphTask("task-cycle-d-0001", "task-cycle-c-0001"),
            graphTask("task-acyclic-0001")
        )
        assertEquals(
            setOf(
                "task-cycle-a-0001", "task-cycle-b-0001",
                "task-cycle-c-0001", "task-cycle-d-0001"
            ),
            PeeLinkDependencyResolver.findCyclicTaskIds(tasks)
        )
    }

    @Test
    fun keepsSeparateStronglyConnectedCyclesDistinct() {
        val tasks = listOf(
            graphTask("task-cycle-a-0001", "task-cycle-b-0001", "task-cycle-c-0001"),
            graphTask("task-cycle-b-0001", "task-cycle-a-0001"),
            graphTask("task-cycle-c-0001", "task-cycle-d-0001"),
            graphTask("task-cycle-d-0001", "task-cycle-c-0001")
        )
        val components = PeeLinkDependencyResolver.findCyclicTaskComponents(tasks)
        assertEquals(setOf("task-cycle-a-0001", "task-cycle-b-0001"), components["task-cycle-a-0001"])
        assertEquals(setOf("task-cycle-c-0001", "task-cycle-d-0001"), components["task-cycle-c-0001"])
        assertEquals(components["task-cycle-a-0001"], components["task-cycle-b-0001"])
        assertEquals(components["task-cycle-c-0001"], components["task-cycle-d-0001"])
    }

    @Test
    fun sharedPrerequisiteAndCrossEdgesDoNotCreateFalseCycles() {
        val tasks = listOf(
            graphTask("task-shared-a-0001", "task-shared-root-0001", "task-shared-c-0001"),
            graphTask("task-shared-b-0001", "task-shared-root-0001"),
            graphTask("task-shared-c-0001", "task-shared-root-0001"),
            graphTask("task-shared-root-0001")
        )
        assertEquals(emptySet<String>(), PeeLinkDependencyResolver.findCyclicTaskIds(tasks))
    }

    @Test
    fun longDependencyChainDoesNotUseRecursiveCallStack() {
        val count = 3_000
        val tasks = (0 until count).map { index ->
            val id = "task-chain-${index.toString().padStart(4, '0')}"
            if (index == count - 1) graphTask(id)
            else graphTask(
                id,
                "task-chain-${(index + 1).toString().padStart(4, '0')}"
            )
        }
        assertEquals(emptySet<String>(), PeeLinkDependencyResolver.findCyclicTaskIds(tasks))
    }

    @Test
    fun blockedDependencyTakesPrecedenceWhenAnotherDependencyIsPending() {
        val dependent = task("task-failed-0001", "task-pending-0001")
        val report = PeeLinkDependencyResolver.resolve(dependent) { id ->
            if (id == "task-failed-0001") result(id, PeeLinkStatus.FAILED)
            else null
        }
        assertEquals(PeeLinkDependencyState.BLOCKED, report.state)
        assertEquals(listOf("task-pending-0001"), report.waitingFor)
        assertEquals(listOf("task-failed-0001"), report.blockedBy)
    }
}

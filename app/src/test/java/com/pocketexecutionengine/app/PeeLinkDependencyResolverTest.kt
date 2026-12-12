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
    fun detectsEveryMemberOfDirectAndIndirectCyclesButNotDependents() {
        val a = task("task-cycle-bbbbbbbb").copy(
            taskId = "task-cycle-aaaaaaaa",
            idempotencyKey = "idem-cycle-aaaaaaaa"
        )
        val b = task("task-cycle-cccccccc").copy(
            taskId = "task-cycle-bbbbbbbb",
            idempotencyKey = "idem-cycle-bbbbbbbb"
        )
        val c = task("task-cycle-aaaaaaaa").copy(
            taskId = "task-cycle-cccccccc",
            idempotencyKey = "idem-cycle-cccccccc"
        )
        val dependent = task("task-cycle-aaaaaaaa").copy(
            taskId = "task-outside-000001",
            idempotencyKey = "idem-outside-000001"
        )

        assertEquals(
            setOf("task-cycle-aaaaaaaa", "task-cycle-bbbbbbbb", "task-cycle-cccccccc"),
            PeeLinkDependencyResolver.findCycles(listOf(a, b, c, dependent))
        )
    }

    @Test
    fun acyclicDependencyChainHasNoCycles() {
        val parent = task().copy(
            taskId = "task-chain-parent-01",
            idempotencyKey = "idem-chain-parent-01",
            dependsOn = JSONArray()
        )
        val child = task("task-chain-parent-01").copy(
            taskId = "task-chain-child-01",
            idempotencyKey = "idem-chain-child-01"
        )
        val grandchild = task("task-chain-child-01").copy(
            taskId = "task-chain-grandchild-1",
            idempotencyKey = "idem-chain-grandchild-1"
        )

        assertEquals(
            emptySet<String>(),
            PeeLinkDependencyResolver.findCycles(listOf(parent, child, grandchild))
        )
    }

    @Test
    fun cycleDetectionHandlesLongAcyclicChainsWithoutRecursiveStackGrowth() {
        val tasks = (0 until 2_000).map { index ->
            val id = "task-long-%04d".format(index)
            val dependency = if (index == 1_999) emptyList() else {
                listOf("task-long-%04d".format(index + 1))
            }
            PeeLinkTask(
                protocolVersion = "1.0",
                taskId = id,
                idempotencyKey = "idem-long-%04d".format(index),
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
                dependsOn = JSONArray().apply { dependency.forEach { put(it) } }
            )
        }

        assertEquals(emptySet<String>(), PeeLinkDependencyResolver.findCycles(tasks))
    }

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

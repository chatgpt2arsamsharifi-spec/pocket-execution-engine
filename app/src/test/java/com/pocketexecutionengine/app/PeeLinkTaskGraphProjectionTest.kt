package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class PeeLinkTaskGraphProjectionTest {
    private val now = Instant.parse("2026-12-12T00:00:00Z")

    private fun task(
        id: String,
        vararg dependencies: String,
        priority: Int = 50,
        notBefore: Instant? = null
    ) = PeeLinkTask(
        protocolVersion = "1.0",
        taskId = id,
        idempotencyKey = "idem-$id",
        createdAt = now.minusSeconds(600),
        expiresAt = now.plusSeconds(7200),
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
        dependsOn = JSONArray().apply { dependencies.forEach { put(it) } }
    )

    @Test
    fun projectsReadyWaitingBlockedScheduledAndCyclicStates() {
        val ready = task("task-ready-0001")
        val waiting = task("task-waiting-01", "task-missing-001")
        val blocked = task("task-blocked-01", "task-failed-001")
        val scheduled = task(
            "task-scheduled-1",
            notBefore = now.plusSeconds(300)
        )
        val cyclic = task("task-cyclic-001", "task-cyclic-002")
        val permissionWait = task("task-permission-01")
        val tasks = listOf(ready, waiting, blocked, scheduled, cyclic, permissionWait)
        val reports = mapOf(
            ready.taskId to PeeLinkDependencyReport(PeeLinkDependencyState.READY, emptyList(), emptyList()),
            waiting.taskId to PeeLinkDependencyReport(PeeLinkDependencyState.WAITING, listOf("task-missing-001"), emptyList()),
            blocked.taskId to PeeLinkDependencyReport(PeeLinkDependencyState.BLOCKED, emptyList(), listOf("task-failed-001")),
            cyclic.taskId to PeeLinkDependencyReport(PeeLinkDependencyState.BLOCKED, emptyList(), listOf("task-cyclic-002"))
        )

        val snapshot = PeeLinkTaskGraphProjection.create(
            tasks,
            reports,
            cycleTaskIds = setOf(cyclic.taskId),
            now = now,
            permissionWaitTaskIds = setOf(permissionWait.taskId)
        )
        val states = snapshot.nodes.associate { it.taskId to it.state }

        assertEquals(PeeLinkGraphState.READY, states[ready.taskId])
        assertEquals(PeeLinkGraphState.WAITING, states[waiting.taskId])
        assertEquals(PeeLinkGraphState.BLOCKED, states[blocked.taskId])
        assertEquals(PeeLinkGraphState.SCHEDULED, states[scheduled.taskId])
        assertEquals(PeeLinkGraphState.CYCLIC, states[cyclic.taskId])
        assertEquals(PeeLinkGraphState.PERMISSION_WAIT, states[permissionWait.taskId])
        assertEquals(listOf("task-missing-001"), snapshot.nodes.first { it.taskId == waiting.taskId }.dependencies)
    }

    @Test
    fun retainsAtMostTwoHundredNodesAndReportsOmittedCount() {
        val tasks = (0 until 250).map { index ->
            task("task-graph-%04d".format(index), priority = index % 101)
        }
        val snapshot = PeeLinkTaskGraphProjection.create(tasks, emptyMap(), emptySet(), now)

        assertEquals(250, snapshot.totalTaskCount)
        assertEquals(200, snapshot.nodes.size)
        assertEquals(50, snapshot.omittedTaskCount)
    }

    @Test
    fun keepsCyclesVisibleAheadOfLargeReadyBacklog() {
        val readyTasks = (0 until 250).map { index ->
            task("task-ready-%04d".format(index))
        }
        val cycle = task("task-cycle-visible", "task-cycle-peer")
        val snapshot = PeeLinkTaskGraphProjection.create(
            readyTasks + cycle,
            emptyMap(),
            cycleTaskIds = setOf(cycle.taskId),
            now = now
        )

        assertEquals(200, snapshot.nodes.size)
        assertEquals(PeeLinkGraphState.CYCLIC, snapshot.nodes.first().state)
        assertEquals(1, snapshot.nodes.count { it.taskId == cycle.taskId })
    }

    @Test
    fun snapshotJsonRoundTripPreservesGraphAndNullableSchedule() {
        val root = task("task-root-0001")
        val child = task("task-child-001", root.taskId, notBefore = now.plusSeconds(30))
        val snapshot = PeeLinkTaskGraphProjection.create(
            listOf(root, child),
            mapOf(root.taskId to PeeLinkDependencyReport(PeeLinkDependencyState.READY, emptyList(), emptyList())),
            emptySet(),
            now
        )

        val restored = PeeLinkTaskGraphSnapshot.fromJson(snapshot.toJson())

        assertEquals(snapshot, restored)
        assertNull(restored.nodes.first { it.taskId == root.taskId }.notBefore)
        assertNotNull(restored.nodes.first { it.taskId == child.taskId }.notBefore)
    }

    @Test
    fun effectivePriorityReflectsQueueAgingWithoutChangingDeclaredPriority() {
        val oldLowPriority = task("task-old-low-001", priority = 10)
        val newHighPriority = task("task-new-high-1", priority = 20).copy(createdAt = now.minusSeconds(60))

        val snapshot = PeeLinkTaskGraphProjection.create(
            listOf(oldLowPriority, newHighPriority),
            emptyMap(),
            emptySet(),
            now
        )
        val oldNode = snapshot.nodes.first { it.taskId == oldLowPriority.taskId }
        val newNode = snapshot.nodes.first { it.taskId == newHighPriority.taskId }

        assertEquals(10, oldNode.priority)
        assertEquals(20, newNode.priority)
        assertEquals(20, oldNode.effectivePriority)
        assertEquals(21, newNode.effectivePriority)
    }
}

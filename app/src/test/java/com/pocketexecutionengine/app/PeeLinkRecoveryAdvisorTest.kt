package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PeeLinkRecoveryAdvisorTest {
    private val now = Instant.parse("2026-12-12T12:00:00Z")
    private fun node(id: String, state: PeeLinkGraphState) =
        PeeLinkTaskGraphNode(id, "run_python", 50, 50, null, emptyList(), state)
    private fun event(id: String, status: String, ageSeconds: Long = 0) =
        PeeLinkQueueActivity("event-$id-$status", id, status, now.minusSeconds(ageSeconds), "sensitive-detail-must-not-be-used")

    @Test
    fun graphStatesProduceDeterministicGuidance() {
        val graph = PeeLinkTaskGraphSnapshot(now, 5, 0, listOf(
            node("task-cycle-0001", PeeLinkGraphState.CYCLIC),
            node("task-blocked-001", PeeLinkGraphState.BLOCKED),
            node("task-perm-00001", PeeLinkGraphState.PERMISSION_WAIT),
            node("task-wait-00001", PeeLinkGraphState.WAITING),
            node("task-ready-00001", PeeLinkGraphState.READY)
        ))
        val result = PeeLinkRecoveryAdvisor.analyze(graph, emptyList(), now)
        assertEquals(listOf(
            PeeLinkRecoveryKind.DEPENDENCY_CYCLE,
            PeeLinkRecoveryKind.DEPENDENCY_BLOCKED,
            PeeLinkRecoveryKind.PERMISSION_REQUIRED,
            PeeLinkRecoveryKind.DEPENDENCY_WAIT
        ), result.map { it.kind })
        assertFalse(result.any { it.taskId == "task-ready-00001" })
        assertTrue(result.all { it.nextStep.isNotBlank() })
    }

    @Test
    fun ambiguousExecutionAndStaleClaimTakePrecedence() {
        val graph = PeeLinkTaskGraphSnapshot(now, 1, 0,
            listOf(node("task-running-0001", PeeLinkGraphState.WAITING)))
        val result = PeeLinkRecoveryAdvisor.analyze(graph, listOf(
            event("task-running-0001", "running", 900),
            event("task-approval-001", "needs_approval"),
            event("task-claim-00001", "claimed", 900)
        ), now).associateBy { it.taskId }
        assertEquals(PeeLinkRecoveryKind.INTERRUPTED_APPROVAL, result["task-approval-001"]?.kind)
        assertEquals(PeeLinkRecoveryKind.STALE_EXECUTION, result["task-running-0001"]?.kind)
        assertEquals(PeeLinkRecoveryKind.STALE_CLAIM, result["task-claim-00001"]?.kind)
        assertTrue(result["task-running-0001"]!!.nextStep.contains("Do not trigger another run"))
    }

    @Test
    fun recentRunningEventsAreNotReportedAsStalled() {
        assertTrue(PeeLinkRecoveryAdvisor.analyze(null, listOf(event("task-running-0001", "running", 60)), now).isEmpty())
    }

    @Test
    fun invalidRetryWorkerAndQueuedStatesHaveGuidance() {
        val result = PeeLinkRecoveryAdvisor.analyze(null, listOf(
            event("task-invalid-0001", "invalid_task"),
            event("task-retry-00001", "retry_wait"),
            event("task-worker-0001", "worker_error"),
            event("task-failed-0001", "failed"),
            event("task-queue-00001", "queued")
        ), now)
        assertEquals(5, result.size)
        assertTrue(result.any { it.kind == PeeLinkRecoveryKind.INVALID_TASK })
        assertTrue(result.any { it.kind == PeeLinkRecoveryKind.RETRY_WAIT })
        assertTrue(result.any { it.kind == PeeLinkRecoveryKind.WORKER_ERROR })
        assertTrue(result.any { it.kind == PeeLinkRecoveryKind.FAILED_RESULT })
        assertTrue(result.any { it.kind == PeeLinkRecoveryKind.QUEUED })
        assertFalse(result.joinToString { it.reason + it.nextStep }.contains("sensitive-detail"))
    }

    @Test
    fun permissionAndScheduledActivityRemainVisibleWithoutGraphSnapshot() {
        val result = PeeLinkRecoveryAdvisor.analyze(
            null,
            listOf(
                event("task-perm-00001", "permission_wait"),
                event("task-sched-00001", "scheduled_wait")
            ),
            now
        ).associateBy { it.taskId }

        assertEquals(PeeLinkRecoveryKind.PERMISSION_REQUIRED, result["task-perm-00001"]?.kind)
        assertEquals(PeeLinkRecoveryKind.SCHEDULED, result["task-sched-00001"]?.kind)
        assertTrue(result["task-perm-00001"]!!.nextStep.isNotBlank())
        assertTrue(result["task-sched-00001"]!!.nextStep.isNotBlank())
    }

    @Test
    fun urgentSignalWinsWhenGraphAndActivityDisagree() {
        val graph = PeeLinkTaskGraphSnapshot(now, 1, 0,
            listOf(node("task-approval-001", PeeLinkGraphState.BLOCKED)))
        val result = PeeLinkRecoveryAdvisor.analyze(graph,
            listOf(event("task-approval-001", "needs_approval")), now)
        assertEquals(1, result.size)
        assertEquals(PeeLinkRecoveryKind.INTERRUPTED_APPROVAL, result.single().kind)
    }
}

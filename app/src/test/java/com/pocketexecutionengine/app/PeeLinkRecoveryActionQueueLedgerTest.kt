package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PeeLinkRecoveryActionQueueLedgerTest {
    private val now = Instant.parse("2026-12-12T12:00:00Z")
    private fun id(index: Int) = "%08x-0000-4000-8000-%012x".format(index, index)

    @Test
    fun enqueueCreatesPendingActionWithStableIdentityAndTimestamp() {
        val result = PeeLinkRecoveryActionQueueLedger.enqueue(
            emptyList(), "task-action-0001",
            PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN, now, id(1)
        )
        assertEquals(1, result.size)
        assertEquals(id(1), result.single().actionId)
        assertEquals(PeeLinkRecoveryActionStatus.PENDING_CONFIRMATION, result.single().status)
        assertEquals(now, result.single().createdAt)
        assertEquals(now, result.single().updatedAt)
    }

    @Test
    fun transitionFinalizesPendingActionAndRetainsHistory() {
        val pending = PeeLinkRecoveryActionQueueLedger.enqueue(
            emptyList(), "task-action-0001",
            PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN, now, id(2)
        )
        val updated = PeeLinkRecoveryActionQueueLedger.transition(
            pending, id(2), PeeLinkRecoveryActionStatus.APPROVED,
            now.plusSeconds(30), "GitHub accepted approval"
        )
        assertEquals(1, updated.size)
        assertEquals(PeeLinkRecoveryActionStatus.APPROVED, updated.single().status)
        assertEquals(now, updated.single().createdAt)
        assertEquals(now.plusSeconds(30), updated.single().updatedAt)
        assertEquals("GitHub accepted approval", updated.single().detail)
    }

    @Test
    fun pendingActionCanBeCancelledOrMarkedForReconciliation() {
        val pending = PeeLinkRecoveryActionQueueLedger.enqueue(
            emptyList(), "task-action-0001",
            PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN, now, id(3)
        )
        assertEquals(
            PeeLinkRecoveryActionStatus.CANCELLED,
            PeeLinkRecoveryActionQueueLedger.transition(
                pending, id(3), PeeLinkRecoveryActionStatus.CANCELLED, now
            ).single().status
        )
        assertEquals(
            PeeLinkRecoveryActionStatus.OUTCOME_UNKNOWN,
            PeeLinkRecoveryActionQueueLedger.transition(
                pending, id(3), PeeLinkRecoveryActionStatus.OUTCOME_UNKNOWN,
                now, "Remote write response was ambiguous"
            ).single().status
        )
    }

    @Test
    fun finalizedActionCannotBeTransitionedAgain() {
        val pending = PeeLinkRecoveryActionQueueLedger.enqueue(
            emptyList(), "task-action-0001",
            PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN, now, id(4)
        )
        val approved = PeeLinkRecoveryActionQueueLedger.transition(
            pending, id(4), PeeLinkRecoveryActionStatus.APPROVED, now
        )
        assertRejected {
            PeeLinkRecoveryActionQueueLedger.transition(
                approved, id(4), PeeLinkRecoveryActionStatus.CANCELLED, now
            )
        }
    }

    @Test
    fun filtersByStatusAndSearchesTaskOrActionIdentifiers() {
        val first = PeeLinkRecoveryActionQueueLedger.enqueue(
            emptyList(), "task-action-0001",
            PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN, now, id(5)
        )
        val second = PeeLinkRecoveryActionQueueLedger.enqueue(
            first, "task-action-0002",
            PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN, now.plusSeconds(1), id(6)
        )
        val mixed = PeeLinkRecoveryActionQueueLedger.transition(
            second, id(5), PeeLinkRecoveryActionStatus.APPROVED, now.plusSeconds(2)
        )
        assertEquals(1, PeeLinkRecoveryActionQueueLedger.filter(
            mixed, PeeLinkRecoveryActionQueueFilter.PENDING
        ).size)
        assertEquals("task-action-0001", PeeLinkRecoveryActionQueueLedger.filter(
            mixed, PeeLinkRecoveryActionQueueFilter.APPROVED, "0001"
        ).single().taskId)
        assertTrue(PeeLinkRecoveryActionQueueLedger.filter(
            mixed, PeeLinkRecoveryActionQueueFilter.ALL, id(6).uppercase()
        ).single().taskId == "task-action-0002")
        assertFalse(PeeLinkRecoveryActionQueueLedger.filter(
            mixed, PeeLinkRecoveryActionQueueFilter.CANCELLED
        ).isNotEmpty())
    }

    @Test
    fun retainsOnlyNewestOneHundredActions() {
        var entries = emptyList<PeeLinkRecoveryActionQueueEntry>()
        (1..110).forEach { index ->
            entries = PeeLinkRecoveryActionQueueLedger.enqueue(
                entries, "task-action-$index",
                PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN,
                now.plusSeconds(index.toLong()), id(index)
            )
        }
        assertEquals(100, entries.size)
        assertEquals("task-action-110", entries.first().taskId)
        assertFalse(entries.any { it.taskId == "task-action-1" })
    }

    @Test
    fun rejectsMalformedTaskAndActionIds() {
        assertRejected {
            PeeLinkRecoveryActionQueueLedger.enqueue(
                emptyList(), "../bad", PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN, now, id(7)
            )
        }
        assertRejected {
            PeeLinkRecoveryActionQueueLedger.enqueue(
                emptyList(), "task-action-0001", PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN, now, "bad"
            )
        }
    }

    private fun assertRejected(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected validation failure")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().isNotBlank())
        }
    }
}

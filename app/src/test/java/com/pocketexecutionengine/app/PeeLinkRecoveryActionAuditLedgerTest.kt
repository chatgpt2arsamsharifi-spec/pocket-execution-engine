package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PeeLinkRecoveryActionAuditLedgerTest {
    private val now = Instant.parse("2026-12-12T12:00:00Z")
    private fun approval(index: Int) = "%08x-0000-4000-8000-%012x".format(index, index)

    @Test
    fun recordsSuccessfulApprovalWithTaskAndTime() {
        val entries = PeeLinkRecoveryActionAuditLedger.recordApproval(
            emptyList(), "task-audit-0001", approval(1), now
        )
        assertEquals(1, entries.size)
        assertEquals("task-audit-0001", entries.single().taskId)
        assertEquals(PeeLinkRecoveryAction.APPROVE_ONE_TIME_RERUN, entries.single().action)
        assertEquals(approval(1), entries.single().approvalId)
        assertEquals(now, entries.single().recordedAt)
    }

    @Test
    fun sameApprovalIdIsIdempotentAndCanRefreshTimestamp() {
        val first = PeeLinkRecoveryActionAuditLedger.recordApproval(
            emptyList(), "task-audit-0001", approval(2), now
        )
        val second = PeeLinkRecoveryActionAuditLedger.recordApproval(
            first, "task-audit-0001", approval(2), now.plusSeconds(60)
        )
        assertEquals(1, second.size)
        assertEquals(now.plusSeconds(60), second.single().recordedAt)
    }

    @Test
    fun retainsNewestOneHundredActions() {
        val entries = (1..110).map { index ->
            PeeLinkRecoveryActionAuditEntry(
                taskId = "task-audit-$index",
                action = PeeLinkRecoveryAction.APPROVE_ONE_TIME_RERUN,
                approvalId = approval(index),
                recordedAt = now.plusSeconds(index.toLong())
            )
        }
        val bounded = PeeLinkRecoveryActionAuditLedger.recordApproval(
            entries, "task-audit-newest", approval(111), now.plusSeconds(1000)
        )
        assertEquals(100, bounded.size)
        assertEquals("task-audit-newest", bounded.first().taskId)
        assertFalse(bounded.any { it.taskId == "task-audit-1" })
    }

    @Test
    fun rejectsMalformedTaskAndApprovalIds() {
        assertRejected { PeeLinkRecoveryActionAuditLedger.recordApproval(emptyList(), "../bad", approval(1), now) }
        assertRejected { PeeLinkRecoveryActionAuditLedger.recordApproval(emptyList(), "task-audit-0001", "not-a-uuid", now) }
    }

    private fun assertRejected(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected malformed audit entry rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().isNotBlank())
        }
    }
}

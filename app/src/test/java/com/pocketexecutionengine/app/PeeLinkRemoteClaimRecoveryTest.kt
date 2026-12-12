package com.pocketexecutionengine.app

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PeeLinkRemoteClaimRecoveryTest {
    private val now = Instant.parse("2026-12-11T12:00:00Z")
    private val freshClaim = PeeLinkClaimInspection(
        "task-00000001", "device-other-001", now.minusSeconds(60)
    )
    private val staleClaim = freshClaim.copy(claimedAt = now.minusSeconds(13 * 60L))

    private fun result(status: PeeLinkStatus, retryable: Boolean = false) = PeeLinkResult(
        taskId = "task-00000001",
        status = status,
        startedAt = now.minusSeconds(30),
        completedAt = now,
        executionDurationMs = 30_000,
        exitCode = if (status == PeeLinkStatus.COMPLETED) 0 else 1,
        structuredLogs = JSONArray(),
        errors = JSONArray(),
        testResults = JSONArray(),
        changedFiles = JSONArray(),
        artifactManifest = JSONArray(),
        retryable = retryable
    )

    @Test
    fun completedRemoteResultReconcilesAndMarksTaskProcessed() {
        val resolution = PeeLinkRemoteClaimRecovery.resolve(
            freshClaim, result(PeeLinkStatus.COMPLETED), now
        )
        assertEquals("completed", resolution.activityStatus)
        assertTrue(resolution.markProcessed)
    }

    @Test
    fun terminalFailureAndCancellationAreReconciledAsProcessed() {
        val failed = PeeLinkRemoteClaimRecovery.resolve(
            freshClaim, result(PeeLinkStatus.FAILED), now
        )
        val cancelled = PeeLinkRemoteClaimRecovery.resolve(
            freshClaim, result(PeeLinkStatus.CANCELLED), now
        )
        assertEquals("failed", failed.activityStatus)
        assertTrue(failed.markProcessed)
        assertEquals("cancelled", cancelled.activityStatus)
        assertTrue(cancelled.markProcessed)
    }

    @Test
    fun retryableFailureAndNeedsApprovalRemainUnresolved() {
        val retry = PeeLinkRemoteClaimRecovery.resolve(
            freshClaim, result(PeeLinkStatus.FAILED, retryable = true), now
        )
        val approval = PeeLinkRemoteClaimRecovery.resolve(
            freshClaim, result(PeeLinkStatus.NEEDS_APPROVAL), now
        )
        assertEquals("retry_wait", retry.activityStatus)
        assertFalse(retry.markProcessed)
        assertEquals("needs_approval", approval.activityStatus)
        assertFalse(approval.markProcessed)
    }

    @Test
    fun staleClaimWithoutTerminalResultRequiresReviewButIsNotStolen() {
        val resolution = PeeLinkRemoteClaimRecovery.resolve(staleClaim, null, now)
        assertEquals("stale_claim_review", resolution.activityStatus)
        assertFalse(resolution.markProcessed)
    }

    @Test
    fun runningRemoteResultOverridesAgeBasedStaleWarning() {
        val resolution = PeeLinkRemoteClaimRecovery.resolve(
            staleClaim, result(PeeLinkStatus.RUNNING), now
        )
        assertEquals("remote_claimed", resolution.activityStatus)
        assertFalse(resolution.markProcessed)
    }

    @Test
    fun mismatchedResultCannotBeAppliedToClaim() {
        val other = result(PeeLinkStatus.COMPLETED).copy(taskId = "task-00000002")
        try {
            PeeLinkRemoteClaimRecovery.resolve(freshClaim, other, now)
            throw AssertionError("Mismatched Task ID must be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}

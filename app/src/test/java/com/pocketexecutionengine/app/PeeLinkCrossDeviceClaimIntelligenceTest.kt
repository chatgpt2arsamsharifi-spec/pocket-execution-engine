package com.pocketexecutionengine.app

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class PeeLinkCrossDeviceClaimIntelligenceTest {
    private val now = Instant.parse("2026-12-12T13:30:00Z")
    private val local = "device-local-0001"
    private val foreign = "device-remote-0001"
    private fun claim(owner: String = foreign, at: Instant = now.minusSeconds(60)) =
        PeeLinkClaimInspection("task-cross-device-01", owner, at)

    private fun result(status: PeeLinkStatus, retryable: Boolean = false) = PeeLinkResult(
        taskId = "task-cross-device-01", status = status,
        startedAt = now.minusSeconds(30), completedAt = now,
        executionDurationMs = 30_000, exitCode = 0,
        structuredLogs = JSONArray(), errors = JSONArray(),
        testResults = JSONArray(), changedFiles = JSONArray(),
        artifactManifest = JSONArray(), retryable = retryable
    )

    @Test fun distinguishesForeignActiveClaim() {
        val assessed = PeeLinkCrossDeviceClaimIntelligence.assess(claim(), null, now, local)
        assertEquals(PeeLinkCrossDeviceState.OTHER_DEVICE_ACTIVE, assessed.state)
        assertEquals("cross_device_owner", assessed.activityStatus)
        assertEquals(foreign, assessed.ownerDeviceId)
        assertFalse(assessed.requiresOwnerReview)
        assertFalse(assessed.markProcessed)
    }

    @Test fun staleForeignClaimRequiresReviewButNeverMarksProcessed() {
        val assessed = PeeLinkCrossDeviceClaimIntelligence.assess(
            claim(at = now.minusSeconds(13 * 60L)), null, now, local
        )
        assertEquals(PeeLinkCrossDeviceState.OTHER_DEVICE_STALE, assessed.state)
        assertTrue(assessed.requiresOwnerReview)
        assertFalse(assessed.markProcessed)
        assertTrue(assessed.detail.contains("not a lease"))
    }

    @Test fun freshHeartbeatKeepsOldForeignClaimClassifiedAsActive() {
        val oldClaim = claim(at = now.minusSeconds(20 * 60L))
        val recentHeartbeat = PeeLinkDeviceHeartbeat.create(foreign, now.minusSeconds(30), "working")
        val assessed = PeeLinkCrossDeviceClaimIntelligence.assess(
            oldClaim, null, now, local, recentHeartbeat
        )
        assertEquals(PeeLinkCrossDeviceState.OTHER_DEVICE_ACTIVE, assessed.state)
        assertEquals(PeeLinkDeviceHealthState.ONLINE, assessed.deviceHealth)
        assertFalse(assessed.requiresOwnerReview)
    }

    @Test fun staleHeartbeatDoesNotRescueOldForeignClaim() {
        val oldClaim = claim(at = now.minusSeconds(20 * 60L))
        val oldHeartbeat = PeeLinkDeviceHeartbeat.create(foreign, now.minusSeconds(31 * 60L), "idle")
        val assessed = PeeLinkCrossDeviceClaimIntelligence.assess(
            oldClaim, null, now, local, oldHeartbeat
        )
        assertEquals(PeeLinkCrossDeviceState.OTHER_DEVICE_STALE, assessed.state)
        assertEquals(PeeLinkDeviceHealthState.STALE, assessed.deviceHealth)
        assertTrue(assessed.requiresOwnerReview)
    }

    @Test fun heartbeatForDifferentDeviceCannotInfluenceClaimAssessment() {
        val wrongHeartbeat = PeeLinkDeviceHeartbeat.create("device-other-0001", now, "working")
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkCrossDeviceClaimIntelligence.assess(
                claim(), null, now, local, wrongHeartbeat
            )
        }
    }

    @Test fun matchingLocalOwnerIsReportedAsLedgerInconsistency() {
        val assessed = PeeLinkCrossDeviceClaimIntelligence.assess(claim(local), null, now, local)
        assertEquals(PeeLinkCrossDeviceState.SELF_OWNED, assessed.state)
        assertTrue(assessed.requiresOwnerReview)
    }

    @Test fun futureTimestampIsClockSkewNotFreshOwnership() {
        val assessed = PeeLinkCrossDeviceClaimIntelligence.assess(
            claim(at = now.plusSeconds(60)), null, now, local
        )
        assertEquals(PeeLinkCrossDeviceState.CLAIM_CLOCK_SKEW, assessed.state)
        assertTrue(assessed.requiresOwnerReview)
    }

    @Test fun missingClaimDoesNotBecomeVerifiedAbsenceOrTakeover() {
        val assessed = PeeLinkCrossDeviceClaimIntelligence.assess(null, null, now, local)
        assertEquals(PeeLinkCrossDeviceState.CLAIM_UNAVAILABLE, assessed.state)
        assertTrue(assessed.requiresOwnerReview)
        assertFalse(assessed.markProcessed)
    }

    @Test fun terminalResultOverridesAgeBasedStaleWarning() {
        val assessed = PeeLinkCrossDeviceClaimIntelligence.assess(
            claim(at = now.minusSeconds(30 * 60L)), result(PeeLinkStatus.COMPLETED), now, local
        )
        assertEquals(PeeLinkCrossDeviceState.REMOTE_RESULT_TERMINAL, assessed.state)
        assertEquals("completed", assessed.activityStatus)
        assertTrue(assessed.markProcessed)
    }

    @Test fun terminalResultCanReconcileWhenClaimMarkerIsUnavailable() {
        val assessed = PeeLinkCrossDeviceClaimIntelligence.assess(
            null, result(PeeLinkStatus.COMPLETED), now, local
        )
        assertEquals(PeeLinkCrossDeviceState.REMOTE_RESULT_TERMINAL, assessed.state)
        assertTrue(assessed.markProcessed)
    }

    @Test fun terminalResultTakesPrecedenceOverClaimClockSkew() {
        val assessed = PeeLinkCrossDeviceClaimIntelligence.assess(
            claim(at = now.plusSeconds(60)), result(PeeLinkStatus.COMPLETED), now, local
        )
        assertEquals(PeeLinkCrossDeviceState.REMOTE_RESULT_TERMINAL, assessed.state)
        assertTrue(assessed.markProcessed)
    }

    @Test fun retryableAndApprovalResultsRemainUnresolved() {
        val retry = PeeLinkCrossDeviceClaimIntelligence.assess(
            claim(), result(PeeLinkStatus.FAILED, retryable = true), now, local
        )
        val approval = PeeLinkCrossDeviceClaimIntelligence.assess(
            claim(), result(PeeLinkStatus.NEEDS_APPROVAL), now, local
        )
        assertEquals(PeeLinkCrossDeviceState.REMOTE_RESULT_RETRYABLE, retry.state)
        assertFalse(retry.markProcessed)
        assertEquals(PeeLinkCrossDeviceState.REMOTE_RESULT_NEEDS_APPROVAL, approval.state)
        assertTrue(approval.requiresOwnerReview)
    }

    @Test fun mismatchedResultIsRejected() {
        val wrong = result(PeeLinkStatus.COMPLETED).copy(taskId = "task-someone-else")
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkCrossDeviceClaimIntelligence.assess(claim(), wrong, now, local)
        }
    }
}

package com.pocketexecutionengine.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class PeeLinkRecoveryReconciliationTest {
    private val now = Instant.parse("2026-12-12T13:00:00Z")
    private val taskId = "task-reconcile-0001"
    private val validSha = "0123456789abcdef0123456789abcdef01234567"

    private class Ledger : PeeLinkTaskLedger {
        override fun isCompleted(idempotencyKey: String) = false
        override fun isClaimed(idempotencyKey: String) = false
        override fun recordClaimed(idempotencyKey: String) {}
        override fun recordCompleted(idempotencyKey: String) {}
        override fun cachedResult(idempotencyKey: String): PeeLinkResult? = null
        override fun cacheResult(idempotencyKey: String, result: PeeLinkResult) {}
    }

    private class Transport(
        private val response: (String, String, String?) -> GitHubHttpResponse
    ) : GitHubHttpTransport {
        override fun execute(method: String, path: String, body: String?): GitHubHttpResponse =
            response(method, path, body)
    }

    private fun client(response: GitHubHttpResponse) = PeeLinkGitHubQueueClient(
        repository = "owner/project",
        branch = "main",
        tokenProvider = { "test-token" },
        transport = Transport { _, path, _ ->
            assertTrue(path.contains("/bridge/v1/control/$taskId.json?ref=main"))
            response
        },
        ledger = Ledger(),
        clock = { now }
    )

    private fun content(marker: JSONObject, sha: String = validSha) = GitHubHttpResponse(
        200,
        JSONObject()
            .put("encoding", "base64")
            .put("content", Base64Wire.encode(marker.toString().toByteArray(Charsets.UTF_8)))
            .put("sha", sha)
            .toString()
    )

    private fun marker(
        action: String = "approve_rerun",
        id: String = taskId
    ) = JSONObject()
        .put("protocol_version", "1.0")
        .put("task_id", id)
        .put("action", action)
        .put("approval_id", "approval-00000001")
        .put("approved_at", now.toString())
        .apply {
            if (action == "approval_consumed") put("consumed_at", now.plusSeconds(1).toString())
        }

    @Test
    fun recognizesPendingApprovalMarkerAndReturnsBlobSha() {
        val inspected = client(content(marker())).inspectRerunApproval(taskId, "approval-00000001")
        assertEquals(PeeLinkRerunApprovalRemoteState.PENDING, inspected.state)
        assertEquals(validSha, inspected.markerSha)
    }

    @Test
    fun recognizesConsumedApprovalMarker() {
        val inspected = client(content(marker(action = "approval_consumed"))).inspectRerunApproval(taskId, "approval-00000001")
        assertEquals(PeeLinkRerunApprovalRemoteState.CONSUMED, inspected.state)
    }

    @Test
    fun treatsOnlyNotFoundAsVerifiedAbsence() {
        val inspected = client(GitHubHttpResponse(404, "not found")).inspectRerunApproval(taskId, "approval-00000001")
        assertEquals(PeeLinkRerunApprovalRemoteState.NOT_FOUND, inspected.state)
        assertNull(inspected.markerSha)
    }

    @Test
    fun rejectsMalformedJsonAndMismatchedTaskId() {
        val malformed = GitHubHttpResponse(200, """{"encoding":"base64","content":"bm90LWpzb24=","sha":"$validSha"}""")
        assertThrows(Exception::class.java) { client(malformed).inspectRerunApproval(taskId, "approval-00000001") }
        assertThrows(IllegalArgumentException::class.java) {
            client(content(marker(id = "task-reconcile-0002"))).inspectRerunApproval(taskId, "approval-00000001")
        }
    }

    @Test
    fun recognizesOlderConsumedMarkerAsNotSubmittedForThisAction() {
        val older = marker(action = "approval_consumed").put("approval_id", "older-approval-0001")
        val inspected = client(content(older)).inspectRerunApproval(taskId, "approval-00000001")
        assertEquals(PeeLinkRerunApprovalRemoteState.PREVIOUS_CONSUMED, inspected.state)
        assertEquals(validSha, inspected.markerSha)
    }

    @Test
    fun doesNotAcceptAnotherPendingApprovalAsThisAction() {
        val other = marker().put("approval_id", "other-approval-0001")
        assertThrows(IllegalArgumentException::class.java) {
            client(content(other)).inspectRerunApproval(taskId, "approval-00000001")
        }
    }

    @Test
    fun rejectsUnknownActionAndInvalidBlobSha() {
        assertThrows(IllegalArgumentException::class.java) {
            client(content(marker(action = "cancel"))).inspectRerunApproval(taskId, "approval-00000001")
        }
        assertThrows(IllegalArgumentException::class.java) {
            client(content(marker(), sha = "not-a-git-sha")).inspectRerunApproval(taskId, "approval-00000001")
        }
    }

    @Test
    fun transportFailureRemainsAnErrorRatherThanAbsence() {
        val failing = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "test-token" },
            Transport { _, _, _ -> GitHubHttpResponse(503, "temporarily unavailable") },
            Ledger(), { now }
        )
        assertThrows(GitHubApiException::class.java) {
            failing.inspectRerunApproval(taskId, "approval-00000001")
        }
    }

    @Test
    fun reconcilesOnlyUnknownActionsAndPersistsRemoteEvidenceInLedger() {
        val pending = PeeLinkRecoveryActionQueueLedger.enqueue(
            emptyList(), taskId, PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN,
            now, "11111111-1111-4111-8111-111111111111"
        )
        val unknown = PeeLinkRecoveryActionQueueLedger.transition(
            pending, "11111111-1111-4111-8111-111111111111",
            PeeLinkRecoveryActionStatus.OUTCOME_UNKNOWN, now.plusSeconds(1)
        )
        val reconciled = PeeLinkRecoveryActionQueueLedger.reconcile(
            unknown,
            "11111111-1111-4111-8111-111111111111",
            PeeLinkRerunApprovalInspection(PeeLinkRerunApprovalRemoteState.PENDING, validSha),
            now.plusSeconds(2)
        ).single()
        assertEquals(PeeLinkRecoveryActionStatus.APPROVED, reconciled.status)
        assertEquals(now.plusSeconds(2), reconciled.verifiedAt)
        assertEquals(validSha, reconciled.remoteMarkerSha)
        assertEquals(PeeLinkRerunApprovalRemoteState.PENDING, reconciled.remoteState)
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkRecoveryActionQueueLedger.transition(
                unknown, "11111111-1111-4111-8111-111111111111",
                PeeLinkRecoveryActionStatus.CANCELLED, now.plusSeconds(3)
            )
        }
    }

    @Test
    fun verifiedAbsenceBecomesNotSubmittedAndCanBeFiltered() {
        val pending = PeeLinkRecoveryActionQueueLedger.enqueue(
            emptyList(), taskId, PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN,
            now, "22222222-2222-4222-8222-222222222222"
        )
        val unknown = PeeLinkRecoveryActionQueueLedger.transition(
            pending, "22222222-2222-4222-8222-222222222222",
            PeeLinkRecoveryActionStatus.OUTCOME_UNKNOWN, now.plusSeconds(1)
        )
        val reconciled = PeeLinkRecoveryActionQueueLedger.reconcile(
            unknown,
            "22222222-2222-4222-8222-222222222222",
            PeeLinkRerunApprovalInspection(PeeLinkRerunApprovalRemoteState.NOT_FOUND),
            now.plusSeconds(2)
        )
        assertEquals(PeeLinkRecoveryActionStatus.RECONCILED_NOT_FOUND, reconciled.single().status)
        assertNull(reconciled.single().remoteMarkerSha)
        assertEquals(1, PeeLinkRecoveryActionQueueLedger.filter(
            reconciled, PeeLinkRecoveryActionQueueFilter.NOT_SUBMITTED
        ).size)
    }
}

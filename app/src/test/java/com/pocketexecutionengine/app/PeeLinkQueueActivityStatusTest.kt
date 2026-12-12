package com.pocketexecutionengine.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeeLinkQueueActivityStatusTest {
    @Test
    fun acceptsEveryWorkerPublishedActivityState() {
        val workerStates = setOf(
            "queued",
            "claimed",
            "running",
            "retry_wait",
            "completed",
            "failed",
            "cancelled",
            "needs_approval",
            "worker_error",
            "dependency_wait",
            "scheduled_wait",
            "invalid_task",
            "remote_claimed",
            "stale_claim_review",
            "permission_wait"
        )

        assertTrue(PeeLinkQueueActivityStore.ALLOWED_STATUSES.containsAll(workerStates))
    }

    @Test
    fun rejectsUnknownActivityStates() {
        assertFalse(PeeLinkQueueActivityStore.ALLOWED_STATUSES.contains("secret_state"))
        assertFalse(PeeLinkQueueActivityStore.ALLOWED_STATUSES.contains(""))
    }
}

package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PeeLinkRecoveryReviewLedgerTest {
    private val now = Instant.parse("2026-12-12T12:00:00Z")

    @Test
    fun marksOnlyMatchingTaskAndAdviceKindAsReviewed() {
        val reviews = PeeLinkRecoveryReviewLedger.markReviewed(
            emptyList(), "task-review-0001", PeeLinkRecoveryKind.STALE_EXECUTION, now
        )
        assertTrue(PeeLinkRecoveryReviewLedger.isReviewed(
            reviews, "task-review-0001", PeeLinkRecoveryKind.STALE_EXECUTION
        ))
        assertFalse(PeeLinkRecoveryReviewLedger.isReviewed(
            reviews, "task-review-0001", PeeLinkRecoveryKind.INTERRUPTED_APPROVAL
        ))
        assertFalse(PeeLinkRecoveryReviewLedger.isReviewed(
            reviews, "task-other-00001", PeeLinkRecoveryKind.STALE_EXECUTION
        ))
    }

    @Test
    fun reviewingAgainUpdatesTimestampWithoutDuplicate() {
        val first = PeeLinkRecoveryReviewLedger.markReviewed(
            emptyList(), "task-review-0001", PeeLinkRecoveryKind.WORKER_ERROR, now
        )
        val second = PeeLinkRecoveryReviewLedger.markReviewed(
            first, "task-review-0001", PeeLinkRecoveryKind.WORKER_ERROR, now.plusSeconds(60)
        )
        assertEquals(1, second.size)
        assertEquals(now.plusSeconds(60), second.single().reviewedAt)
    }

    @Test
    fun retainsNewestTwoHundredUniqueReviews() {
        val reviews = (0..220).map { index ->
            PeeLinkRecoveryReview(
                taskId = "task-review-$index",
                kind = PeeLinkRecoveryKind.WORKER_ERROR,
                reviewedAt = now.plusSeconds(index.toLong())
            )
        }
        val bounded = PeeLinkRecoveryReviewLedger.markReviewed(
            reviews, "task-review-newest", PeeLinkRecoveryKind.WORKER_ERROR, now.plusSeconds(1000)
        )
        assertEquals(200, bounded.size)
        assertEquals("task-review-newest", bounded.first().taskId)
        assertFalse(bounded.any { it.taskId == "task-review-0" })
    }

    @Test
    fun rejectsMalformedTaskIds() {
        try {
            PeeLinkRecoveryReviewLedger.markReviewed(
                emptyList(), "../outside", PeeLinkRecoveryKind.WORKER_ERROR, now
            )
            throw AssertionError("Expected malformed Task ID rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().isNotBlank())
        }
    }
}

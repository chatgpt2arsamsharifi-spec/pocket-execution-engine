package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PeeLinkRecoveryCenterTest {
    private val now = Instant.parse("2026-12-12T12:00:00Z")

    private val advice = listOf(
        PeeLinkRecoveryAdvice(
            "task-urgent-0001",
            PeeLinkRecoveryKind.INTERRUPTED_APPROVAL,
            "Execution outcome is uncertain.",
            "Inspect side effects before considering a rerun."
        ),
        PeeLinkRecoveryAdvice(
            "task-waiting-0002",
            PeeLinkRecoveryKind.DEPENDENCY_WAIT,
            "A prerequisite Result is missing.",
            "Wait for the prerequisite Task."
        ),
        PeeLinkRecoveryAdvice(
            "task-failed-0003",
            PeeLinkRecoveryKind.FAILED_RESULT,
            "The Task returned a failed Result.",
            "Inspect errors and correct the cause."
        )
    )

    private val reviews = listOf(
        PeeLinkRecoveryReview(
            "task-waiting-0002",
            PeeLinkRecoveryKind.DEPENDENCY_WAIT,
            now
        )
    )

    @Test
    fun summaryCountsReviewedUnreviewedAndUrgentSignals() {
        assertEquals(
            PeeLinkRecoveryCenterSummary(total = 3, unreviewed = 2, reviewed = 1, urgent = 2),
            PeeLinkRecoveryCenter.summary(advice, reviews)
        )
    }

    @Test
    fun filtersUnreviewedAndReviewedWithoutRemovingAdvice() {
        assertEquals(
            listOf("task-urgent-0001", "task-failed-0003"),
            PeeLinkRecoveryCenter.filter(
                advice, reviews, "", PeeLinkRecoveryCenterFilter.UNREVIEWED
            ).map { it.taskId }
        )
        assertEquals(
            listOf("task-waiting-0002"),
            PeeLinkRecoveryCenter.filter(
                advice, reviews, "", PeeLinkRecoveryCenterFilter.REVIEWED
            ).map { it.taskId }
        )
        assertEquals(3, PeeLinkRecoveryCenter.filter(
            advice, reviews, "", PeeLinkRecoveryCenterFilter.ALL
        ).size)
    }

    @Test
    fun urgentFilterOnlyReturnsHighImpactRecoveryKinds() {
        val result = PeeLinkRecoveryCenter.filter(
            advice, emptyList(), "", PeeLinkRecoveryCenterFilter.URGENT
        )
        assertEquals(setOf("task-urgent-0001", "task-failed-0003"), result.map { it.taskId }.toSet())
    }

    @Test
    fun searchMatchesTaskIdAndRecommendationTextCaseInsensitively() {
        assertEquals(
            listOf("task-urgent-0001"),
            PeeLinkRecoveryCenter.filter(
                advice, emptyList(), "URGENT-0001", PeeLinkRecoveryCenterFilter.ALL
            ).map { it.taskId }
        )
        assertEquals(
            listOf("task-failed-0003"),
            PeeLinkRecoveryCenter.filter(
                advice, emptyList(), "FAILED RESULT", PeeLinkRecoveryCenterFilter.ALL
            ).map { it.taskId }
        )
        assertTrue(PeeLinkRecoveryCenter.filter(
            advice, emptyList(), "no-match", PeeLinkRecoveryCenterFilter.ALL
        ).isEmpty())
    }

    @Test
    fun whitespaceQueryBehavesLikeNoQuery() {
        assertEquals(
            advice.size,
            PeeLinkRecoveryCenter.filter(
                advice, emptyList(), "   ", PeeLinkRecoveryCenterFilter.ALL
            ).size
        )
    }
}

package com.pocketexecutionengine.app

/** Local view filters for the recovery control center. */
enum class PeeLinkRecoveryCenterFilter(val label: String) {
    ALL("All"),
    UNREVIEWED("Unreviewed"),
    REVIEWED("Reviewed"),
    URGENT("Urgent")
}

data class PeeLinkRecoveryCenterSummary(
    val total: Int,
    val unreviewed: Int,
    val reviewed: Int,
    val urgent: Int
)

/**
 * Read-only projection over recovery advice and local review acknowledgements.
 * A review is an acknowledgement only; it never means the underlying issue is fixed.
 */
object PeeLinkRecoveryCenter {
    private val urgentKinds = setOf(
        PeeLinkRecoveryKind.INTERRUPTED_APPROVAL,
        PeeLinkRecoveryKind.STALE_EXECUTION,
        PeeLinkRecoveryKind.STALE_CLAIM,
        PeeLinkRecoveryKind.INVALID_TASK,
        PeeLinkRecoveryKind.WORKER_ERROR,
        PeeLinkRecoveryKind.FAILED_RESULT,
        PeeLinkRecoveryKind.DEPENDENCY_CYCLE,
        PeeLinkRecoveryKind.DEPENDENCY_BLOCKED
    )

    fun summary(
        advice: List<PeeLinkRecoveryAdvice>,
        reviews: List<PeeLinkRecoveryReview>
    ): PeeLinkRecoveryCenterSummary {
        val reviewedCount = advice.count { isReviewed(reviews, it) }
        return PeeLinkRecoveryCenterSummary(
            total = advice.size,
            unreviewed = advice.size - reviewedCount,
            reviewed = reviewedCount,
            urgent = advice.count { it.kind in urgentKinds }
        )
    }

    fun filter(
        advice: List<PeeLinkRecoveryAdvice>,
        reviews: List<PeeLinkRecoveryReview>,
        query: String,
        filter: PeeLinkRecoveryCenterFilter
    ): List<PeeLinkRecoveryAdvice> {
        val normalizedQuery = query.trim().lowercase()
        return advice.filter { item ->
            val reviewed = isReviewed(reviews, item)
            val matchesFilter = when (filter) {
                PeeLinkRecoveryCenterFilter.ALL -> true
                PeeLinkRecoveryCenterFilter.UNREVIEWED -> !reviewed
                PeeLinkRecoveryCenterFilter.REVIEWED -> reviewed
                PeeLinkRecoveryCenterFilter.URGENT -> item.kind in urgentKinds
            }
            val matchesQuery = normalizedQuery.isBlank() ||
                item.taskId.lowercase().contains(normalizedQuery) ||
                item.kind.label.lowercase().contains(normalizedQuery) ||
                item.reason.lowercase().contains(normalizedQuery) ||
                item.nextStep.lowercase().contains(normalizedQuery)
            matchesFilter && matchesQuery
        }.sortedWith(
            compareBy<PeeLinkRecoveryAdvice> { it.kind.rank }.thenBy { it.taskId }
        )
    }

    private fun isReviewed(
        reviews: List<PeeLinkRecoveryReview>,
        advice: PeeLinkRecoveryAdvice
    ): Boolean = PeeLinkRecoveryReviewLedger.isReviewed(
        reviews,
        advice.taskId,
        advice.kind
    )
}

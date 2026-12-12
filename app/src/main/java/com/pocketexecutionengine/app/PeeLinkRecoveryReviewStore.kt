package com.pocketexecutionengine.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

data class PeeLinkRecoveryReview(
    val taskId: String,
    val kind: PeeLinkRecoveryKind,
    val reviewedAt: Instant
)

/** Pure bounded ledger operations shared by the local persistence adapter and tests. */
object PeeLinkRecoveryReviewLedger {
    const val MAX_REVIEWS = 200

    fun markReviewed(
        current: List<PeeLinkRecoveryReview>,
        taskId: String,
        kind: PeeLinkRecoveryKind,
        now: Instant
    ): List<PeeLinkRecoveryReview> {
        require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}")))
        val next = current.filterNot { it.taskId == taskId && it.kind == kind } +
            PeeLinkRecoveryReview(taskId, kind, now)
        return next.sortedByDescending { it.reviewedAt }
            .distinctBy { it.taskId to it.kind }
            .take(MAX_REVIEWS)
    }

    fun isReviewed(
        reviews: List<PeeLinkRecoveryReview>,
        taskId: String,
        kind: PeeLinkRecoveryKind
    ): Boolean = reviews.any { it.taskId == taskId && it.kind == kind }
}

/**
 * Local-only review acknowledgements. These never alter Tasks, claims,
 * permissions, Results, or repository state.
 */
class PeeLinkRecoveryReviewStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun read(): List<PeeLinkRecoveryReview> {
        val raw = preferences.getString(KEY_REVIEWS, "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                try {
                    val taskId = item.getString("task_id")
                    require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}")))
                    PeeLinkRecoveryReview(
                        taskId = taskId,
                        kind = PeeLinkRecoveryKind.valueOf(item.getString("kind")),
                        reviewedAt = Instant.parse(item.getString("reviewed_at"))
                    )
                } catch (_: Exception) {
                    null
                }
            }.sortedByDescending { it.reviewedAt }
                .distinctBy { it.taskId to it.kind }
                .take(PeeLinkRecoveryReviewLedger.MAX_REVIEWS)
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun markReviewed(
        taskId: String,
        kind: PeeLinkRecoveryKind,
        now: Instant = Instant.now()
    ): List<PeeLinkRecoveryReview> {
        val updated = PeeLinkRecoveryReviewLedger.markReviewed(read(), taskId, kind, now)
        val json = JSONArray().apply {
            updated.forEach { review ->
                put(
                    JSONObject()
                        .put("task_id", review.taskId)
                        .put("kind", review.kind.name)
                        .put("reviewed_at", review.reviewedAt.toString())
                )
            }
        }
        check(preferences.edit().putString(KEY_REVIEWS, json.toString()).commit()) {
            "Could not persist PEE Link recovery review"
        }
        return updated
    }

    companion object {
        const val PREFERENCES_NAME = "pee_link_recovery_reviews"
        private const val KEY_REVIEWS = "reviews"
    }
}

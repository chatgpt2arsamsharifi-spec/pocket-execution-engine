package com.pocketexecutionengine.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

data class PeeLinkQueueActivity(
    val eventId: String,
    val taskId: String,
    val status: String,
    val updatedAt: Instant,
    val detail: String
)

/**
 * Small bounded local activity journal for the queue UI.
 * It stores operational metadata only, never Task source or credentials.
 */
class PeeLinkQueueActivityStore(context: Context) {
    private val preferences: SharedPreferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun record(taskId: String, status: String, detail: String = "") {
        require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}")))
        require(status in ALLOWED_STATUSES)
        val safeDetail = detail.take(MAX_DETAIL_CHARS)
        val current = readJson()
        val existing = (0 until current.length()).mapNotNull { current.optJSONObject(it) }
        val latestForTask = existing.firstOrNull { it.optString("task_id") == taskId }
        // Polling repeats stable states. Keep the journal focused on transitions
        // rather than adding an identical event every 15-minute queue cycle.
        if (latestForTask != null &&
            latestForTask.optString("status") == status &&
            latestForTask.optString("detail") == safeDetail
        ) return

        val next = JSONArray()
        next.put(
            JSONObject()
                .put("event_id", UUID.randomUUID().toString())
                .put("task_id", taskId)
                .put("status", status)
                .put("updated_at", Instant.now().toString())
                .put("detail", safeDetail)
        )
        existing.take(MAX_ENTRIES - 1).forEach(next::put)
        check(preferences.edit().putString(KEY_ENTRIES, next.toString()).commit()) {
            "Could not persist PEE Link queue activity"
        }
    }

    @Synchronized
    fun recent(): List<PeeLinkQueueActivity> {
        val json = readJson()
        return (0 until json.length()).mapNotNull { index ->
            val item = json.optJSONObject(index) ?: return@mapNotNull null
            try {
                val taskId = item.getString("task_id")
                val status = item.getString("status")
                val updatedAt = Instant.parse(item.getString("updated_at"))
                PeeLinkQueueActivity(
                    eventId = item.optString("event_id").ifBlank {
                        "legacy:$taskId:$status:$updatedAt"
                    },
                    taskId = taskId,
                    status = status,
                    updatedAt = updatedAt,
                    detail = item.optString("detail")
                )
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun readJson(): JSONArray =
        try {
            JSONArray(preferences.getString(KEY_ENTRIES, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }

    companion object {
        const val PREFERENCES_NAME = "pee_link_queue_activity"
        private const val KEY_ENTRIES = "recent_entries"
        const val MAX_ENTRIES = 100
        private const val MAX_DETAIL_CHARS = 240
        internal val ALLOWED_STATUSES = setOf(
            "queued", "claimed", "running", "retry_wait", "completed", "failed",
            "cancelled", "needs_approval", "worker_error", "dependency_wait",
            "scheduled_wait", "invalid_task", "remote_claimed", "stale_claim_review",
            "permission_wait", "cross_device_owner", "self_claim_observed",
            "claim_unavailable", "claim_clock_skew"
        )
    }
}

package com.pocketexecutionengine.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

data class PeeLinkQueueActivity(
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
        val current = readJson()
        val retained = (0 until current.length()).mapNotNull { current.optJSONObject(it) }
            .filterNot { it.optString("task_id") == taskId }
            .toMutableList()
        retained.add(
            0,
            JSONObject()
                .put("task_id", taskId)
                .put("status", status)
                .put("updated_at", Instant.now().toString())
                .put("detail", detail.take(MAX_DETAIL_CHARS))
        )
        val next = JSONArray()
        retained.take(MAX_ENTRIES).forEach(next::put)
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
                PeeLinkQueueActivity(
                    taskId = item.getString("task_id"),
                    status = item.getString("status"),
                    updatedAt = Instant.parse(item.getString("updated_at")),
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
        private const val MAX_ENTRIES = 20
        private const val MAX_DETAIL_CHARS = 240
        internal val ALLOWED_STATUSES = setOf(
            "queued", "claimed", "running", "retry_wait", "completed", "failed",
            "cancelled", "needs_approval", "worker_error", "dependency_wait", "scheduled_wait", "invalid_task", "remote_claimed", "stale_claim_review"
        )
    }
}

package com.pocketexecutionengine.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

enum class PeeLinkRecoveryQueuedAction {
    APPROVE_ONE_TIME_RERUN
}

enum class PeeLinkRecoveryActionStatus(val label: String) {
    PENDING_CONFIRMATION("Pending confirmation"),
    APPROVED("Approved"),
    CANCELLED("Cancelled"),
    OUTCOME_UNKNOWN("Needs reconciliation")
}

enum class PeeLinkRecoveryActionQueueFilter(val label: String) {
    ALL("All"),
    PENDING("Pending"),
    APPROVED("Approved"),
    CANCELLED("Cancelled"),
    NEEDS_RECONCILIATION("Needs review")
}

data class PeeLinkRecoveryActionQueueEntry(
    val actionId: String,
    val taskId: String,
    val action: PeeLinkRecoveryQueuedAction,
    val status: PeeLinkRecoveryActionStatus,
    val createdAt: Instant,
    val updatedAt: Instant,
    val detail: String? = null
)

/** Pure, bounded local queue ledger. It never performs remote actions itself. */
object PeeLinkRecoveryActionQueueLedger {
    const val MAX_ENTRIES = 100
    private val taskIdPattern = Regex("[A-Za-z0-9._:-]{8,128}")
    private val actionIdPattern = Regex("[A-Fa-f0-9-]{36}")

    fun enqueue(
        current: List<PeeLinkRecoveryActionQueueEntry>,
        taskId: String,
        action: PeeLinkRecoveryQueuedAction,
        now: Instant,
        actionId: String = UUID.randomUUID().toString()
    ): List<PeeLinkRecoveryActionQueueEntry> {
        require(taskIdPattern.matches(taskId)) { "Invalid Task ID" }
        require(actionIdPattern.matches(actionId)) { "Invalid action ID" }
        require(current.none { it.actionId == actionId }) { "Action ID already exists" }
        val entry = PeeLinkRecoveryActionQueueEntry(
            actionId = actionId,
            taskId = taskId,
            action = action,
            status = PeeLinkRecoveryActionStatus.PENDING_CONFIRMATION,
            createdAt = now,
            updatedAt = now
        )
        return (listOf(entry) + current)
            .sortedByDescending { it.updatedAt }
            .take(MAX_ENTRIES)
    }

    fun transition(
        current: List<PeeLinkRecoveryActionQueueEntry>,
        actionId: String,
        status: PeeLinkRecoveryActionStatus,
        now: Instant,
        detail: String? = null
    ): List<PeeLinkRecoveryActionQueueEntry> {
        require(actionIdPattern.matches(actionId)) { "Invalid action ID" }
        val entry = current.firstOrNull { it.actionId == actionId }
            ?: throw IllegalArgumentException("Recovery action was not found")
        require(entry.status == PeeLinkRecoveryActionStatus.PENDING_CONFIRMATION) {
            "Only pending recovery actions can be finalized"
        }
        require(status != PeeLinkRecoveryActionStatus.PENDING_CONFIRMATION) {
            "A recovery action must transition to a final status"
        }
        val safeDetail = detail?.take(240)
        return current.map {
            if (it.actionId == actionId) it.copy(
                status = status,
                updatedAt = now,
                detail = safeDetail
            ) else it
        }.sortedByDescending { it.updatedAt }.take(MAX_ENTRIES)
    }

    fun filter(
        entries: List<PeeLinkRecoveryActionQueueEntry>,
        filter: PeeLinkRecoveryActionQueueFilter,
        query: String = ""
    ): List<PeeLinkRecoveryActionQueueEntry> {
        val normalized = query.trim().lowercase()
        return entries.filter { entry ->
            val matchesStatus = when (filter) {
                PeeLinkRecoveryActionQueueFilter.ALL -> true
                PeeLinkRecoveryActionQueueFilter.PENDING ->
                    entry.status == PeeLinkRecoveryActionStatus.PENDING_CONFIRMATION
                PeeLinkRecoveryActionQueueFilter.APPROVED ->
                    entry.status == PeeLinkRecoveryActionStatus.APPROVED
                PeeLinkRecoveryActionQueueFilter.CANCELLED ->
                    entry.status == PeeLinkRecoveryActionStatus.CANCELLED
                PeeLinkRecoveryActionQueueFilter.NEEDS_RECONCILIATION ->
                    entry.status == PeeLinkRecoveryActionStatus.OUTCOME_UNKNOWN
            }
            val matchesQuery = normalized.isBlank() ||
                entry.taskId.lowercase().contains(normalized) ||
                entry.actionId.lowercase().contains(normalized) ||
                entry.action.name.lowercase().contains(normalized) ||
                entry.status.label.lowercase().contains(normalized)
            matchesStatus && matchesQuery
        }.sortedByDescending { it.updatedAt }
    }
}

/** Device-local history for explicitly requested recovery actions. */
class PeeLinkRecoveryActionQueueStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun read(): List<PeeLinkRecoveryActionQueueEntry> {
        val raw = preferences.getString(KEY_ENTRIES, "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                runCatching {
                    val actionId = item.getString("action_id")
                    val taskId = item.getString("task_id")
                    require(actionId.matches(Regex("[A-Fa-f0-9-]{36}")))
                    require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}")))
                    PeeLinkRecoveryActionQueueEntry(
                        actionId = actionId,
                        taskId = taskId,
                        action = PeeLinkRecoveryQueuedAction.valueOf(item.getString("action")),
                        status = PeeLinkRecoveryActionStatus.valueOf(item.getString("status")),
                        createdAt = Instant.parse(item.getString("created_at")),
                        updatedAt = Instant.parse(item.getString("updated_at")),
                        detail = item.optString("detail").takeIf { it.isNotBlank() && it != "null" }?.take(240)
                    )
                }.getOrNull()
            }.distinctBy { it.actionId }
                .sortedByDescending { it.updatedAt }
                .take(PeeLinkRecoveryActionQueueLedger.MAX_ENTRIES)
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun enqueue(
        taskId: String,
        action: PeeLinkRecoveryQueuedAction,
        now: Instant = Instant.now()
    ): PeeLinkRecoveryActionQueueEntry {
        val updated = PeeLinkRecoveryActionQueueLedger.enqueue(read(), taskId, action, now)
        persist(updated)
        return updated.first()
    }

    @Synchronized
    fun transition(
        actionId: String,
        status: PeeLinkRecoveryActionStatus,
        now: Instant = Instant.now(),
        detail: String? = null
    ): List<PeeLinkRecoveryActionQueueEntry> {
        val updated = PeeLinkRecoveryActionQueueLedger.transition(read(), actionId, status, now, detail)
        persist(updated)
        return updated
    }

    private fun persist(entries: List<PeeLinkRecoveryActionQueueEntry>) {
        val json = JSONArray().apply {
            entries.forEach { entry ->
                put(
                    JSONObject()
                        .put("action_id", entry.actionId)
                        .put("task_id", entry.taskId)
                        .put("action", entry.action.name)
                        .put("status", entry.status.name)
                        .put("created_at", entry.createdAt.toString())
                        .put("updated_at", entry.updatedAt.toString())
                        .put("detail", entry.detail)
                )
            }
        }
        check(preferences.edit().putString(KEY_ENTRIES, json.toString()).commit()) {
            "Could not persist PEE Link recovery action queue"
        }
    }

    companion object {
        const val PREFERENCES_NAME = "pee_link_recovery_action_queue"
        private const val KEY_ENTRIES = "entries"
    }
}

package com.pocketexecutionengine.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

enum class PeeLinkRecoveryAction {
    APPROVE_ONE_TIME_RERUN
}

data class PeeLinkRecoveryActionAuditEntry(
    val taskId: String,
    val action: PeeLinkRecoveryAction,
    val approvalId: String,
    val recordedAt: Instant
)

/** Pure, bounded audit history for owner-issued recovery actions. */
object PeeLinkRecoveryActionAuditLedger {
    const val MAX_ENTRIES = 100
    private val taskIdPattern = Regex("[A-Za-z0-9._:-]{8,128}")
    private val approvalIdPattern = Regex("[A-Fa-f0-9-]{36}")

    fun recordApproval(
        current: List<PeeLinkRecoveryActionAuditEntry>,
        taskId: String,
        approvalId: String,
        now: Instant
    ): List<PeeLinkRecoveryActionAuditEntry> {
        require(taskIdPattern.matches(taskId)) { "Invalid Task ID" }
        require(approvalIdPattern.matches(approvalId)) { "Invalid approval ID" }
        val next = current.filterNot { it.approvalId == approvalId } +
            PeeLinkRecoveryActionAuditEntry(
                taskId = taskId,
                action = PeeLinkRecoveryAction.APPROVE_ONE_TIME_RERUN,
                approvalId = approvalId,
                recordedAt = now
            )
        return next.sortedByDescending { it.recordedAt }
            .distinctBy { it.approvalId }
            .take(MAX_ENTRIES)
    }
}

/**
 * Device-local audit of successful owner-issued recovery approvals.
 * No credentials, source code, Result payloads, or workspace paths are stored.
 */
class PeeLinkRecoveryActionAuditStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun read(): List<PeeLinkRecoveryActionAuditEntry> {
        val raw = preferences.getString(KEY_ENTRIES, "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                try {
                    val taskId = item.getString("task_id")
                    val approvalId = item.getString("approval_id")
                    require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}")))
                    require(approvalId.matches(Regex("[A-Fa-f0-9-]{36}")))
                    PeeLinkRecoveryActionAuditEntry(
                        taskId = taskId,
                        action = PeeLinkRecoveryAction.valueOf(item.getString("action")),
                        approvalId = approvalId,
                        recordedAt = Instant.parse(item.getString("recorded_at"))
                    )
                } catch (_: Exception) {
                    null
                }
            }.sortedByDescending { it.recordedAt }
                .distinctBy { it.approvalId }
                .take(PeeLinkRecoveryActionAuditLedger.MAX_ENTRIES)
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun recordApproval(
        taskId: String,
        approvalId: String,
        now: Instant = Instant.now()
    ): List<PeeLinkRecoveryActionAuditEntry> {
        val updated = PeeLinkRecoveryActionAuditLedger.recordApproval(read(), taskId, approvalId, now)
        val json = JSONArray().apply {
            updated.forEach { entry ->
                put(
                    JSONObject()
                        .put("task_id", entry.taskId)
                        .put("action", entry.action.name)
                        .put("approval_id", entry.approvalId)
                        .put("recorded_at", entry.recordedAt.toString())
                )
            }
        }
        check(preferences.edit().putString(KEY_ENTRIES, json.toString()).commit()) {
            "Could not persist PEE Link recovery action audit"
        }
        return updated
    }

    companion object {
        const val PREFERENCES_NAME = "pee_link_recovery_action_audit"
        private const val KEY_ENTRIES = "entries"
    }
}

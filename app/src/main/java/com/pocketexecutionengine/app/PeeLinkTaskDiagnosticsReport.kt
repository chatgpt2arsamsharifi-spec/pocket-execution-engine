package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant

/**
 * Builds a shareable, metadata-only support report.
 *
 * Task source, input contents, Result payloads, local paths, activity detail
 * strings, credentials, and artifact bytes are intentionally excluded.
 */
object PeeLinkTaskDiagnosticsReport {
    const val MAX_ACTIVITY_EVENTS = 50

    fun build(
        graph: PeeLinkTaskGraphSnapshot?,
        activity: List<PeeLinkQueueActivity>,
        generatedAt: Instant
    ): JSONObject {
        val states = PeeLinkGraphState.entries.associateWith { state ->
            graph?.nodes?.count { it.state == state } ?: 0
        }
        val nodes = JSONArray().apply {
            graph?.nodes?.forEach { node ->
                put(
                    JSONObject()
                        .put("task_id", node.taskId)
                        .put("operation_type", node.operationType)
                        .put("state", node.state.wireValue)
                        .put("priority", node.priority)
                        .put("effective_priority", node.effectivePriority)
                        .put("not_before", node.notBefore?.toString() ?: JSONObject.NULL)
                        .put("dependencies", JSONArray(node.dependencies))
                )
            }
        }
        val recentActivity = JSONArray().apply {
            activity.sortedByDescending { it.updatedAt }
                .take(MAX_ACTIVITY_EVENTS)
                .forEach { event ->
                    put(
                        JSONObject()
                            .put("event_id", event.eventId)
                            .put("task_id", event.taskId)
                            .put("status", event.status)
                            .put("updated_at", event.updatedAt.toString())
                    )
                }
        }
        val stalled = PeeLinkTaskHealthInspector.findPotentiallyStalled(activity, generatedAt)
        val stalledArray = JSONArray().apply {
            stalled.take(MAX_ACTIVITY_EVENTS).forEach { candidate ->
                put(
                    JSONObject()
                        .put("task_id", candidate.taskId)
                        .put("last_known_status", candidate.lastKnownStatus)
                        .put("last_updated_at", candidate.lastUpdatedAt.toString())
                        .put("age_seconds", candidate.ageSeconds)
                )
            }
        }
        val graphAgeSeconds = graph?.let {
            Duration.between(it.capturedAt, generatedAt).seconds.coerceAtLeast(0)
        }

        return JSONObject()
            .put("report_version", "1.0")
            .put("generated_at", generatedAt.toString())
            .put("privacy", JSONObject()
                .put("mode", "operational_metadata_only")
                .put("task_source_included", false)
                .put("input_contents_included", false)
                .put("result_payloads_included", false)
                .put("activity_detail_included", false)
                .put("credentials_included", false)
                .put("local_paths_included", false)
            )
            .put("graph", JSONObject()
                .put("available", graph != null)
                .put("captured_at", graph?.capturedAt?.toString() ?: JSONObject.NULL)
                .put("age_seconds", graphAgeSeconds ?: JSONObject.NULL)
                .put("stale", graphAgeSeconds?.let { it > 30 * 60 } ?: JSONObject.NULL)
                .put("total_task_count", graph?.totalTaskCount ?: 0)
                .put("omitted_task_count", graph?.omittedTaskCount ?: 0)
                .put("visible_node_count", graph?.nodes?.size ?: 0)
                .put("state_counts", JSONObject().apply {
                    states.forEach { (state, count) -> put(state.wireValue, count) }
                })
                .put("nodes", nodes)
            )
            .put("activity", JSONObject()
                .put("stored_event_count", activity.size)
                .put("included_event_count", recentActivity.length())
                .put("events", recentActivity)
            )
            .put("potentially_stalled", stalledArray)
    }
}

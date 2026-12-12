package com.pocketexecutionengine.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PeeLinkTaskDiagnosticsReportTest {
    private val now = Instant.parse("2026-12-12T12:00:00Z")

    private fun graph() = PeeLinkTaskGraphSnapshot(
        capturedAt = now.minusSeconds(3600),
        totalTaskCount = 3,
        omittedTaskCount = 1,
        nodes = listOf(
            PeeLinkTaskGraphNode("task-ready-0001", "run_python", 50, 50, null, emptyList(), PeeLinkGraphState.READY),
            PeeLinkTaskGraphNode("task-cycle-0001", "workspace", 20, 20, null, listOf("task-cycle-0002"), PeeLinkGraphState.CYCLIC)
        )
    )

    private fun event(id: String, status: String, ageSeconds: Long, detail: String) =
        PeeLinkQueueActivity(
            eventId = "event-$id",
            taskId = id,
            status = status,
            updatedAt = now.minusSeconds(ageSeconds),
            detail = detail
        )

    @Test
    fun reportContainsBoundedOperationalMetadataAndPrivacyDeclaration() {
        val events = listOf(
            event("task-running-0001", "running", 900, "secret-like-detail-must-not-appear"),
            event("task-done-00001", "completed", 1800, "private output must not appear")
        )
        val report = PeeLinkTaskDiagnosticsReport.build(graph(), events, now)
        val json = report.toString()

        assertEquals("1.0", report.getString("report_version"))
        assertEquals(2, report.getJSONObject("graph").getInt("visible_node_count"))
        assertEquals(1, report.getJSONObject("graph").getInt("omitted_task_count"))
        assertEquals(1, report.getJSONObject("graph").getJSONObject("state_counts").getInt("ready"))
        assertEquals(1, report.getJSONArray("potentially_stalled").length())
        assertFalse(json.contains("secret-like-detail"))
        assertFalse(json.contains("private output"))
        assertFalse(report.getJSONObject("privacy").getBoolean("task_source_included"))
        assertFalse(report.getJSONObject("privacy").getBoolean("credentials_included"))
    }

    @Test
    fun missingGraphIsRepresentedWithoutThrowing() {
        val report = PeeLinkTaskDiagnosticsReport.build(null, emptyList(), now)
        assertFalse(report.getJSONObject("graph").getBoolean("available"))
        assertEquals(0, report.getJSONObject("graph").getInt("visible_node_count"))
        assertEquals(JSONObject.NULL, report.getJSONObject("graph").get("captured_at"))
        assertTrue(report.getJSONArray("potentially_stalled").length() == 0)
    }

    @Test
    fun activityIsSortedAndCappedWithoutIncludingDetail() {
        val events = (0 until 70).map { index ->
            event("task-event-%04d".format(index), "queued", index.toLong(), "do-not-export-$index")
        }
        val report = PeeLinkTaskDiagnosticsReport.build(graph(), events, now)
        val activity = report.getJSONObject("activity")

        assertEquals(70, activity.getInt("stored_event_count"))
        assertEquals(PeeLinkTaskDiagnosticsReport.MAX_ACTIVITY_EVENTS, activity.getInt("included_event_count"))
        assertEquals("task-event-0000", activity.getJSONArray("events")
            .getJSONObject(0).getString("task_id"))
        assertFalse(report.toString().contains("do-not-export"))
    }
}

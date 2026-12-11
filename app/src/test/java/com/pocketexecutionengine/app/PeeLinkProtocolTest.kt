package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PeeLinkProtocolTest {
    private fun taskJson(): JSONObject = JSONObject()
        .put("protocol_version", "1.0")
        .put("task_id", "task-00000001")
        .put("idempotency_key", "idem-00000001")
        .put("created_at", "2026-12-10T10:00:00Z")
        .put("expires_at", "2026-12-10T11:00:00Z")
        .put("operation_type", "execute_python")
        .put("project_reference", JSONObject().put("workspace", "default"))
        .put("input_manifest", JSONObject().put("script", "main.py"))
        .put("execution_steps", JSONArray().put(JSONObject().put("kind", "run_python")))
        .put("requested_tests", JSONArray())
        .put("output_requirements", JSONObject().put("stdout", true))
        .put("permission_manifest", JSONObject().put("workspace_write", false))
        .put("retry_policy", JSONObject().put("max_attempts", 1))

    @Test
    fun taskRoundTripsWithoutLosingManifestFields() {
        val parsed = PeeLinkTask.fromJson(taskJson())
        val encoded = parsed.toJson()
        assertEquals("task-00000001", encoded.getString("task_id"))
        assertEquals("execute_python", encoded.getString("operation_type"))
        assertEquals("main.py", encoded.getJSONObject("input_manifest").getString("script"))
        assertEquals(1, encoded.getJSONArray("execution_steps").length())
    }


    @Test
    fun schedulingFieldsRoundTripWithSafeDefaults() {
        val parsed = PeeLinkTask.fromJson(taskJson())
        assertEquals(50, parsed.priority)
        assertTrue(parsed.notBefore == null)
        assertEquals(0, parsed.dependsOn.length())

        val scheduledJson = taskJson()
            .put("priority", 90)
            .put("not_before", "2026-12-10T10:30:00Z")
            .put("depends_on", JSONArray().put("task-00000002"))
        val scheduled = PeeLinkTask.fromJson(scheduledJson)
        assertEquals(90, scheduled.priority)
        assertEquals(Instant.parse("2026-12-10T10:30:00Z"), scheduled.notBefore)
        assertEquals("task-00000002", scheduled.dependsOn.getString(0))
        assertEquals(90, scheduled.toJson().getInt("priority"))
    }

    @Test
    fun rejectsInvalidPriorityAndDependencyGraphEntries() {
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkTask.fromJson(taskJson().put("priority", 101))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkTask.fromJson(taskJson().put("depends_on", JSONArray().put("task-00000001")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkTask.fromJson(taskJson().put(
                "depends_on",
                JSONArray().put("task-00000002").put("task-00000002")
            ))
        }
    }


    @Test
    fun rejectsNotBeforeOutsideTaskValidityWindow() {
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkTask.fromJson(taskJson().put("not_before", "2026-12-10T09:00:00Z"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkTask.fromJson(taskJson().put("not_before", "2026-12-10T11:00:00Z"))
        }
    }

    @Test
    fun rejectsUnknownProtocolVersion() {
        val json = taskJson().put("protocol_version", "2.0")
        assertThrows(IllegalArgumentException::class.java) { PeeLinkTask.fromJson(json) }
    }

    @Test
    fun rejectsExpiredOrReversedTaskWindow() {
        val json = taskJson().put("expires_at", "2026-12-10T09:59:59Z")
        assertThrows(IllegalArgumentException::class.java) { PeeLinkTask.fromJson(json) }
    }

    @Test
    fun rejectsMalformedTaskIdentifiersAndOperationNames() {
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkTask.fromJson(taskJson().put("task_id", "bad"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkTask.fromJson(taskJson().put("operation_type", "run shell"))
        }
    }

    @Test
    fun resultRoundTripsStatusAndNullableFields() {
        val result = PeeLinkResult(
            taskId = "task-00000001",
            status = PeeLinkStatus.COMPLETED,
            startedAt = Instant.parse("2026-12-10T10:01:00Z"),
            completedAt = Instant.parse("2026-12-10T10:01:02Z"),
            executionDurationMs = 2_000,
            exitCode = 0,
            structuredLogs = JSONArray().put(JSONObject().put("level", "info")),
            errors = JSONArray(),
            testResults = JSONArray(),
            changedFiles = JSONArray(),
            artifactManifest = JSONArray(),
            retryable = false
        )
        val decoded = PeeLinkResult.fromJson(result.toJson())
        assertEquals(PeeLinkStatus.COMPLETED, decoded.status)
        assertEquals(2_000L, decoded.executionDurationMs)
        assertFalse(decoded.retryable)
        assertTrue(decoded.errors.length() == 0)
    }

    @Test
    fun completedResultRequiresCompletionTimestamp() {
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkResult(
                taskId = "task-00000001",
                status = PeeLinkStatus.COMPLETED,
                startedAt = null,
                completedAt = null,
                executionDurationMs = null,
                exitCode = 0,
                structuredLogs = JSONArray(),
                errors = JSONArray(),
                testResults = JSONArray(),
                changedFiles = JSONArray(),
                artifactManifest = JSONArray(),
                retryable = false
            )
        }
    }
}

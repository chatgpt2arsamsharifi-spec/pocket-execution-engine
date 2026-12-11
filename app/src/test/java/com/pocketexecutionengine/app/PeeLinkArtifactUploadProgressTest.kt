package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PeeLinkArtifactUploadProgressTest {
    private fun initialResult() = PeeLinkResult(
        taskId = "task-00000001",
        status = PeeLinkStatus.COMPLETED,
        startedAt = Instant.parse("2026-01-01T00:00:00Z"),
        completedAt = Instant.parse("2026-01-01T00:00:01Z"),
        executionDurationMs = 1,
        exitCode = 0,
        structuredLogs = JSONArray(),
        errors = JSONArray(),
        testResults = JSONArray(),
        changedFiles = JSONArray(),
        artifactManifest = JSONArray(),
        retryable = false
    )

    @Test
    fun persistsEachArtifactCheckpointImmediately() {
        val persisted = mutableListOf<PeeLinkResult>()
        val progress = PeeLinkArtifactUploadProgress(initialResult()) { persisted += it }

        progress.recordArtifact(JSONObject().put("path", "out/a.txt").put("sha256", "aaa"))
        progress.recordArtifact(JSONObject().put("path", "out/b.txt").put("sha256", "bbb"))

        assertEquals(2, persisted.size)
        assertEquals(1, persisted[0].artifactManifest.length())
        assertEquals("out/a.txt", persisted[0].artifactManifest.getJSONObject(0).getString("path"))
        assertEquals(2, progress.result().artifactManifest.length())
    }

    @Test
    fun previousCheckpointSurvivesIfLaterTransferFailsBeforeRecording() {
        val persisted = mutableListOf<PeeLinkResult>()
        val progress = PeeLinkArtifactUploadProgress(initialResult()) { persisted += it }

        progress.recordArtifact(JSONObject().put("path", "out/a.txt").put("sha256", "aaa"))
        // A later network transfer can throw before another checkpoint is recorded.

        assertEquals(1, persisted.last().artifactManifest.length())
        assertTrue(persisted.last().artifactManifest.getJSONObject(0).getString("path") == "out/a.txt")
    }

    @Test
    fun replacesExistingManifestEntryForTheSamePath() {
        val progress = PeeLinkArtifactUploadProgress(initialResult()) { }
        progress.recordArtifact(
            JSONObject().put("path", "out/a.bin").put("sha256", "old").put("size_bytes", 100)
        )
        progress.recordArtifact(
            JSONObject().put("path", "out/a.bin").put("sha256", "new").put("size_bytes", 250)
        )

        val manifest = progress.result().artifactManifest
        assertEquals(1, manifest.length())
        assertEquals("new", manifest.getJSONObject(0).getString("sha256"))
        assertEquals(250, progress.uploadedBytes())
    }

    @Test
    fun uploadedByteCountIncludesArtifactsFromEarlierAttempts() {
        val progress = PeeLinkArtifactUploadProgress(initialResult()) { }
        progress.recordArtifact(
            JSONObject().put("path", "out/already-uploaded.bin")
                .put("sha256", "aaa")
                .put("size_bytes", 400_000)
        )

        assertEquals(400_000, progress.uploadedBytes())
    }

    @Test
    fun recordsPolicyErrorsWithoutDiscardingUploadedArtifacts() {
        val persisted = mutableListOf<PeeLinkResult>()
        val progress = PeeLinkArtifactUploadProgress(initialResult()) { persisted += it }

        progress.recordArtifact(JSONObject().put("path", "out/a.txt").put("sha256", "aaa"))
        progress.recordError(JSONObject().put("type", "artifact_policy_error"))

        val snapshot = progress.result()
        assertEquals(1, snapshot.artifactManifest.length())
        assertEquals(1, snapshot.errors.length())
    }
}

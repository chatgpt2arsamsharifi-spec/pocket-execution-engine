package com.pocketexecutionengine.app

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.time.Instant

class PeeLinkResultReaderTest {
    private class FakeTransport(
        private val handler: (String, String, String?) -> GitHubHttpResponse
    ) : GitHubHttpTransport {
        val calls = mutableListOf<Triple<String, String, String?>>()
        override fun execute(method: String, path: String, body: String?): GitHubHttpResponse {
            calls += Triple(method, path, body)
            return handler(method, path, body)
        }
    }

    private val result = PeeLinkResult(
        taskId = "task-00000001",
        status = PeeLinkStatus.COMPLETED,
        startedAt = Instant.parse("2026-12-11T10:00:00Z"),
        completedAt = Instant.parse("2026-12-11T10:00:02Z"),
        executionDurationMs = 2000,
        exitCode = 0,
        structuredLogs = org.json.JSONArray(),
        errors = org.json.JSONArray(),
        testResults = org.json.JSONArray(),
        changedFiles = org.json.JSONArray(),
        artifactManifest = org.json.JSONArray(),
        retryable = false
    )

    private fun contentResponse(bytes: ByteArray) = GitHubHttpResponse(
        200,
        JSONObject().put("encoding", "base64")
            .put("content", Base64Wire.encode(bytes)).toString()
    )

    private fun resultResponse(value: PeeLinkResult = result) =
        contentResponse(value.toJson().toString().toByteArray(Charsets.UTF_8))

    private fun reader(transport: FakeTransport) = PeeLinkResultReader(
        "owner/project", "feature/pee-link", { "token" }, transport
    )

    private fun manifest(bytes: ByteArray, path: String = "reports/result.bin"): JSONObject {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        return JSONObject()
            .put("path", path)
            .put("repository_path", "bridge/v1/artifacts/task-00000001/$path")
            .put("size_bytes", bytes.size)
            .put("sha256", hash)
    }

    @Test
    fun returnsNullWhenResultHasNotBeenPublished() {
        val transport = FakeTransport { _, _, _ -> GitHubHttpResponse(404, "not found") }
        assertNull(reader(transport).readResult("task-00000001"))
        assertTrue(transport.calls.single().second.contains("bridge/v1/results/task-00000001.json?ref=feature%2Fpee-link"))
    }

    @Test
    fun readsCompletedResultAndValidatesTaskIdentity() {
        val transport = FakeTransport { _, _, _ -> resultResponse() }
        val actual = reader(transport).readResult("task-00000001")
        assertEquals(PeeLinkStatus.COMPLETED, actual?.status)
        assertEquals(0, actual?.exitCode)
    }

    @Test
    fun acceptsRunningResultAsAnIntermediateHandoffState() {
        val running = result.copy(
            status = PeeLinkStatus.RUNNING,
            completedAt = null,
            executionDurationMs = null,
            exitCode = null,
            retryable = true
        )
        val transport = FakeTransport { _, _, _ -> resultResponse(running) }
        assertEquals(PeeLinkStatus.RUNNING, reader(transport).readResult("task-00000001")?.status)
    }

    @Test
    fun rejectsResultWithMismatchedTaskId() {
        val other = result.copy(taskId = "task-00000002")
        val transport = FakeTransport { _, _, _ -> resultResponse(other) }
        assertThrows(IllegalArgumentException::class.java) {
            reader(transport).readResult("task-00000001")
        }
    }

    @Test
    fun rejectsUnknownProtocolVersionAndMalformedResult() {
        val bytes = result.toJson().put("protocol_version", "9.0")
            .toString().toByteArray(Charsets.UTF_8)
        val transport = FakeTransport { _, _, _ -> contentResponse(bytes) }
        assertThrows(IllegalArgumentException::class.java) {
            reader(transport).readResult("task-00000001")
        }
    }

    @Test
    fun downloadsArtifactAndVerifiesHashAndSize() {
        val bytes = byteArrayOf(0, 1, 2, 127, -1)
        val transport = FakeTransport { method, path, _ ->
            assertEquals("GET", method)
            assertTrue(path.contains("bridge/v1/artifacts/task-00000001/reports/result.bin"))
            contentResponse(bytes)
        }
        assertArrayEquals(bytes, reader(transport).downloadArtifact("task-00000001", manifest(bytes)))
    }

    @Test
    fun rejectsArtifactHashMismatch() {
        val bytes = byteArrayOf(1, 2, 3)
        val badManifest = manifest(bytes).put("sha256", "0".repeat(64))
        val transport = FakeTransport { _, _, _ -> contentResponse(bytes) }
        assertThrows(IllegalArgumentException::class.java) {
            reader(transport).downloadArtifact("task-00000001", badManifest)
        }
    }

    @Test
    fun rejectsArtifactSizeMismatch() {
        val bytes = byteArrayOf(1, 2, 3)
        val badManifest = manifest(bytes).put("size_bytes", 2)
        val transport = FakeTransport { _, _, _ -> contentResponse(bytes) }
        assertThrows(IllegalArgumentException::class.java) {
            reader(transport).downloadArtifact("task-00000001", badManifest)
        }
    }

    @Test
    fun rejectsTraversalAndWrongTaskScopedRepositoryPathBeforeNetwork() {
        val transport = FakeTransport { _, _, _ -> GitHubHttpResponse(500, "must not be called") }
        val unsafe = manifest(byteArrayOf(1), "../private.txt")
        assertThrows(IllegalArgumentException::class.java) {
            reader(transport).downloadArtifact("task-00000001", unsafe)
        }
        val wrongScope = manifest(byteArrayOf(1)).put(
            "repository_path",
            "bridge/v1/artifacts/task-another/output.bin"
        )
        assertThrows(IllegalArgumentException::class.java) {
            reader(transport).downloadArtifact("task-00000001", wrongScope)
        }
        assertTrue(transport.calls.isEmpty())
    }

    @Test
    fun enforcesArtifactSizeLimitBeforeNetwork() {
        val tooLarge = manifest(byteArrayOf(1)).put(
            "size_bytes",
            PeeLinkResultReader.MAX_ARTIFACT_BYTES + 1
        )
        val transport = FakeTransport { _, _, _ -> GitHubHttpResponse(500, "must not be called") }
        assertThrows(IllegalArgumentException::class.java) {
            reader(transport).downloadArtifact("task-00000001", tooLarge)
        }
        assertTrue(transport.calls.isEmpty())
    }
}

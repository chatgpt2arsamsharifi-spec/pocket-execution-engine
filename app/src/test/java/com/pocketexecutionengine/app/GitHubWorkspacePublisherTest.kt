package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitHubWorkspacePublisherTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private class FakeTransport : GitHubHttpTransport {
        val calls = mutableListOf<Triple<String, String, String?>>()
        override fun execute(method: String, path: String, body: String?): GitHubHttpResponse {
            calls += Triple(method, path, body)
            val response = when {
                method == "GET" && path.contains("/git/ref/heads/") ->
                    """{"object":{"sha":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}}"""
                method == "GET" && path.contains("/git/commits/") ->
                    """{"tree":{"sha":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"}}"""
                method == "POST" && path.endsWith("/git/blobs") ->
                    """{"sha":"cccccccccccccccccccccccccccccccccccccccc"}"""
                method == "POST" && path.endsWith("/git/trees") ->
                    """{"sha":"dddddddddddddddddddddddddddddddddddddddd"}"""
                method == "POST" && path.endsWith("/git/commits") ->
                    """{"sha":"eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"}"""
                method == "PATCH" && path.contains("/git/refs/heads/") -> "{}"
                else -> throw AssertionError("Unexpected request: $method $path")
            }
            return GitHubHttpResponse(200, response)
        }
    }

    @Test
    fun publishesEligibleFilesOnTopOfExistingBranchWithoutForcePush() {
        val root = temporaryFolder.newFolder("workspace")
        root.resolve("main.py").writeText("print('hello')")
        root.resolve("src").mkdirs()
        root.resolve("src/Main.kt").writeText("fun main() = Unit")
        root.resolve(".env").writeText("TOKEN=do-not-upload")
        root.resolve("credentials.json").writeText("{}")
        root.resolve("release.jks").writeText("not-a-real-keystore")
        root.resolve("build").mkdirs()
        root.resolve("build/output.bin").writeText("cache")

        val transport = FakeTransport()
        val result = GitHubWorkspacePublisher({ "token" }, transport)
            .publish(root, "owner/project", "feature/mobile")

        assertEquals("eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee", result.commitSha)
        assertEquals(2, result.fileCount)
        assertEquals(root.resolve("main.py").length() + root.resolve("src/Main.kt").length(), result.totalBytes)

        val blobCalls = transport.calls.filter { it.second.endsWith("/git/blobs") }
        assertEquals(2, blobCalls.size)
        val firstBlob = JSONObject(blobCalls.first().third!!)
        assertEquals(
            "print('hello')",
            String(java.util.Base64.getDecoder().decode(firstBlob.getString("content")), Charsets.UTF_8)
        )
        val treeCall = transport.calls.first { it.second.endsWith("/git/trees") }
        val treePayload = JSONObject(treeCall.third!!)
        assertEquals("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", treePayload.getString("base_tree"))
        val entries = treePayload.getJSONArray("tree")
        val paths = (0 until entries.length()).map { entries.getJSONObject(it).getString("path") }.toSet()
        assertEquals(setOf("main.py", "src/Main.kt"), paths)

        val update = transport.calls.last()
        assertEquals("PATCH", update.first)
        assertFalse(JSONObject(update.third!!).getBoolean("force"))
    }

    @Test
    fun rejectsInvalidRepositoryBeforeAnyNetworkCall() {
        val root = temporaryFolder.newFolder("workspace")
        root.resolve("main.py").writeText("pass")
        val transport = FakeTransport()
        try {
            GitHubWorkspacePublisher({ "token" }, transport)
                .publish(root, "../owner/project", "main")
            throw AssertionError("Expected invalid repository to be rejected")
        } catch (_: IllegalArgumentException) {
            assertTrue(transport.calls.isEmpty())
        }
    }

    @Test
    fun enforcesPerFileSizeLimitBeforeNetworkCall() {
        val root = temporaryFolder.newFolder("workspace")
        root.resolve("main.py").writeText("print('too large')")
        val transport = FakeTransport()
        try {
            GitHubWorkspacePublisher(
                tokenProvider = { "token" },
                transport = transport,
                maxFileBytes = 4
            ).publish(root, "owner/project", "main")
            throw AssertionError("Expected file size limit to be enforced")
        } catch (_: IllegalArgumentException) {
            assertTrue(transport.calls.isEmpty())
        }
    }
}

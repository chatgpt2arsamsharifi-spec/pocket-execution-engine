package com.pocketexecutionengine.app

import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest

/** Read-only PEE Link handoff client for Results and task-scoped artifacts. */
class PeeLinkResultReader(
    private val repository: String,
    private val branch: String,
    private val tokenProvider: () -> String,
    private val transport: GitHubHttpTransport = UrlConnectionGitHubTransport(tokenProvider)
) {
    init {
        require(repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) {
            "Repository must use owner/name format"
        }
        require(branch.isNotBlank() && !branch.startsWith("-")) { "Invalid result branch" }
    }

    /** Returns null while no Result exists; RUNNING is a valid intermediate state. */
    fun readResult(taskId: String): PeeLinkResult? {
        validateTaskId(taskId)
        val file = readFile("bridge/v1/results/$taskId.json") ?: return null
        val result = PeeLinkResult.fromJson(JSONObject(decodeContent(file, MAX_RESULT_BYTES)))
        require(result.taskId == taskId) { "Result Task ID does not match its repository path" }
        return result
    }

    /** Downloads an allowlisted artifact and verifies its task scope, byte count, and SHA-256. */
    fun downloadArtifact(taskId: String, manifestEntry: JSONObject): ByteArray {
        validateTaskId(taskId)
        val relativePath = manifestEntry.getString("path")
        validateRelativePath(relativePath)
        val expectedRepositoryPath = "bridge/v1/artifacts/$taskId/$relativePath"
        require(manifestEntry.getString("repository_path") == expectedRepositoryPath) {
            "Artifact repository path does not match its Task and relative path"
        }
        val expectedSize = manifestEntry.getLong("size_bytes")
        require(expectedSize in 1..MAX_ARTIFACT_BYTES.toLong()) {
            "Artifact size is outside the permitted range"
        }
        val expectedHash = manifestEntry.getString("sha256")
        require(expectedHash.matches(Regex("[a-fA-F0-9]{64}"))) {
            "Artifact SHA-256 is malformed"
        }
        val file = readFile(expectedRepositoryPath)
            ?: throw IllegalStateException("Artifact file is missing from GitHub")
        val encoded = file.getString("content")
        require(encoded.length <= MAX_ARTIFACT_BYTES * 2 + 16) { "Artifact exceeds its encoded size limit" }
        val bytes = Base64Wire.decode(encoded)
        require(bytes.size.toLong() == expectedSize) { "Artifact size verification failed" }
        val actualHash = sha256(bytes)
        require(actualHash.equals(expectedHash, ignoreCase = true)) {
            "Artifact SHA-256 verification failed"
        }
        return bytes
    }

    private fun readFile(path: String): JSONObject? {
        val response = transport.execute(
            "GET",
            "/repos/$repository/contents/$path?ref=${encode(branch)}",
            null
        )
        if (response.statusCode == 404) return null
        if (response.statusCode !in 200..299) {
            throw GitHubApiException(response.statusCode, response.body)
        }
        val file = JSONObject(response.body)
        require(file.optString("encoding") == "base64") {
            "GitHub returned an unsupported file encoding"
        }
        return file
    }

    private fun decodeContent(file: JSONObject, maxBytes: Int): String {
        val encoded = file.getString("content")
        require(encoded.length <= maxBytes * 2 + 16) { "PEE Link file exceeds its size limit" }
        val decoded = Base64Wire.decode(encoded)
        require(decoded.size <= maxBytes) { "PEE Link file exceeds its size limit" }
        return decoded.toString(Charsets.UTF_8)
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private fun validateTaskId(taskId: String) {
        require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) { "Invalid Task ID" }
    }

    private fun validateRelativePath(path: String) {
        require(path.isNotBlank() && path.length <= 240) { "Invalid artifact path" }
        require(!path.startsWith("/") && !path.contains('\\')) {
            "Artifact path must be relative"
        }
        require(path.split('/').all {
            it.isNotBlank() && it != "." && it != ".." &&
                it.matches(Regex("[A-Za-z0-9._-]{1,100}"))
        }) { "Artifact path contains an unsupported segment" }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_RESULT_BYTES = 1024 * 1024
        const val MAX_ARTIFACT_BYTES = 512 * 1024
    }
}

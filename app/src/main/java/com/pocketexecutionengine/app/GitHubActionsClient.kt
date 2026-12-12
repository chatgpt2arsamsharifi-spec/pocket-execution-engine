package com.pocketexecutionengine.app

import org.json.JSONObject
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID

enum class BuildOperation(val wireValue: String) {
    BUILD_APK("build_apk"),
    RUN_TESTS("run_tests"),
    BUILD_AND_TEST("build_and_test")
}

data class WorkflowDispatchReceipt(
    val acceptedAt: Instant,
    val repository: String,
    val branch: String,
    val operation: BuildOperation,
    val requestId: String
)

data class GitHubWorkflowRun(
    val id: Long,
    val name: String,
    val displayTitle: String,
    val status: String,
    val conclusion: String?,
    val headBranch: String,
    val headSha: String,
    val htmlUrl: String,
    val createdAt: Instant,
    val event: String
)

data class GitHubWorkflowStep(
    val name: String,
    val status: String,
    val conclusion: String?
)

data class GitHubWorkflowJob(
    val id: Long,
    val name: String,
    val status: String,
    val conclusion: String?,
    val steps: List<GitHubWorkflowStep>
)

data class GitHubArtifact(
    val id: Long,
    val name: String,
    val sizeInBytes: Long,
    val expired: Boolean,
    val archiveDownloadUrl: String
)

data class GitHubRepository(
    val fullName: String,
    val isPrivate: Boolean,
    val defaultBranch: String
)

data class GitHubBranch(
    val name: String,
    val commitSha: String
)

data class GitHubHttpResponse(
    val statusCode: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap()
)

fun interface GitHubHttpTransport {
    fun execute(method: String, path: String, body: String?): GitHubHttpResponse
}

/**
 * Narrow GitHub Actions client. It intentionally exposes only the fixed build
 * operations supported by the repository workflow, never arbitrary shell input.
 */
class GitHubActionsClient(
    private val tokenProvider: () -> String,
    private val transport: GitHubHttpTransport = UrlConnectionGitHubTransport(tokenProvider)
) {
    private companion object {
        const val PAGE_SIZE = 100
        const val MAX_DISCOVERY_PAGES = 20
    }

    fun listAccessibleRepositories(): List<GitHubRepository> {
        val result = mutableListOf<GitHubRepository>()
        for (page in 1..MAX_DISCOVERY_PAGES) {
            val path = "/user/repos?visibility=all&affiliation=owner%2Ccollaborator%2Corganization_member&sort=updated&per_page=$PAGE_SIZE&page=$page"
            val response = transport.execute("GET", path, null)
            requireSuccess(response)
            val repositories = JSONArray(response.body)
            for (index in 0 until repositories.length()) {
                val item = repositories.optJSONObject(index) ?: continue
                val fullName = item.optString("full_name")
                val defaultBranch = item.optString("default_branch")
                if (fullName.isBlank() || fullName == "null" ||
                    defaultBranch.isBlank() || defaultBranch == "null"
                ) continue
                result += GitHubRepository(
                    fullName = fullName,
                    isPrivate = item.optBoolean("private"),
                    defaultBranch = defaultBranch
                )
            }
            if (repositories.length() < PAGE_SIZE) return result
        }
        throw IllegalStateException("Repository discovery reached the safety limit of ${MAX_DISCOVERY_PAGES * PAGE_SIZE} entries")
    }

    fun listBranches(repository: String): List<GitHubBranch> {
        validateRepository(repository)
        val result = mutableListOf<GitHubBranch>()
        for (page in 1..MAX_DISCOVERY_PAGES) {
            val response = transport.execute(
                "GET",
                "/repos/$repository/branches?per_page=$PAGE_SIZE&page=$page",
                null
            )
            requireSuccess(response)
            val branches = JSONArray(response.body)
            for (index in 0 until branches.length()) {
                val item = branches.optJSONObject(index) ?: continue
                val name = item.optString("name")
                val sha = item.optJSONObject("commit")?.optString("sha").orEmpty()
                if (name.isBlank() || name == "null" || sha.isBlank() || sha == "null") continue
                result += GitHubBranch(name, sha)
            }
            if (branches.length() < PAGE_SIZE) return result
        }
        throw IllegalStateException("Branch discovery reached the safety limit of ${MAX_DISCOVERY_PAGES * PAGE_SIZE} entries")
    }

    fun dispatchBuild(
        repository: String,
        branch: String,
        operation: BuildOperation,
        workflowFile: String = "android-ci.yml"
    ): WorkflowDispatchReceipt {
        validateRepository(repository)
        require(branch.isNotBlank() && !branch.startsWith("-")) { "Invalid branch name" }
        require(workflowFile.matches(Regex("[A-Za-z0-9._-]+\\.ya?ml"))) { "Invalid workflow file" }

        val payload = JSONObject()
            .put("ref", branch)
            .put("inputs", JSONObject().put("operation", operation.wireValue).put("request_id", UUID.randomUUID().toString()))
            .toString()
        val path = "/repos/${repository}/actions/workflows/${urlEncode(workflowFile)}/dispatches"
        val requestId = JSONObject(payload).getJSONObject("inputs").getString("request_id")
        val response = transport.execute("POST", path, payload)
        if (response.statusCode != 204) {
            throw GitHubApiException(
                response.statusCode,
                response.body,
                GitHubTransportRetryPolicy.rateLimitRetryAt(response.statusCode, response.headers, response.body)
            )
        }
        return WorkflowDispatchReceipt(Instant.now(), repository, branch, operation, requestId)
    }

    /**
     * workflow_dispatch returns HTTP 204 without a run ID. This method finds
     * the run whose display title contains the unique request ID.
     */
    fun findDispatchedRun(
        receipt: WorkflowDispatchReceipt,
        workflowFile: String = "android-ci.yml"
    ): GitHubWorkflowRun? {
        val path = "/repos/${receipt.repository}/actions/workflows/${urlEncode(workflowFile)}/runs" +
            "?branch=${urlEncode(receipt.branch)}&event=workflow_dispatch&per_page=20"
        val response = transport.execute("GET", path, null)
        requireSuccess(response)
        val runs = JSONObject(response.body).optJSONArray("workflow_runs") ?: JSONArray()
        val candidates = (0 until runs.length()).mapNotNull { index ->
            val item = runs.optJSONObject(index) ?: return@mapNotNull null
            parseRun(item)
        }.filter {
            it.event == "workflow_dispatch" &&
                it.headBranch == receipt.branch &&
                it.displayTitle.contains(receipt.requestId)
        }
        return candidates.maxByOrNull { it.createdAt }
    }

    fun getRun(repository: String, runId: Long): GitHubWorkflowRun {
        validateRepository(repository)
        require(runId > 0) { "Invalid workflow run ID" }
        val response = transport.execute("GET", "/repos/$repository/actions/runs/$runId", null)
        requireSuccess(response)
        return parseRun(JSONObject(response.body))
            ?: throw IllegalStateException("GitHub returned an incomplete workflow run")
    }

    fun getRunJobs(repository: String, runId: Long): List<GitHubWorkflowJob> {
        validateRepository(repository)
        require(runId > 0) { "Invalid workflow run ID" }
        val result = mutableListOf<GitHubWorkflowJob>()
        for (page in 1..MAX_DISCOVERY_PAGES) {
            val response = transport.execute(
                "GET",
                "/repos/$repository/actions/runs/$runId/jobs?per_page=$PAGE_SIZE&page=$page",
                null
            )
            requireSuccess(response)
            val jobs = JSONObject(response.body).optJSONArray("jobs") ?: JSONArray()
            for (index in 0 until jobs.length()) {
                val item = jobs.optJSONObject(index) ?: continue
                val stepsJson = item.optJSONArray("steps") ?: JSONArray()
                val steps = (0 until stepsJson.length()).mapNotNull { stepIndex ->
                    val step = stepsJson.optJSONObject(stepIndex) ?: return@mapNotNull null
                    GitHubWorkflowStep(
                        name = step.optString("name"),
                        status = step.optString("status"),
                        conclusion = step.optString("conclusion").takeUnless { it == "null" || it.isBlank() }
                    )
                }
                result += GitHubWorkflowJob(
                    id = item.optLong("id"),
                    name = item.optString("name"),
                    status = item.optString("status"),
                    conclusion = item.optString("conclusion").takeUnless { it == "null" || it.isBlank() },
                    steps = steps
                )
            }
            if (jobs.length() < PAGE_SIZE) return result
        }
        throw IllegalStateException("Workflow job discovery reached the safety limit of ${MAX_DISCOVERY_PAGES * PAGE_SIZE} entries")
    }

    fun getRunArtifacts(repository: String, runId: Long): List<GitHubArtifact> {
        validateRepository(repository)
        require(runId > 0) { "Invalid workflow run ID" }
        val result = mutableListOf<GitHubArtifact>()
        for (page in 1..MAX_DISCOVERY_PAGES) {
            val response = transport.execute(
                "GET",
                "/repos/$repository/actions/runs/$runId/artifacts?per_page=$PAGE_SIZE&page=$page",
                null
            )
            requireSuccess(response)
            val artifacts = JSONObject(response.body).optJSONArray("artifacts") ?: JSONArray()
            for (index in 0 until artifacts.length()) {
                val item = artifacts.optJSONObject(index) ?: continue
                result += GitHubArtifact(
                    id = item.optLong("id"),
                    name = item.optString("name"),
                    sizeInBytes = item.optLong("size_in_bytes"),
                    expired = item.optBoolean("expired"),
                    archiveDownloadUrl = item.optString("archive_download_url")
                )
            }
            if (artifacts.length() < PAGE_SIZE) return result
        }
        throw IllegalStateException("Workflow artifact discovery reached the safety limit of ${MAX_DISCOVERY_PAGES * PAGE_SIZE} entries")
    }

    private fun requireSuccess(response: GitHubHttpResponse) {
        if (response.statusCode !in 200..299) {
            throw GitHubApiException(response.statusCode, response.body)
        }
    }

    private fun parseRun(item: JSONObject): GitHubWorkflowRun? {
        val id = item.optLong("id")
        val created = item.optString("created_at")
        if (id <= 0 || created.isBlank() || created == "null") return null
        return GitHubWorkflowRun(
            id = id,
            name = item.optString("name"),
            displayTitle = item.optString("display_title"),
            status = item.optString("status"),
            conclusion = item.optString("conclusion").takeUnless { it == "null" || it.isBlank() },
            headBranch = item.optString("head_branch"),
            headSha = item.optString("head_sha"),
            htmlUrl = item.optString("html_url"),
            createdAt = Instant.parse(created),
            event = item.optString("event")
        )
    }

    private fun validateRepository(repository: String) {
        val parts = repository.split('/')
        require(parts.size == 2 && parts.all { part ->
            part.isNotBlank() && part != "." && part != ".." &&
                part.matches(Regex("[A-Za-z0-9_.-]+"))
        }) {
            "Repository must use owner/name format"
        }
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
}

class GitHubApiException(
    val statusCode: Int,
    responseBody: String,
    val retryAt: Instant? = null
) : IllegalStateException("GitHub API request failed (HTTP $statusCode): ${responseBody.take(500)}")

internal class UrlConnectionGitHubTransport(
    private val tokenProvider: () -> String
) : GitHubHttpTransport {
    override fun execute(method: String, path: String, body: String?): GitHubHttpResponse {
        val token = tokenProvider().trim()
        require(token.isNotEmpty()) { "GitHub authorization is not configured" }

        var attempt = 1
        while (true) {
            try {
                val response = executeOnce(method, path, body, token)
                val decision = GitHubTransportRetryPolicy.decide(
                    method = method,
                    statusCode = response.statusCode,
                    headers = response.headers,
                    responseBody = response.body,
                    attempt = attempt
                )
                if (!decision.shouldRetry) return response
                sleepBeforeRetry(decision.delayMillis)
            } catch (error: java.io.IOException) {
                val decision = GitHubTransportRetryPolicy.decide(
                    method = method,
                    statusCode = null,
                    headers = emptyMap(),
                    responseBody = "",
                    attempt = attempt,
                    ioFailure = true
                )
                if (!decision.shouldRetry) throw error
                sleepBeforeRetry(decision.delayMillis)
            }
            attempt += 1
        }
    }

    private fun executeOnce(
        method: String,
        path: String,
        body: String?,
        token: String
    ): GitHubHttpResponse {
        val connection = (URL("https://api.github.com$path").openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val responseBody = stream?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { it.readText() }
            } ?: ""
            val headers = connection.headerFields.entries.mapNotNull { entry ->
                entry.key?.let { key ->
                    key.lowercase(java.util.Locale.ROOT) to entry.value.joinToString(",")
                }
            }.toMap()
            return GitHubHttpResponse(status, responseBody, headers)
        } finally {
            connection.disconnect()
        }
    }

    private fun sleepBeforeRetry(delayMillis: Long) {
        try {
            Thread.sleep(delayMillis)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("GitHub request retry was interrupted", interrupted)
        }
    }
}

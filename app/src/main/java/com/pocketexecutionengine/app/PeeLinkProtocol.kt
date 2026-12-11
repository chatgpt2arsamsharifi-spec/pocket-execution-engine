package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * Versioned wire contract shared by ChatGPT-facing transport adapters and the
 * local PEE engine. Parsing validates structure only; execution authorization
 * must be checked separately by the Bridge before dispatch.
 */
enum class PeeLinkStatus(val wireValue: String) {
    QUEUED("queued"),
    CLAIMED("claimed"),
    RUNNING("running"),
    COMPLETED("completed"),
    FAILED("failed"),
    CANCELLED("cancelled"),
    NEEDS_APPROVAL("needs_approval");

    companion object {
        fun fromWire(value: String): PeeLinkStatus =
            entries.firstOrNull { it.wireValue == value }
                ?: throw IllegalArgumentException("Unsupported PEE Link status")
    }
}

data class PeeLinkTask(
    val protocolVersion: String,
    val taskId: String,
    val idempotencyKey: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    val operationType: String,
    val projectReference: JSONObject,
    val inputManifest: JSONObject,
    val executionSteps: JSONArray,
    val requestedTests: JSONArray,
    val outputRequirements: JSONObject,
    val permissionManifest: JSONObject,
    val retryPolicy: JSONObject,
    val priority: Int = 50,
    val notBefore: Instant? = null,
    val dependsOn: JSONArray = JSONArray()
) {
    init {
        require(protocolVersion == CURRENT_VERSION) { "Unsupported PEE Link protocol version" }
        require(TOKEN_PATTERN.matches(taskId)) { "Invalid task_id" }
        require(TOKEN_PATTERN.matches(idempotencyKey)) { "Invalid idempotency_key" }
        require(operationType.matches(OPERATION_PATTERN)) { "Invalid operation_type" }
        require(expiresAt.isAfter(createdAt)) { "expires_at must be after created_at" }
        require(executionSteps.length() <= MAX_STEPS) { "Too many execution_steps" }
        require(requestedTests.length() <= MAX_TESTS) { "Too many requested_tests" }
        require(priority in 0..100) { "priority must be between 0 and 100" }
        require(notBefore == null || (!notBefore.isBefore(createdAt) && expiresAt.isAfter(notBefore))) {
            "not_before must be within the Task validity window"
        }
        require(dependsOn.length() <= MAX_DEPENDENCIES) { "Too many task dependencies" }
        val dependencyIds = (0 until dependsOn.length()).map { index ->
            val dependencyId = dependsOn.optString(index)
            require(TOKEN_PATTERN.matches(dependencyId)) { "Invalid dependency Task ID" }
            require(dependencyId != taskId) { "A Task cannot depend on itself" }
            dependencyId
        }
        require(dependencyIds.distinct().size == dependencyIds.size) { "Duplicate task dependency" }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("protocol_version", protocolVersion)
        .put("task_id", taskId)
        .put("idempotency_key", idempotencyKey)
        .put("created_at", createdAt.toString())
        .put("expires_at", expiresAt.toString())
        .put("operation_type", operationType)
        .put("project_reference", JSONObject(projectReference.toString()))
        .put("input_manifest", JSONObject(inputManifest.toString()))
        .put("execution_steps", JSONArray(executionSteps.toString()))
        .put("requested_tests", JSONArray(requestedTests.toString()))
        .put("output_requirements", JSONObject(outputRequirements.toString()))
        .put("permission_manifest", JSONObject(permissionManifest.toString()))
        .put("retry_policy", JSONObject(retryPolicy.toString()))
        .put("priority", priority)
        .putNullable("not_before", notBefore?.toString())
        .put("depends_on", JSONArray(dependsOn.toString()))

    companion object {
        const val CURRENT_VERSION = "1.0"
        const val MAX_STEPS = 100
        const val MAX_TESTS = 100
        const val MAX_DEPENDENCIES = 10
        private val TOKEN_PATTERN = Regex("[A-Za-z0-9._:-]{8,128}")
        private val OPERATION_PATTERN = Regex("[a-z][a-z0-9_]{1,63}")

        fun fromJson(json: JSONObject): PeeLinkTask {
            require(json.optString("protocol_version") == CURRENT_VERSION) {
                "Unsupported PEE Link protocol version"
            }
            return PeeLinkTask(
                protocolVersion = json.getString("protocol_version"),
                taskId = json.getString("task_id"),
                idempotencyKey = json.getString("idempotency_key"),
                createdAt = Instant.parse(json.getString("created_at")),
                expiresAt = Instant.parse(json.getString("expires_at")),
                operationType = json.getString("operation_type"),
                projectReference = json.getJSONObject("project_reference"),
                inputManifest = json.getJSONObject("input_manifest"),
                executionSteps = json.getJSONArray("execution_steps"),
                requestedTests = json.getJSONArray("requested_tests"),
                outputRequirements = json.getJSONObject("output_requirements"),
                permissionManifest = json.getJSONObject("permission_manifest"),
                retryPolicy = json.getJSONObject("retry_policy"),
                priority = json.optInt("priority", 50),
                notBefore = json.optString("not_before").takeUnless { it.isBlank() || it == "null" }
                    ?.let(Instant::parse),
                dependsOn = json.optJSONArray("depends_on") ?: JSONArray()
            )
        }
    }
}

data class PeeLinkResult(
    val taskId: String,
    val status: PeeLinkStatus,
    val startedAt: Instant?,
    val completedAt: Instant?,
    val executionDurationMs: Long?,
    val exitCode: Int?,
    val structuredLogs: JSONArray,
    val errors: JSONArray,
    val testResults: JSONArray,
    val changedFiles: JSONArray,
    val artifactManifest: JSONArray,
    val retryable: Boolean,
    val protocolVersion: String = PeeLinkTask.CURRENT_VERSION
) {
    init {
        require(protocolVersion == PeeLinkTask.CURRENT_VERSION) { "Unsupported PEE Link protocol version" }
        require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) { "Invalid task_id" }
        require(executionDurationMs == null || executionDurationMs >= 0) {
            "execution_duration_ms cannot be negative"
        }
        require(
            startedAt == null || completedAt == null || !completedAt.isBefore(startedAt)
        ) { "completed_at cannot be before started_at" }
        require(
            status != PeeLinkStatus.COMPLETED || completedAt != null
        ) { "Completed result requires completed_at" }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("protocol_version", protocolVersion)
        .put("task_id", taskId)
        .put("status", status.wireValue)
        .putNullable("started_at", startedAt?.toString())
        .putNullable("completed_at", completedAt?.toString())
        .putNullable("execution_duration_ms", executionDurationMs)
        .putNullable("exit_code", exitCode)
        .put("structured_logs", JSONArray(structuredLogs.toString()))
        .put("errors", JSONArray(errors.toString()))
        .put("test_results", JSONArray(testResults.toString()))
        .put("changed_files", JSONArray(changedFiles.toString()))
        .put("artifact_manifest", JSONArray(artifactManifest.toString()))
        .put("retryable", retryable)

    companion object {
        fun fromJson(json: JSONObject): PeeLinkResult {
            val started = json.optString("started_at").takeUnless { it.isBlank() || it == "null" }
            val completed = json.optString("completed_at").takeUnless { it.isBlank() || it == "null" }
            require(json.optString("protocol_version") == PeeLinkTask.CURRENT_VERSION) {
                "Unsupported PEE Link protocol version"
            }
            return PeeLinkResult(
                taskId = json.getString("task_id"),
                status = PeeLinkStatus.fromWire(json.getString("status")),
                startedAt = started?.let(Instant::parse),
                completedAt = completed?.let(Instant::parse),
                executionDurationMs = if (json.isNull("execution_duration_ms")) null
                    else json.getLong("execution_duration_ms"),
                exitCode = if (json.isNull("exit_code")) null else json.getInt("exit_code"),
                structuredLogs = json.optJSONArray("structured_logs") ?: JSONArray(),
                errors = json.optJSONArray("errors") ?: JSONArray(),
                testResults = json.optJSONArray("test_results") ?: JSONArray(),
                changedFiles = json.optJSONArray("changed_files") ?: JSONArray(),
                artifactManifest = json.optJSONArray("artifact_manifest") ?: JSONArray(),
                retryable = json.getBoolean("retryable"),
                protocolVersion = json.getString("protocol_version")
            )
        }
    }
}

private fun JSONObject.putNullable(key: String, value: Any?): JSONObject =
    put(key, value ?: JSONObject.NULL)

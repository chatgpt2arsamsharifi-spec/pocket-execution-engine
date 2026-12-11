package com.pocketexecutionengine.app

import java.time.Duration
import java.time.Instant

/**
 * Narrow execution gate for the currently supported PEE Link operation.
 * This validates authorization metadata and task freshness; it is NOT a Python
 * sandbox and cannot restrict what trusted-to-run Python can access.
 */
object PeeLinkTaskSecurityPolicy {
    const val MAX_TASK_LIFETIME_SECONDS = 7L * 24L * 60L * 60L
    const val MAX_FUTURE_CLOCK_SKEW_SECONDS = 5L * 60L
    private val ALLOWED_PERMISSION_KEYS = setOf(
        "allow_python_execution",
        "allow_artifact_upload"
    )

    fun rejectionReason(task: PeeLinkTask, now: Instant = Instant.now()): String? {
        if (task.operationType != "run_python") return "Unsupported operation type"
        if (!task.expiresAt.isAfter(now)) return "Task has expired"
        if (task.createdAt.isAfter(now.plusSeconds(MAX_FUTURE_CLOCK_SKEW_SECONDS))) {
            return "Task creation time is too far in the future"
        }
        val lifetime = Duration.between(task.createdAt, task.expiresAt).seconds
        if (lifetime !in 1..MAX_TASK_LIFETIME_SECONDS) {
            return "Task validity window exceeds the allowed lifetime"
        }
        val permissionKeys = task.permissionManifest.keys().asSequence().toSet()
        if (!ALLOWED_PERMISSION_KEYS.containsAll(permissionKeys)) {
            return "Task contains an unsupported permission flag"
        }
        if (!task.permissionManifest.optBoolean("allow_python_execution", false)) {
            return "Python execution permission was not granted by the Task"
        }
        if (task.projectReference.optString("workspace", "default") != "default") {
            return "Task targets an unsupported workspace"
        }
        if (task.requestedTests.length() != 0) return "Requested test suites are not supported"
        if (task.executionSteps.length() !in 1..MAX_STEPS) {
            return "Task must contain between 1 and $MAX_STEPS execution steps"
        }
        for (index in 0 until task.executionSteps.length()) {
            val step = task.executionSteps.optJSONObject(index)
                ?: return "Execution step $index is not an object"
            if (step.keys().asSequence().any { it !in setOf("type", "source") }) {
                return "Execution step $index contains unsupported fields"
            }
            if (step.optString("type") != "run_python") {
                return "Execution step $index has an unsupported operation"
            }
            val source = step.optString("source")
            if (source.isBlank() || source.toByteArray(Charsets.UTF_8).size > MAX_SOURCE_BYTES) {
                return "Execution step $index has empty or oversized Python source"
            }
        }
        return null
    }

    private const val MAX_STEPS = 10
    private const val MAX_SOURCE_BYTES = 128 * 1024
}

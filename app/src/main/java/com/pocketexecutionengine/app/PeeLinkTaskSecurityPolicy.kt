package com.pocketexecutionengine.app

import java.time.Duration
import java.time.Instant
import org.json.JSONArray

/**
 * Narrow execution gate for PEE Link operations.
 * This validates authorization metadata and paths; it is NOT a Python sandbox.
 */
object PeeLinkTaskSecurityPolicy {
    const val MAX_TASK_LIFETIME_SECONDS = 7L * 24L * 60L * 60L
    const val MAX_FUTURE_CLOCK_SKEW_SECONDS = 5L * 60L
    private val ALLOWED_PERMISSION_KEYS = setOf(
        "allow_python_execution",
        "allow_artifact_upload",
        "allow_workspace_read",
        "allow_workspace_write",
        "allow_input_download"
    )

    fun rejectionReason(
        task: PeeLinkTask,
        now: Instant = Instant.now(),
        deviceWorkspaceOperationsEnabled: Boolean = false,
        devicePythonExecutionEnabled: Boolean = false,
        deviceInputDownloadsEnabled: Boolean = false
    ): String? {
        if (task.operationType !in setOf("run_python", "workspace")) return "Unsupported operation type"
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
        for (key in ALLOWED_PERMISSION_KEYS) {
            val value = task.permissionManifest.opt(key)
            if (value != null && value !is Boolean) {
                return "Permission $key must be a boolean"
            }
        }
        if (task.projectReference.optString("workspace", "default") != "default") {
            return "Task targets an unsupported workspace"
        }
        if (task.requestedTests.length() != 0) return "Requested test suites are not supported"

        val inputFiles = try {
            PeeLinkInputManifest.parse(task.inputManifest)
        } catch (error: Exception) {
            return "Invalid input manifest: ${error.message ?: "unsupported structure"}"
        }
        if (inputFiles.isNotEmpty()) {
            if (!deviceInputDownloadsEnabled) {
                return "Task input downloads are disabled on this device"
            }
            if (task.permissionManifest.opt("allow_input_download") != true) {
                return "Input download permission was not explicitly granted as a boolean"
            }
        }

        return when (task.operationType) {
            "run_python" -> validatePythonTask(task, devicePythonExecutionEnabled)
            "workspace" -> validateWorkspaceTask(task, deviceWorkspaceOperationsEnabled)
            else -> "Unsupported operation type"
        }
    }

    private fun validatePythonTask(task: PeeLinkTask, deviceEnabled: Boolean): String? {
        if (!deviceEnabled) return "Remote Python execution is disabled on this device"
        if (task.permissionManifest.opt("allow_python_execution") != true) {
            return "Python execution permission was not explicitly granted as a boolean"
        }
        val outputPaths = task.outputRequirements.optJSONArray("include_paths") ?: JSONArray()
        if (outputPaths.length() > MAX_OUTPUT_PATHS) return "Task requests too many output paths"
        val normalizedOutputPaths = mutableSetOf<String>()
        for (index in 0 until outputPaths.length()) {
            val path = outputPaths.optString(index)
            try {
                WorkspaceSnapshot.validateRelativePath(path)
            } catch (_: IllegalArgumentException) {
                return "Task contains an unsafe output path"
            }
            if (!normalizedOutputPaths.add(path)) return "Task contains duplicate output paths"
        }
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

    private fun validateWorkspaceTask(task: PeeLinkTask, deviceEnabled: Boolean): String? {
        if (!deviceEnabled) return "Remote workspace operations are disabled on this device"
        if (task.permissionManifest.opt("allow_workspace_read") !is Boolean ||
            task.permissionManifest.opt("allow_workspace_write") !is Boolean
        ) return "Workspace read and write permissions must be explicit booleans"
        if (task.executionSteps.length() !in 1..MAX_STEPS) {
            return "Workspace Task must contain between 1 and $MAX_STEPS operations"
        }
        for (index in 0 until task.executionSteps.length()) {
            val step = task.executionSteps.optJSONObject(index)
                ?: return "Workspace operation $index is not an object"
            val type = step.optString("type")
            val allowedKeys = when (type) {
                "list_files", "read_file" -> setOf("type", "path")
                "write_file" -> setOf("type", "path", "content", "overwrite")
                else -> return "Workspace operation $index is unsupported"
            }
            if (step.keys().asSequence().any { it !in allowedKeys }) {
                return "Workspace operation $index contains unsupported fields"
            }
            if (type == "write_file") {
                if (task.permissionManifest.opt("allow_workspace_write") != true) {
                    return "Workspace write permission was not granted"
                }
                if (step.opt("overwrite") !is Boolean) {
                    return "write_file requires an explicit boolean overwrite field"
                }
                val content = step.opt("content")
                if (content !is String || content.toByteArray(Charsets.UTF_8).size > MAX_WORKSPACE_FILE_BYTES) {
                    return "Workspace write content is missing or exceeds the file limit"
                }
            } else {
                if (task.permissionManifest.opt("allow_workspace_read") != true) {
                    return "Workspace read permission was not granted"
                }
                val path = step.optString("path", "")
                if (type == "read_file" && path.isBlank()) return "read_file requires a path"
                if (path.isNotBlank()) {
                    try {
                        WorkspaceSnapshot.validateRelativePath(path)
                    } catch (_: IllegalArgumentException) {
                        return "Workspace operation contains an unsafe path"
                    }
                }
            }
            if (type == "write_file") {
                val path = step.optString("path")
                try {
                    WorkspaceSnapshot.validateRelativePath(path)
                } catch (_: IllegalArgumentException) {
                    return "Workspace operation contains an unsafe path"
                }
            }
        }
        return null
    }

    private const val MAX_STEPS = 10
    private const val MAX_SOURCE_BYTES = 128 * 1024
    private const val MAX_WORKSPACE_FILE_BYTES = 128 * 1024
    private const val MAX_OUTPUT_PATHS = 20
}

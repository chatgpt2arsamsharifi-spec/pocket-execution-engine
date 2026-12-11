package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class PeeLinkTaskSecurityPolicyTest {
    private val now = Instant.parse("2026-12-11T12:00:00Z")

    private fun task(
        createdAt: Instant = now.minusSeconds(30),
        expiresAt: Instant = now.plusSeconds(600),
        permissions: JSONObject = JSONObject().put("allow_python_execution", true),
        steps: JSONArray = JSONArray().put(
            JSONObject().put("type", "run_python").put("source", "print('safe')")
        ),
        operation: String = "run_python"
    ) = PeeLinkTask(
        protocolVersion = "1.0",
        taskId = "task-00000001",
        idempotencyKey = "idem-00000001",
        createdAt = createdAt,
        expiresAt = expiresAt,
        operationType = operation,
        projectReference = JSONObject().put("workspace", "default"),
        inputManifest = JSONObject(),
        executionSteps = steps,
        requestedTests = JSONArray(),
        outputRequirements = JSONObject(),
        permissionManifest = permissions,
        retryPolicy = JSONObject()
    )


    private fun rejection(
        task: PeeLinkTask,
        workspaceEnabled: Boolean = false,
        pythonEnabled: Boolean = true,
        inputDownloadsEnabled: Boolean = false
    ) = PeeLinkTaskSecurityPolicy.rejectionReason(
        task,
        now,
        deviceWorkspaceOperationsEnabled = workspaceEnabled,
        devicePythonExecutionEnabled = pythonEnabled,
        deviceInputDownloadsEnabled = inputDownloadsEnabled
    )

    private fun workspaceTask(
        permissions: JSONObject = JSONObject()
            .put("allow_workspace_read", true)
            .put("allow_workspace_write", false),
        steps: JSONArray = JSONArray().put(
            JSONObject().put("type", "list_files").put("path", "")
        )
    ) = task(permissions = permissions, steps = steps, operation = "workspace")

    @Test fun acceptsFreshTaskWithExplicitExecutionPermission() {
        assertNull(rejection(task()))
    }

    @Test fun rejectsExpiredTaskAtExecutionBoundary() {
        assertTrue(rejection(task(expiresAt = now))!!.contains("expired"))
    }

    @Test fun rejectsExcessiveTaskLifetime() {
        assertTrue(rejection(task(expiresAt = now.plusSeconds(PeeLinkTaskSecurityPolicy.MAX_TASK_LIFETIME_SECONDS + 1)))!!.contains("lifetime"))
    }

    @Test fun rejectsUnknownPermissionFlags() {
        val permissions = JSONObject()
            .put("allow_python_execution", true)
            .put("allow_filesystem_root", true)
        assertTrue(rejection(task(permissions = permissions))!!.contains("unsupported permission"))
    }

    @Test fun rejectsMissingExecutionPermission() {
        assertNotNull(rejection(
            task(permissions = JSONObject().put("allow_artifact_upload", true)),
            pythonEnabled = true
        ))
    }

    @Test fun rejectsUnknownExecutionStepFields() {
        val steps = JSONArray().put(
            JSONObject().put("type", "run_python").put("source", "print(1)")
                .put("shell_command", "dangerous")
        )
        assertTrue(rejection(task(steps = steps))!!.contains("unsupported fields"))
    }

    @Test fun rejectsUnsupportedOperation() {
        assertNotNull(rejection(task(operation = "run_shell")))
    }

    @Test fun rejectsStringInsteadOfBooleanPermission() {
        val permissions = JSONObject().put("allow_python_execution", "true")
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(
            task(permissions = permissions), now
        )!!.contains("boolean"))
    }

    @Test fun rejectsUnsafeArtifactOutputPathBeforeClaim() {
        val outputs = JSONObject().put(
            "include_paths",
            JSONArray().put("../outside.txt")
        )
        val invalid = task().copy(outputRequirements = outputs)
        assertTrue(rejection(invalid)!!.contains("unsafe output path"))
    }

    @Test fun rejectsTaskCreatedTooFarInFuture() {
        val future = task(createdAt = now.plusSeconds(
            PeeLinkTaskSecurityPolicy.MAX_FUTURE_CLOCK_SKEW_SECONDS + 1
        ))
        assertTrue(rejection(future)!!.contains("future"))
    }

    @Test fun rejectsPythonTaskWhenDeviceOptInIsOff() {
        val reason = rejection(task(), pythonEnabled = false)
        assertTrue(reason!!.contains("disabled on this device"))
    }

    @Test fun rejectsWorkspaceTaskWhenDeviceOptInIsOff() {
        val reason = rejection(workspaceTask(), workspaceEnabled = false, pythonEnabled = true)
        assertTrue(reason!!.contains("workspace operations are disabled"))
    }

    @Test fun acceptsReadOnlyWorkspaceTaskWithBothDeviceAndTaskGrant() {
        assertNull(rejection(workspaceTask(), workspaceEnabled = true, pythonEnabled = false))
    }

    @Test fun acceptsWriteTaskOnlyWithExplicitWriteGrantAndOverwriteChoice() {
        val steps = JSONArray().put(
            JSONObject().put("type", "write_file").put("path", "notes/result.txt")
                .put("content", "hello").put("overwrite", false)
        )
        val permissions = JSONObject().put("allow_workspace_read", false)
            .put("allow_workspace_write", true)
        assertNull(rejection(workspaceTask(permissions, steps), workspaceEnabled = true, pythonEnabled = false))
    }

    @Test fun rejectsWorkspaceWriteWithoutTaskWriteGrant() {
        val steps = JSONArray().put(
            JSONObject().put("type", "write_file").put("path", "notes/result.txt")
                .put("content", "hello").put("overwrite", false)
        )
        val permissions = JSONObject().put("allow_workspace_read", true)
            .put("allow_workspace_write", false)
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(
            workspaceTask(permissions, steps), now, deviceWorkspaceOperationsEnabled = true
        )!!.contains("write permission"))
    }

    @Test fun rejectsWorkspaceWriteWithoutExplicitOverwriteBoolean() {
        val steps = JSONArray().put(
            JSONObject().put("type", "write_file").put("path", "notes/result.txt")
                .put("content", "hello")
        )
        val permissions = JSONObject().put("allow_workspace_read", false)
            .put("allow_workspace_write", true)
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(
            workspaceTask(permissions, steps), now, deviceWorkspaceOperationsEnabled = true
        )!!.contains("overwrite"))
    }

    @Test fun rejectsUnsafeWorkspacePathsAndUnknownStepFields() {
        val permissions = JSONObject().put("allow_workspace_read", true)
            .put("allow_workspace_write", false)
        val unsafe = JSONArray().put(JSONObject().put("type", "read_file").put("path", "../private.txt"))
        val extra = JSONArray().put(JSONObject().put("type", "list_files").put("path", "")
            .put("recursive", true))
        assertTrue(rejection(workspaceTask(permissions, unsafe), workspaceEnabled = true, pythonEnabled = false)!!.contains("unsafe path"))
        assertTrue(rejection(workspaceTask(permissions, extra), workspaceEnabled = true, pythonEnabled = false)!!.contains("unsupported fields"))
    }

    @Test fun rejectsWorkspacePermissionValuesThatAreNotBooleans() {
        val permissions = JSONObject().put("allow_workspace_read", "true")
            .put("allow_workspace_write", false)
        assertTrue(rejection(workspaceTask(permissions), workspaceEnabled = true, pythonEnabled = false)!!.contains("boolean"))
    }

    private fun inputTask(
        inputPermission: Any? = true,
        manifest: JSONObject = JSONObject().put("files", JSONArray().put(
            JSONObject().put("path", "data/input.txt")
                .put("size_bytes", 4)
                .put("sha256", "a".repeat(64))
        ))
    ): PeeLinkTask {
        val permissions = JSONObject().put("allow_python_execution", true)
        if (inputPermission != null) permissions.put("allow_input_download", inputPermission)
        return task(permissions = permissions).copy(inputManifest = manifest)
    }

    @Test fun acceptsInputManifestOnlyWithDeviceAndTaskPermission() {
        assertNull(rejection(
            inputTask(),
            pythonEnabled = true,
            inputDownloadsEnabled = true
        ))
    }

    @Test fun rejectsInputManifestWhenDeviceOptInIsOff() {
        val reason = rejection(inputTask(), pythonEnabled = true, inputDownloadsEnabled = false)
        assertTrue(reason!!.contains("disabled on this device"))
    }

    @Test fun rejectsInputManifestWithoutExplicitTaskGrant() {
        val reason = rejection(
            inputTask(inputPermission = null),
            pythonEnabled = true,
            inputDownloadsEnabled = true
        )
        assertTrue(reason!!.contains("permission"))
    }

    @Test fun rejectsNonBooleanInputDownloadPermission() {
        val invalid = inputTask(inputPermission = "true")
        val reason = rejection(
            invalid,
            pythonEnabled = true,
            inputDownloadsEnabled = true
        )
        assertTrue(reason!!.contains("boolean"))
    }

    @Test fun rejectsMalformedInputManifestBeforeClaim() {
        val malformed = JSONObject().put("files", JSONArray().put(
            JSONObject().put("path", "../outside.txt")
                .put("size_bytes", 4)
                .put("sha256", "a".repeat(64))
        ))
        val reason = rejection(
            inputTask(manifest = malformed),
            pythonEnabled = true,
            inputDownloadsEnabled = true
        )
        assertTrue(reason!!.contains("Invalid input manifest"))
    }

    @Test fun rejectsOversizedWorkspaceWriteContent() {
        val steps = JSONArray().put(
            JSONObject().put("type", "write_file").put("path", "large.txt")
                .put("content", "x".repeat(128 * 1024 + 1)).put("overwrite", false)
        )
        val permissions = JSONObject().put("allow_workspace_read", false)
            .put("allow_workspace_write", true)
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(
            workspaceTask(permissions, steps), now, deviceWorkspaceOperationsEnabled = true
        )!!.contains("exceeds"))
    }
}

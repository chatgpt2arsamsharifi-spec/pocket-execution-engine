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

    private fun workspaceTask(
        permissions: JSONObject = JSONObject()
            .put("allow_workspace_read", true)
            .put("allow_workspace_write", false),
        steps: JSONArray = JSONArray().put(
            JSONObject().put("type", "list_files").put("path", "")
        )
    ) = task(permissions = permissions, steps = steps, operation = "workspace")

    @Test fun acceptsFreshTaskWithExplicitExecutionPermission() {
        assertNull(PeeLinkTaskSecurityPolicy.rejectionReason(task(), now))
    }

    @Test fun rejectsExpiredTaskAtExecutionBoundary() {
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(
            task(expiresAt = now), now
        )!!.contains("expired"))
    }

    @Test fun rejectsExcessiveTaskLifetime() {
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(
            task(expiresAt = now.plusSeconds(PeeLinkTaskSecurityPolicy.MAX_TASK_LIFETIME_SECONDS + 1)), now
        )!!.contains("lifetime"))
    }

    @Test fun rejectsUnknownPermissionFlags() {
        val permissions = JSONObject()
            .put("allow_python_execution", true)
            .put("allow_filesystem_root", true)
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(
            task(permissions = permissions), now
        )!!.contains("unsupported permission"))
    }

    @Test fun rejectsMissingExecutionPermission() {
        assertNotNull(PeeLinkTaskSecurityPolicy.rejectionReason(
            task(permissions = JSONObject().put("allow_artifact_upload", true)), now
        ))
    }

    @Test fun rejectsUnknownExecutionStepFields() {
        val steps = JSONArray().put(
            JSONObject().put("type", "run_python").put("source", "print(1)")
                .put("shell_command", "dangerous")
        )
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(
            task(steps = steps), now
        )!!.contains("unsupported fields"))
    }

    @Test fun rejectsUnsupportedOperation() {
        assertNotNull(PeeLinkTaskSecurityPolicy.rejectionReason(
            task(operation = "run_shell"), now
        ))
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
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(invalid, now)!!.contains("unsafe output path"))
    }

    @Test fun rejectsTaskCreatedTooFarInFuture() {
        val future = task(createdAt = now.plusSeconds(
            PeeLinkTaskSecurityPolicy.MAX_FUTURE_CLOCK_SKEW_SECONDS + 1
        ))
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(future, now)!!.contains("future"))
    }

    @Test fun rejectsWorkspaceTaskWhenDeviceOptInIsOff() {
        val reason = PeeLinkTaskSecurityPolicy.rejectionReason(workspaceTask(), now)
        assertTrue(reason!!.contains("disabled on this device"))
    }

    @Test fun acceptsReadOnlyWorkspaceTaskWithBothDeviceAndTaskGrant() {
        assertNull(PeeLinkTaskSecurityPolicy.rejectionReason(
            workspaceTask(), now, deviceWorkspaceOperationsEnabled = true
        ))
    }

    @Test fun acceptsWriteTaskOnlyWithExplicitWriteGrantAndOverwriteChoice() {
        val steps = JSONArray().put(
            JSONObject().put("type", "write_file").put("path", "notes/result.txt")
                .put("content", "hello").put("overwrite", false)
        )
        val permissions = JSONObject().put("allow_workspace_read", false)
            .put("allow_workspace_write", true)
        assertNull(PeeLinkTaskSecurityPolicy.rejectionReason(
            workspaceTask(permissions, steps), now, deviceWorkspaceOperationsEnabled = true
        ))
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
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(
            workspaceTask(permissions, unsafe), now, deviceWorkspaceOperationsEnabled = true
        )!!.contains("unsafe path"))
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(
            workspaceTask(permissions, extra), now, deviceWorkspaceOperationsEnabled = true
        )!!.contains("unsupported fields"))
    }

    @Test fun rejectsWorkspacePermissionValuesThatAreNotBooleans() {
        val permissions = JSONObject().put("allow_workspace_read", "true")
            .put("allow_workspace_write", false)
        assertTrue(PeeLinkTaskSecurityPolicy.rejectionReason(
            workspaceTask(permissions), now, deviceWorkspaceOperationsEnabled = true
        )!!.contains("boolean"))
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

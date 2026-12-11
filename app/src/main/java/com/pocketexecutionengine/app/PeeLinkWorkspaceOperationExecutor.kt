package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

/**
 * Executes the small, explicit PEE Link workspace operation vocabulary.
 *
 * This is intentionally separate from Python: Tasks can inspect or write
 * workspace-relative files without receiving arbitrary Python execution.
 * Deletion, shell access, and paths outside the app-private workspace are not
 * supported.
 */
object PeeLinkWorkspaceOperationExecutor {
    const val MAX_STEPS = 10
    const val MAX_READ_BYTES = 128 * 1024
    const val MAX_TOTAL_READ_BYTES = 256 * 1024
    const val MAX_WRITE_BYTES = 128 * 1024
    const val MAX_TOTAL_WRITE_BYTES = 1024 * 1024
    const val MAX_LIST_ENTRIES = 200
    const val MAX_LIST_SCAN_ENTRIES = 5_000
    const val MAX_EXECUTION_TIME_MILLIS = 60_000L
    const val TASK_TIMEOUT_EXIT_CODE = 124

    data class Result(
        val exitCode: Int,
        val structuredLogs: JSONArray,
        val errors: JSONArray,
        val cancelled: Boolean,
        val timedOut: Boolean
    )

    fun execute(
        workspace: File,
        steps: JSONArray,
        permissions: JSONObject,
        cancellationRequested: () -> Boolean = { false },
        timeBudgetMillis: Long = MAX_EXECUTION_TIME_MILLIS
    ): Result {
        val logs = JSONArray()
        val errors = JSONArray()
        var totalRead = 0
        var totalWritten = 0
        var cancelled = false
        var exitCode = 0
        var timedOut = false
        val startedNanos = System.nanoTime()
        require(timeBudgetMillis in 0L..MAX_EXECUTION_TIME_MILLIS) {
            "Workspace Task time budget must be between 0 and $MAX_EXECUTION_TIME_MILLIS ms"
        }
        val timeBudgetNanos = timeBudgetMillis * 1_000_000L

        // nanoTime has an arbitrary origin and may wrap. Elapsed-time
        // subtraction is the safe monotonic-clock comparison.
        fun deadlineExpired(): Boolean = System.nanoTime() - startedNanos >= timeBudgetNanos

        fun markTimedOut() {
            timedOut = true
            exitCode = TASK_TIMEOUT_EXIT_CODE
            errors.put(JSONObject().put("type", "task_timeout")
                .put("message", "Workspace Task exceeded its ${timeBudgetMillis}ms execution budget"))
        }

        try {
            require(steps.length() in 1..MAX_STEPS) {
                "Workspace Task must contain between 1 and $MAX_STEPS operations"
            }
            require(workspace.exists() && workspace.isDirectory) {
                "PEE workspace is unavailable"
            }
            require(permissions.opt("allow_workspace_read") is Boolean &&
                permissions.opt("allow_workspace_write") is Boolean
            ) { "Workspace permissions must be explicit booleans" }

            for (index in 0 until steps.length()) {
                if (deadlineExpired()) {
                    markTimedOut()
                    break
                }
                if (cancellationRequested()) {
                    cancelled = true
                    errors.put(JSONObject().put("type", "cancelled")
                        .put("message", "Owner requested Task cancellation"))
                    break
                }
                // Cancellation checks may perform I/O. Re-check the monotonic
                // deadline immediately before dispatching the next operation.
                if (deadlineExpired()) {
                    markTimedOut()
                    break
                }
                val step = steps.getJSONObject(index)
                val type = step.optString("type")
                when (type) {
                    "list_files" -> {
                        require(permissions.opt("allow_workspace_read") == true) {
                            "Workspace read permission was not granted"
                        }
                        requireOnlyKeys(step, setOf("type", "path"))
                        val relative = step.optString("path", "")
                        val directory = resolve(workspace, relative, allowRoot = true)
                        require(directory.isDirectory) { "Workspace directory does not exist" }
                        val entries = JSONArray()
                        val children = directory.listFiles()
                            ?: throw IllegalStateException("Cannot list workspace directory")
                        require(children.size <= MAX_LIST_SCAN_ENTRIES) {
                            "Workspace directory exceeds the $MAX_LIST_SCAN_ENTRIES entry scan limit"
                        }
                        val eligible = children.sortedBy { it.name }.filter { child ->
                            if (isSymbolicLink(child)) return@filter false
                            val childPath = if (relative.isBlank()) child.name else "$relative/${child.name}"
                            try {
                                WorkspaceSnapshot.validateRelativePath(childPath)
                                true
                            } catch (_: IllegalArgumentException) {
                                false
                            }
                        }
                        eligible.take(MAX_LIST_ENTRIES).forEach { child ->
                            entries.put(JSONObject()
                                .put("name", child.name)
                                .put("path", if (relative.isBlank()) child.name else "$relative/${child.name}")
                                .put("kind", if (child.isDirectory) "directory" else "file")
                                .put("size_bytes", if (child.isFile) child.length() else JSONObject.NULL))
                        }
                        logs.put(JSONObject()
                            .put("step", index)
                            .put("operation", type)
                            .put("path", relative)
                            .put("entries", entries)
                            .put("truncated", eligible.size > MAX_LIST_ENTRIES))
                    }
                    "read_file" -> {
                        require(permissions.opt("allow_workspace_read") == true) {
                            "Workspace read permission was not granted"
                        }
                        requireOnlyKeys(step, setOf("type", "path"))
                        val relative = step.getString("path")
                        val file = resolve(workspace, relative)
                        require(file.isFile) { "Workspace file does not exist" }
                        require(file.length() <= MAX_READ_BYTES) {
                            "Workspace file exceeds the $MAX_READ_BYTES byte read limit"
                        }
                        val bytes = readBounded(file, MAX_READ_BYTES)
                        require(totalRead + bytes.size <= MAX_TOTAL_READ_BYTES) {
                            "Workspace Task exceeds the total read limit"
                        }
                        totalRead += bytes.size
                        val decoder = StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                        val text = decoder.decode(ByteBuffer.wrap(bytes)).toString()
                        logs.put(JSONObject()
                            .put("step", index)
                            .put("operation", type)
                            .put("path", relative)
                            .put("content", text)
                            .put("size_bytes", bytes.size)
                            .put("sha256", sha256(bytes)))
                    }
                    "write_file" -> {
                        require(permissions.opt("allow_workspace_write") == true) {
                            "Workspace write permission was not granted"
                        }
                        requireOnlyKeys(step, setOf("type", "path", "content", "overwrite"))
                        val relative = step.getString("path")
                        val content = step.getString("content")
                        val overwriteValue = step.opt("overwrite")
                        require(overwriteValue is Boolean) {
                            "write_file requires an explicit boolean overwrite field"
                        }
                        val bytes = content.toByteArray(StandardCharsets.UTF_8)
                        require(bytes.size <= MAX_WRITE_BYTES) {
                            "Workspace file exceeds the $MAX_WRITE_BYTES byte write limit"
                        }
                        require(totalWritten + bytes.size <= MAX_TOTAL_WRITE_BYTES) {
                            "Workspace Task exceeds the total write limit"
                        }
                        val target = resolve(workspace, relative)
                        val parent = target.parentFile
                            ?: throw IllegalArgumentException("Workspace target has no parent directory")
                        createDirectoriesSafely(workspace, parent)
                        require(!target.exists() || overwriteValue) {
                            "Target already exists; set overwrite=true to replace it"
                        }
                        require(!target.exists() || target.isFile) {
                            "Workspace target is not a regular file"
                        }
                        val existed = target.exists()
                        atomicWrite(target, bytes)
                        totalWritten += bytes.size
                        logs.put(JSONObject()
                            .put("step", index)
                            .put("operation", type)
                            .put("path", relative)
                            .put("change", if (existed) "modified" else "added")
                            .put("size_bytes", bytes.size)
                            .put("sha256", sha256(bytes)))
                    }
                    else -> throw IllegalArgumentException("Unsupported workspace operation at step $index")
                }
                if (deadlineExpired()) {
                    markTimedOut()
                    break
                }
            }
        } catch (error: Exception) {
            exitCode = 1
            errors.put(JSONObject()
                .put("type", "workspace_operation_error")
                .put("message", (error.message ?: error::class.java.simpleName).take(500)))
        }

        return Result(exitCode, logs, errors, cancelled, timedOut)
    }

    private fun requireOnlyKeys(step: JSONObject, allowed: Set<String>) {
        require(step.keys().asSequence().all { it in allowed }) {
            "Workspace operation contains unsupported fields"
        }
    }

    private fun resolve(workspace: File, relativePath: String, allowRoot: Boolean = false): File {
        if (relativePath.isBlank() && allowRoot) return workspace.canonicalFile
        WorkspaceSnapshot.validateRelativePath(relativePath)
        val root = workspace.canonicalFile
        var current = root
        relativePath.split('/').forEach { segment ->
            current = File(current, segment)
            if (current.exists()) {
                require(current.canonicalFile == current.absoluteFile) {
                    "Workspace paths cannot traverse symbolic links"
                }
            }
        }
        val canonical = current.canonicalFile
        require(canonical.path.startsWith(root.path + File.separator)) {
            "Workspace path escapes the PEE workspace"
        }
        return current
    }

    private fun createDirectoriesSafely(workspace: File, parent: File) {
        val root = workspace.canonicalFile
        val relative = parent.relativeTo(root).path
        var current = root
        if (relative != ".") {
            relative.split(File.separatorChar).forEach { segment ->
                current = File(current, segment)
                if (current.exists()) {
                    require(current.isDirectory && current.canonicalFile == current.absoluteFile) {
                        "Workspace parent path is not a safe directory"
                    }
                } else {
                    require(current.mkdir()) { "Could not create workspace directory" }
                }
            }
        }
        require(current.canonicalFile.path == parent.canonicalFile.path) {
            "Workspace parent path changed during operation"
        }
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw IllegalArgumentException("Missing parent directory")
        val temporary = File.createTempFile(".pee-write-", ".tmp", parent)
        val backup = File(parent, ".pee-backup-${UUID.randomUUID()}")
        var backupCreated = false
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            if (target.exists()) {
                require(target.renameTo(backup)) { "Could not stage existing workspace file" }
                backupCreated = true
            }
            if (!temporary.renameTo(target)) {
                if (backupCreated) backup.renameTo(target)
                throw IllegalStateException("Could not commit workspace file")
            }
            if (backupCreated) backup.delete()
        } finally {
            temporary.delete()
            if (backupCreated && backup.exists() && !target.exists()) backup.renameTo(target)
            if (backup.exists() && target.exists()) backup.delete()
        }
    }

    private fun readBounded(file: File, maxBytes: Int): ByteArray =
        FileInputStream(file).use { input ->
            val output = java.io.ByteArrayOutputStream(minOf(maxBytes, file.length().toInt()))
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(total + count <= maxBytes) { "Workspace file grew beyond the read limit" }
                output.write(buffer, 0, count)
                total += count
            }
            output.toByteArray()
        }

    private fun isSymbolicLink(file: File): Boolean = try {
        file.canonicalFile != file.absoluteFile
    } catch (_: Exception) {
        true
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}

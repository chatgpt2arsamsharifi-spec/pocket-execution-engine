package com.pocketexecutionengine.app

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant

enum class PeeLinkClaimOutcome {
    CLAIMED,
    ALREADY_CLAIMED_BY_THIS_DEVICE,
    CLAIMED_BY_ANOTHER_DEVICE,
    IDEMPOTENCY_KEY_CONFLICT,
    ALREADY_PROCESSED
}

data class PeeLinkClaimInspection(
    val taskId: String,
    val claimedBy: String,
    val claimedAt: Instant?
) {
    fun isStale(now: Instant, staleAfter: java.time.Duration = STALE_AFTER): Boolean {
        val timestamp = claimedAt ?: return false
        val age = java.time.Duration.between(timestamp, now)
        return !age.isNegative && age >= staleAfter
    }

    fun ageMinutes(now: Instant): Long? = claimedAt?.let {
        java.time.Duration.between(it, now).seconds.coerceAtLeast(0) / 60
    }

    companion object {
        val STALE_AFTER: java.time.Duration = java.time.Duration.ofMinutes(12)
    }
}

interface PeeLinkTaskLedger {
    fun isCompleted(idempotencyKey: String): Boolean
    fun isClaimed(idempotencyKey: String): Boolean
    fun recordClaimed(idempotencyKey: String)
    fun recordCompleted(idempotencyKey: String)
    fun cachedResult(idempotencyKey: String): PeeLinkResult?
    fun cacheResult(idempotencyKey: String, result: PeeLinkResult)
    fun clearCachedResult(idempotencyKey: String) {}
    fun executionAttempts(idempotencyKey: String): Int = 0
    fun recordExecutionAttempt(idempotencyKey: String) {}
    fun rollbackExecutionAttempt(idempotencyKey: String) {}
    fun retryAt(idempotencyKey: String): Instant? = null
    fun setRetryAt(idempotencyKey: String, instant: Instant) {}
    fun clearRetryAt(idempotencyKey: String) {}
    fun isExecutionInProgress(idempotencyKey: String): Boolean = false
    fun markExecutionStarted(idempotencyKey: String) {}
    fun clearExecutionStarted(idempotencyKey: String) {}
    fun isClaimedByAnotherDevice(taskId: String): Boolean = false
    fun recordClaimedByAnotherDevice(taskId: String) {}
    fun hasPendingApprovedRerun(idempotencyKey: String, taskId: String): Boolean = false
    fun markPendingApprovedRerun(idempotencyKey: String, taskId: String) {}
    fun clearPendingApprovedRerun(idempotencyKey: String, taskId: String) {}
}

/**
 * GitHub Contents API transport for the PEE Link queue.
 *
 * Inbox task files are immutable. A claim is an atomic create-only marker at
 * claimed/{task_id}.json: only one device can create that path. GitHub is the
 * transport and coordination layer; it never executes the task.
 */
class PeeLinkGitHubQueueClient(
    private val repository: String,
    private val branch: String,
    private val tokenProvider: () -> String,
    private val transport: GitHubHttpTransport = UrlConnectionGitHubTransport(tokenProvider),
    private val ledger: PeeLinkTaskLedger,
    private val clock: () -> Instant = { Instant.now() },
    private val onInvalidInboxEntry: (String) -> Unit = {}
) {
    init {
        require(repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) {
            "Repository must use owner/name format"
        }
        require(branch.isNotBlank() && !branch.startsWith("-")) { "Invalid queue branch" }
    }

    fun listInboxTasks(): List<PeeLinkTask> {
        val tasks = mutableListOf<PeeLinkTask>()
        for (name in listInboxFileNamesFromGitTree()) {
            val taskId = name.removeSuffix(".json")
            // Transport errors abort this poll; long rate-limit hints are scheduled by the worker, while other failures use WorkManager retry.
            // A malformed/expired individual Task must not starve healthy siblings.
            val file = readFile("bridge/v1/inbox/$name") ?: continue
            try {
                val task = PeeLinkTask.fromJson(JSONObject(decodeContent(file)))
                require(task.taskId == taskId) { "Task ID does not match its inbox filename" }
                require(task.expiresAt.isAfter(clock())) { "Task has expired" }
                tasks += task
            } catch (invalidTask: Exception) {
                onInvalidInboxEntry(taskId)
            }
        }
        // An idempotency key identifies one logical operation, not merely one
        // device-local cache entry. If multiple inbox files reuse it, reject
        // every conflicting Task before any device can claim or execute one.
        val duplicateKeys = tasks.groupBy { it.idempotencyKey }
            .filterValues { it.size > 1 }
            .keys
        if (duplicateKeys.isNotEmpty()) {
            val conflicts = tasks.filter { it.idempotencyKey in duplicateKeys }
            conflicts.forEach { onInvalidInboxEntry(it.taskId) }
            return tasks.filterNot { it.idempotencyKey in duplicateKeys }
        }
        return tasks
    }

    /**
     * Lists inbox entries through non-recursive Git Trees API traversal.
     *
     * Contents API directory responses are capped at 1,000 entries. Walking
     * each directory tree separately avoids that cap and avoids downloading
     * the entire repository tree. If GitHub reports a truncated tree, fail
     * explicitly rather than silently omitting Tasks.
     */
    private fun listInboxFileNamesFromGitTree(): List<String> {
        val encodedBranch = branch.split('/').joinToString("/") { encode(it) }
        val refResponse = transport.execute(
            "GET",
            "/repos/$repository/git/ref/heads/$encodedBranch",
            null
        )
        requireSuccess(refResponse)
        val commitSha = JSONObject(refResponse.body)
            .optJSONObject("object")
            ?.optString("sha")
            ?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("GitHub branch reference did not include a commit SHA")

        val commitResponse = transport.execute(
            "GET",
            "/repos/$repository/git/commits/$commitSha",
            null
        )
        requireSuccess(commitResponse)
        val rootTreeSha = JSONObject(commitResponse.body)
            .optJSONObject("tree")
            ?.optString("sha")
            ?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("GitHub commit did not include a root tree SHA")

        var treeSha = rootTreeSha
        for (segment in listOf("bridge", "v1", "inbox")) {
            val tree = readTree(treeSha)
            val directory = (0 until tree.length())
                .mapNotNull { tree.optJSONObject(it) }
                .firstOrNull {
                    it.optString("path") == segment && it.optString("type") == "tree"
                } ?: return emptyList()
            treeSha = directory.optString("sha")
            require(treeSha.isNotBlank()) { "GitHub directory tree entry has no SHA" }
        }

        val inboxTree = readTree(treeSha)
        val names = mutableListOf<String>()
        for (index in 0 until inboxTree.length()) {
            val entry = inboxTree.optJSONObject(index) ?: continue
            if (entry.optString("type") != "blob") continue
            val name = entry.optString("path")
            if (name.matches(Regex("[A-Za-z0-9._:-]{8,128}\\.json"))) {
                names += name
            }
        }
        return names.sorted()
    }

    private fun readTree(treeSha: String): JSONArray {
        val response = transport.execute(
            "GET",
            "/repos/$repository/git/trees/$treeSha",
            null
        )
        requireSuccess(response)
        val body = JSONObject(response.body)
        require(!body.optBoolean("truncated", false)) {
            "GitHub truncated a directory tree; inbox listing aborted to avoid missing Tasks"
        }
        return body.optJSONArray("tree")
            ?: throw IllegalStateException("GitHub tree response did not include entries")
    }

    /**
     * Creates a unique claim marker. GitHub rejects a second create for the
     * same path, making the claim race-safe without delete/move operations.
     */
    fun claimTask(task: PeeLinkTask, deviceId: String): PeeLinkClaimOutcome {
        require(deviceId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) { "Invalid device ID" }
        // Re-check expiry at the claim boundary: a task may expire after inbox discovery.
        require(task.expiresAt.isAfter(clock())) { "Task has expired" }
        if (ledger.isCompleted(task.idempotencyKey)) return PeeLinkClaimOutcome.ALREADY_PROCESSED

        // Reconcile an existing Task-scoped claim first. This preserves
        // ownership created by older PEE versions before global reservations
        // existed, and prevents a new device from reserving its key ahead of
        // the original owner.
        val claimPath = "bridge/v1/claimed/${task.taskId}.json"
        val priorTaskClaim = readFile(claimPath)
        if (priorTaskClaim != null) {
            val priorInspection = parseClaimInspection(
                task.taskId,
                JSONObject(decodeContent(priorTaskClaim)),
                task.idempotencyKey
            )
            if (priorInspection.claimedBy != deviceId) {
                ledger.recordClaimedByAnotherDevice(task.taskId)
                return PeeLinkClaimOutcome.CLAIMED_BY_ANOTHER_DEVICE
            }
        }

        // The global idempotency marker serializes different Task IDs that
        // represent the same logical operation. Contents create-only writes
        // provide the atomic winner; the Task-scoped marker remains as a
        // backwards-compatible audit record.
        val idempotencyPath = "bridge/v1/claimed/idempotency/${task.idempotencyKey}.json"
        val envelope = claimEnvelope(task, deviceId)
        val globalResponse = putFile(
            idempotencyPath,
            envelope.toString(),
            null,
            "PEE Link: reserve idempotency key ${task.idempotencyKey}"
        )
        when (globalResponse.statusCode) {
            201 -> Unit
            409, 422 -> {
                val existing = readFile(idempotencyPath)
                    ?: throw GitHubApiException(422, "Idempotency claim exists but could not be read")
                val inspection = parseClaimInspection(
                    task.taskId,
                    JSONObject(decodeContent(existing)),
                    task.idempotencyKey,
                    allowDifferentTaskId = true
                )
                if (inspection.taskId != task.taskId) {
                    return PeeLinkClaimOutcome.IDEMPOTENCY_KEY_CONFLICT
                }
                if (inspection.claimedBy != deviceId) {
                    ledger.recordClaimedByAnotherDevice(task.taskId)
                    return PeeLinkClaimOutcome.CLAIMED_BY_ANOTHER_DEVICE
                }
            }
            else -> throw GitHubApiException(globalResponse.statusCode, globalResponse.body)
        }

        if (priorTaskClaim != null) {
            ledger.recordClaimed(task.idempotencyKey)
            return PeeLinkClaimOutcome.ALREADY_CLAIMED_BY_THIS_DEVICE
        }

        val response = putFile(
            claimPath,
            envelope.toString(),
            null,
            "PEE Link: claim ${task.taskId}"
        )
        if (response.statusCode == 201) {
            ledger.recordClaimed(task.idempotencyKey)
            return PeeLinkClaimOutcome.CLAIMED
        }
        if (response.statusCode != 409 && response.statusCode != 422) {
            throw GitHubApiException(response.statusCode, response.body)
        }

        val existing = readFile(claimPath)
            ?: throw GitHubApiException(422, "Claim already exists but could not be read")
        val inspection = parseClaimInspection(
            task.taskId,
            JSONObject(decodeContent(existing)),
            task.idempotencyKey
        )
        if (inspection.claimedBy == deviceId) {
            ledger.recordClaimed(task.idempotencyKey)
            return PeeLinkClaimOutcome.ALREADY_CLAIMED_BY_THIS_DEVICE
        }
        ledger.recordClaimedByAnotherDevice(task.taskId)
        return PeeLinkClaimOutcome.CLAIMED_BY_ANOTHER_DEVICE
    }

    private fun claimEnvelope(task: PeeLinkTask, deviceId: String): JSONObject =
        JSONObject()
            .put("protocol_version", PeeLinkTask.CURRENT_VERSION)
            .put("task_id", task.taskId)
            .put("idempotency_key", task.idempotencyKey)
            .put("claimed_by", deviceId)
            .put("claimed_at", clock().toString())
            .put("task", task.toJson())

    /**
     * Reads claim ownership and timestamp for diagnostics. A stale claim is
     * reported for owner review only; it is never automatically stolen because
     * GitHub Contents API markers do not provide a safe execution lease/CAS.
     */
    fun inspectClaim(taskId: String, idempotencyKey: String? = null): PeeLinkClaimInspection? {
        validateTaskId(taskId)
        val taskClaim = readFile("bridge/v1/claimed/$taskId.json")
        if (taskClaim != null) {
            return parseClaimInspection(taskId, JSONObject(decodeContent(taskClaim)), idempotencyKey)
        }

        // A crash or transient API failure may leave the global reservation
        // committed before the Task-scoped audit marker. Use the global
        // envelope for diagnostics in that narrow recovery window, but only
        // accept it when both its Task ID and idempotency key match this Task.
        val key = idempotencyKey ?: return null
        require(key.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) {
            "Invalid idempotency key for claim inspection"
        }
        val globalClaim = readFile("bridge/v1/claimed/idempotency/$key.json") ?: return null
        return parseClaimInspection(taskId, JSONObject(decodeContent(globalClaim)), key)
    }

    private fun parseClaimInspection(
        taskId: String,
        envelope: JSONObject,
        expectedIdempotencyKey: String?,
        allowDifferentTaskId: Boolean = false
    ): PeeLinkClaimInspection {
        require(envelope.optString("protocol_version") == PeeLinkTask.CURRENT_VERSION) {
            "Unsupported PEE Link claim protocol version"
        }
        val embeddedTaskId = envelope.optString("task_id")
        require(embeddedTaskId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) {
            "Claim Task ID is missing or malformed"
        }
        require(allowDifferentTaskId || embeddedTaskId == taskId) {
            "Claim Task ID does not match its repository path"
        }
        val idempotencyKey = envelope.optString("idempotency_key")
        require(idempotencyKey.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) {
            "Claim idempotency key is missing or malformed"
        }
        require(expectedIdempotencyKey == null || idempotencyKey == expectedIdempotencyKey) {
            "Claim idempotency key does not match the inbox Task"
        }
        val owner = envelope.optString("claimed_by")
        require(owner.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) {
            "Claim owner ID is missing or malformed"
        }
        val claimedAtRaw = envelope.optString("claimed_at")
        val claimedAt = runCatching { Instant.parse(claimedAtRaw) }.getOrNull()
            ?: throw IllegalArgumentException("Claim timestamp is missing or malformed")
        require(!claimedAt.isAfter(clock().plusSeconds(5 * 60L))) {
            "Claim timestamp is too far in the future"
        }
        return PeeLinkClaimInspection(embeddedTaskId, owner, claimedAt)
    }

    /** Reads an explicit owner-issued cancellation marker. */
    fun isCancellationRequested(taskId: String): Boolean {
        require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) { "Invalid Task ID" }
        val file = readFile("bridge/v1/control/$taskId.json") ?: return false
        val control = JSONObject(decodeContent(file))
        require(control.optString("protocol_version") == PeeLinkTask.CURRENT_VERSION) {
            "Unsupported PEE Link control protocol version"
        }
        require(control.optString("task_id") == taskId) {
            "Control Task ID does not match its repository path"
        }
        return control.optString("action") == "cancel"
    }

    /**
     * Creates an explicit one-time approval for rerunning a Task whose prior
     * execution outcome is ambiguous. A consumed approval may be replaced;
     * pending approvals and cancellation markers may not be overwritten.
     */
    fun createRerunApproval(
        taskId: String,
        approvalId: String = java.util.UUID.randomUUID().toString()
    ): String {
        validateTaskId(taskId)
        require(approvalId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) {
            "Invalid rerun approval ID"
        }
        val taskFile = readFile("bridge/v1/inbox/$taskId.json")
            ?: throw IllegalStateException("Task is missing from the configured inbox")
        val task = PeeLinkTask.fromJson(JSONObject(decodeContent(taskFile)))
        require(task.taskId == taskId) { "Task ID does not match its inbox path" }
        require(task.expiresAt.isAfter(clock())) { "Expired Tasks cannot be approved for rerun" }
        // This is an owner-issued review action, not execution. Validate the
        // Task's own grants and shape here; the Worker independently enforces
        // the current device-level opt-in again before any execution begins.
        require(
            PeeLinkTaskSecurityPolicy.rejectionReason(
                task,
                clock(),
                deviceWorkspaceOperationsEnabled = true,
                devicePythonExecutionEnabled = true,
                deviceInputDownloadsEnabled = true
            ) == null
        ) {
            "Task no longer satisfies the execution security policy"
        }
        val currentResult = readResult(taskId)
            ?: throw IllegalStateException("Task has no published Result to review")
        require(currentResult.status == PeeLinkStatus.NEEDS_APPROVAL) {
            "Only a Task in needs_approval can receive a rerun approval"
        }
        val path = "bridge/v1/control/$taskId.json"
        val existing = readFile(path)
        var existingSha: String? = null
        if (existing != null) {
            val current = JSONObject(decodeContent(existing))
            require(current.optString("protocol_version") == PeeLinkTask.CURRENT_VERSION) {
                "Unsupported PEE Link control protocol version"
            }
            require(current.optString("task_id") == taskId) {
                "Control Task ID does not match its repository path"
            }
            require(current.optString("action") == "approval_consumed") {
                "A control request already exists; it must be consumed before another approval"
            }
            existingSha = existing.optString("sha").takeIf { it.isNotBlank() && it != "null" }
                ?: throw IllegalStateException("Consumed approval has no Git blob SHA")
        }
        val marker = JSONObject()
            .put("protocol_version", PeeLinkTask.CURRENT_VERSION)
            .put("task_id", taskId)
            .put("action", "approve_rerun")
            .put("approval_id", approvalId)
            .put("approved_at", clock().toString())
        val response = putFile(
            relativePath = path,
            content = marker.toString(),
            sha = existingSha,
            message = "PEE Link: approve one rerun for $taskId"
        )
        require(response.statusCode == 200 || response.statusCode == 201) {
            "Could not create one-time rerun approval: HTTP ${response.statusCode}"
        }
        return approvalId
    }

    /**
     * Reads and validates the remote one-time rerun approval marker without
     * performing any write. A 404 is the only evidence classified as absent;
     * malformed content and transport failures are propagated as inconclusive.
     */
    fun inspectRerunApproval(
        taskId: String,
        expectedApprovalId: String
    ): PeeLinkRerunApprovalInspection {
        validateTaskId(taskId)
        require(expectedApprovalId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) {
            "Invalid expected rerun approval ID"
        }
        val file = readFile("bridge/v1/control/$taskId.json")
            ?: return PeeLinkRerunApprovalInspection(PeeLinkRerunApprovalRemoteState.NOT_FOUND)
        val marker = JSONObject(decodeContent(file))
        require(marker.optString("protocol_version") == PeeLinkTask.CURRENT_VERSION) {
            "Unsupported PEE Link control protocol version"
        }
        require(marker.optString("task_id") == taskId) {
            "Control Task ID does not match its repository path"
        }
        val approvalId = marker.optString("approval_id")
        require(approvalId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) {
            "Rerun approval ID is malformed"
        }
        Instant.parse(marker.getString("approved_at"))
        val action = marker.optString("action")
        val state = when (action) {
            "approve_rerun" -> {
                require(approvalId == expectedApprovalId) {
                    "A different pending approval marker exists; reconciliation remains inconclusive"
                }
                PeeLinkRerunApprovalRemoteState.PENDING
            }
            "approval_consumed" -> {
                Instant.parse(marker.getString("consumed_at"))
                if (approvalId == expectedApprovalId) {
                    PeeLinkRerunApprovalRemoteState.CONSUMED
                } else {
                    PeeLinkRerunApprovalRemoteState.PREVIOUS_CONSUMED
                }
            }
            else -> throw IllegalArgumentException("Control marker is not a recognized rerun approval")
        }
        val sha = file.optString("sha")
        require(sha.matches(Regex("[A-Fa-f0-9]{40}"))) {
            "GitHub control marker has no valid blob SHA"
        }
        return PeeLinkRerunApprovalInspection(state, sha)
    }

    /**
     * Atomically consumes a pending one-time rerun approval by replacing its
     * GitHub control file using the current blob SHA. A consumed marker cannot
     * authorize another attempt.
     */
    fun consumeRerunApproval(taskId: String): Boolean {
        validateTaskId(taskId)
        val path = "bridge/v1/control/$taskId.json"
        val existing = readFile(path) ?: return false
        val marker = JSONObject(decodeContent(existing))
        require(marker.optString("protocol_version") == PeeLinkTask.CURRENT_VERSION) {
            "Unsupported PEE Link control protocol version"
        }
        require(marker.optString("task_id") == taskId) {
            "Control Task ID does not match its repository path"
        }
        if (marker.optString("action") != "approve_rerun") return false
        val approvalId = marker.optString("approval_id")
        require(approvalId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) {
            "Rerun approval ID is malformed"
        }
        Instant.parse(marker.getString("approved_at"))
        val sha = existing.optString("sha").takeIf { it.isNotBlank() && it != "null" }
            ?: throw IllegalStateException("Pending approval has no Git blob SHA")
        val consumed = JSONObject(marker.toString())
            .put("action", "approval_consumed")
            .put("consumed_at", clock().toString())
        val response = putFile(
            relativePath = path,
            content = consumed.toString(),
            sha = sha,
            message = "PEE Link: consume rerun approval for $taskId"
        )
        if (response.statusCode == 409 || response.statusCode == 422) return false
        require(response.statusCode == 200) {
            "Could not consume one-time rerun approval: HTTP ${response.statusCode}"
        }
        return true
    }

    private fun validateTaskId(taskId: String) {
        require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) { "Invalid Task ID" }
    }

    /** Publishes a bounded heartbeat for this opaque device ID. */
    fun publishDeviceHeartbeat(heartbeat: PeeLinkDeviceHeartbeat): String {
        val path = "bridge/v1/devices/${heartbeat.deviceId}.json"
        val existing = readFile(path)
        val response = putFile(
            relativePath = path,
            content = heartbeat.toJson().toString(),
            sha = existing?.optString("sha")?.takeIf { !it.isNullOrBlank() && it != "null" },
            message = "PEE Link: device heartbeat ${heartbeat.deviceId}"
        )
        require(response.statusCode == 200 || response.statusCode == 201) {
            "Unexpected GitHub heartbeat status: HTTP ${response.statusCode}"
        }
        return JSONObject(response.body).optJSONObject("commit")?.optString("sha").orEmpty()
    }

    /** Reads one device heartbeat by its validated opaque device ID. */
    fun readDeviceHeartbeat(deviceId: String): PeeLinkDeviceHeartbeat? {
        require(deviceId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) {
            "Invalid heartbeat device ID"
        }
        val file = readFile("bridge/v1/devices/$deviceId.json") ?: return null
        return PeeLinkDeviceHeartbeat.fromJson(JSONObject(decodeContent(file)), deviceId)
    }

    /** Reads one published Result, returning null until the Task has a Result file. */
    fun readResult(taskId: String): PeeLinkResult? {
        require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) { "Invalid Task ID" }
        val file = readFile("bridge/v1/results/$taskId.json") ?: return null
        val result = PeeLinkResult.fromJson(JSONObject(decodeContent(file)))
        require(result.taskId == taskId) { "Result Task ID does not match its repository path" }
        return result
    }

    fun publishResult(result: PeeLinkResult, idempotencyKey: String? = null): String {
        val path = "bridge/v1/results/${result.taskId}.json"
        val existing = readFile(path)
        val response = putFile(
            relativePath = path,
            content = result.toJson().toString(),
            sha = existing?.optString("sha")?.takeIf { !it.isNullOrBlank() && it != "null" },
            message = "PEE Link: result ${result.taskId}"
        )
        require(response.statusCode == 200 || response.statusCode == 201) {
            "Unexpected GitHub result status: HTTP ${response.statusCode}"
        }
        val commit = JSONObject(response.body).optJSONObject("commit")
            ?.optString("sha").orEmpty()
            .ifBlank { "published" }
        if (!idempotencyKey.isNullOrBlank()) ledger.recordCompleted(idempotencyKey)
        return commit
    }

    /**
     * Publishes one explicitly allowlisted workspace output as a binary-safe
     * GitHub Contents API file. The caller must enforce task-level permission.
     */
    fun uploadArtifact(taskId: String, relativePath: String, bytes: ByteArray): JSONObject {
        require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) { "Invalid artifact Task ID" }
        WorkspaceSnapshot.validateRelativePath(relativePath)
        require(bytes.isNotEmpty() && bytes.size <= MAX_ARTIFACT_BYTES) {
            "Artifact must be between 1 byte and $MAX_ARTIFACT_BYTES bytes"
        }
        val path = "bridge/v1/artifacts/$taskId/$relativePath"
        val existing = readFile(path)
        val payload = JSONObject()
            .put("message", "PEE Link: artifact $taskId")
            .put("content", Base64Wire.encode(bytes))
            .put("branch", branch)
        existing?.optString("sha")?.takeIf { it.isNotBlank() && it != "null" }?.let {
            payload.put("sha", it)
        }
        val response = transport.execute("PUT", contentsPath(path), payload.toString())
        require(response.statusCode == 200 || response.statusCode == 201) {
            "Unexpected GitHub artifact upload status: HTTP ${response.statusCode}"
        }
        val commit = JSONObject(response.body).optJSONObject("commit")?.optString("sha").orEmpty()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        return JSONObject()
            .put("path", relativePath)
            .put("repository_path", path)
            .put("size_bytes", bytes.size)
            .put("sha256", digest)
            .put("commit_sha", commit)
    }

    /**
     * Downloads a Task input from its fixed, Task-scoped repository namespace.
     * The manifest cannot supply an arbitrary repository path.
     */
    fun downloadInputFile(taskId: String, relativePath: String, maxBytes: Int): ByteArray {
        validateTaskId(taskId)
        WorkspaceSnapshot.validateRelativePath(relativePath)
        require(maxBytes in 1..PeeLinkInputManifest.MAX_FILE_BYTES) {
            "Input download size limit is invalid"
        }
        val repositoryPath = "bridge/v1/inputs/$taskId/$relativePath"
        val file = readFile(repositoryPath)
            ?: throw IllegalStateException("Task input is missing from the repository: $relativePath")
        require(file.optLong("size", -1L) == maxBytes.toLong()) {
            "GitHub input file size does not match the Task manifest"
        }
        val encoded = file.optString("content")
        // GitHub may line-wrap base64 content; allow bounded whitespace overhead.
        val maxEncodedChars = ((maxBytes.toLong() + 2L) / 3L) * 4L + 64L * 1024L
        require(encoded.length.toLong() <= maxEncodedChars) {
            "Encoded Task input exceeds the download limit"
        }
        val bytes = Base64Wire.decode(encoded)
        require(bytes.isNotEmpty() && bytes.size <= maxBytes) {
            "Task input is empty or exceeds the download limit"
        }
        return bytes
    }

    private fun readFile(relativePath: String): JSONObject? {
        val response = transport.execute(
            "GET",
            contentsPath(relativePath) + "?ref=" + encode(branch),
            null
        )
        if (response.statusCode == 404) return null
        requireSuccess(response)
        val file = JSONObject(response.body)
        require(file.optString("encoding") == "base64") {
            "GitHub returned an unsupported queue file encoding"
        }
        return file
    }

    private fun decodeContent(file: JSONObject): String {
        val encoded = file.optString("content")
        require(encoded.length <= MAX_ENCODED_TASK_CHARS) { "Queue file exceeds size limit" }
        val decoded = Base64Wire.decode(encoded)
        require(decoded.size <= MAX_TASK_BYTES) { "Queue file exceeds size limit" }
        return decoded.toString(Charsets.UTF_8)
    }

    private fun putFile(
        relativePath: String,
        content: String,
        sha: String?,
        message: String
    ): GitHubHttpResponse {
        val payload = JSONObject()
            .put("message", message)
            .put("content", Base64Wire.encode(content.toByteArray(Charsets.UTF_8)))
            .put("branch", branch)
        if (sha != null) payload.put("sha", sha)
        return transport.execute(
            "PUT",
            contentsPath(relativePath),
            payload.toString()
        )
    }

    private fun contentsPath(relativePath: String): String =
        "/repos/$repository/contents/$relativePath"

    private fun requireSuccess(response: GitHubHttpResponse) {
        if (response.statusCode !in 200..299) {
            throw GitHubApiException(
                response.statusCode,
                response.body,
                GitHubTransportRetryPolicy.rateLimitRetryAt(response.statusCode, response.headers, response.body, clock())
            )
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    companion object {
        const val MAX_TASK_BYTES = 256 * 1024
        const val MAX_ARTIFACT_BYTES = 512 * 1024
        private const val MAX_ENCODED_TASK_CHARS = MAX_TASK_BYTES * 2
    }
}

/** Stores only non-secret idempotency markers in app-private preferences. */
class SharedPreferencesPeeLinkTaskLedger(
    private val preferences: SharedPreferences
) : PeeLinkTaskLedger {
    @Synchronized
    override fun isCompleted(idempotencyKey: String): Boolean =
        preferences.getString(storageKey(idempotencyKey), null) == "completed"

    @Synchronized
    override fun isClaimed(idempotencyKey: String): Boolean =
        preferences.getString(storageKey(idempotencyKey), null) == "claimed"

    @Synchronized
    override fun recordClaimed(idempotencyKey: String) {
        if (isCompleted(idempotencyKey)) return
        check(preferences.edit().putString(storageKey(idempotencyKey), "claimed").commit()) {
            "Could not persist PEE Link claim marker"
        }
    }

    @Synchronized
    override fun recordCompleted(idempotencyKey: String) {
        check(preferences.edit().putString(storageKey(idempotencyKey), "completed").commit()) {
            "Could not persist PEE Link completion marker"
        }
    }

    @Synchronized
    override fun cachedResult(idempotencyKey: String): PeeLinkResult? {
        val raw = preferences.getString(resultStorageKey(idempotencyKey), null) ?: return null
        return PeeLinkResult.fromJson(JSONObject(raw))
    }

    @Synchronized
    override fun cacheResult(idempotencyKey: String, result: PeeLinkResult) {
        check(preferences.edit().putString(resultStorageKey(idempotencyKey), result.toJson().toString()).commit()) {
            "Could not persist PEE Link execution result"
        }
    }

    @Synchronized
    override fun clearCachedResult(idempotencyKey: String) {
        check(preferences.edit().remove(resultStorageKey(idempotencyKey)).commit()) {
            "Could not clear PEE Link cached result"
        }
    }

    @Synchronized
    override fun executionAttempts(idempotencyKey: String): Int =
        preferences.getInt("attempts_" + idempotencyKey, 0)

    @Synchronized
    override fun recordExecutionAttempt(idempotencyKey: String) {
        val next = executionAttempts(idempotencyKey) + 1
        check(preferences.edit().putInt("attempts_" + idempotencyKey, next).commit()) {
            "Could not persist PEE Link execution attempt"
        }
    }

    @Synchronized
    override fun rollbackExecutionAttempt(idempotencyKey: String) {
        val current = executionAttempts(idempotencyKey)
        if (current <= 0) return
        check(preferences.edit().putInt("attempts_" + idempotencyKey, current - 1).commit()) {
            "Could not roll back PEE Link execution attempt"
        }
    }

    @Synchronized
    override fun retryAt(idempotencyKey: String): Instant? =
        preferences.getString("retry_at_" + idempotencyKey, null)?.let {
            try { Instant.parse(it) } catch (_: Exception) { null }
        }

    @Synchronized
    override fun setRetryAt(idempotencyKey: String, instant: Instant) {
        check(preferences.edit().putString("retry_at_" + idempotencyKey, instant.toString()).commit()) {
            "Could not persist PEE Link retry timestamp"
        }
    }

    @Synchronized
    override fun clearRetryAt(idempotencyKey: String) {
        check(preferences.edit().remove("retry_at_" + idempotencyKey).commit()) {
            "Could not clear PEE Link retry timestamp"
        }
    }

    @Synchronized
    override fun isExecutionInProgress(idempotencyKey: String): Boolean =
        preferences.getBoolean("execution_started_" + idempotencyKey, false)

    @Synchronized
    override fun markExecutionStarted(idempotencyKey: String) {
        check(preferences.edit().putBoolean("execution_started_" + idempotencyKey, true).commit()) {
            "Could not persist PEE Link execution journal"
        }
    }

    @Synchronized
    override fun clearExecutionStarted(idempotencyKey: String) {
        check(preferences.edit().remove("execution_started_" + idempotencyKey).commit()) {
            "Could not clear PEE Link execution journal"
        }
    }

    @Synchronized
    override fun isClaimedByAnotherDevice(taskId: String): Boolean =
        preferences.getBoolean("remote_claimed_" + taskId, false)

    @Synchronized
    override fun recordClaimedByAnotherDevice(taskId: String) {
        check(preferences.edit().putBoolean("remote_claimed_" + taskId, true).commit()) {
            "Could not persist remote PEE Link claim marker"
        }
    }

    @Synchronized
    override fun hasPendingApprovedRerun(idempotencyKey: String, taskId: String): Boolean =
        preferences.getBoolean(approvedRerunStorageKey(idempotencyKey, taskId), false)

    @Synchronized
    override fun markPendingApprovedRerun(idempotencyKey: String, taskId: String) {
        check(preferences.edit().putBoolean(approvedRerunStorageKey(idempotencyKey, taskId), true).commit()) {
            "Could not persist PEE Link one-time rerun approval journal"
        }
    }

    @Synchronized
    override fun clearPendingApprovedRerun(idempotencyKey: String, taskId: String) {
        check(preferences.edit().remove(approvedRerunStorageKey(idempotencyKey, taskId)).commit()) {
            "Could not clear PEE Link one-time rerun approval journal"
        }
    }

    private fun approvedRerunStorageKey(idempotencyKey: String, taskId: String): String =
        "approved_rerun_pending_" + idempotencyKey + "_" + taskId

    private fun resultStorageKey(value: String): String = "result_" + value

    private fun storageKey(value: String): String = "processed_" + value
}

/** Small RFC 4648 codec so minSdk 24 does not depend on java.util.Base64. */
internal object Base64Wire {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun encode(bytes: ByteArray): String {
        val output = StringBuilder(((bytes.size + 2) / 3) * 4)
        var index = 0
        while (index < bytes.size) {
            val a = bytes[index++].toInt() and 0xff
            val hasB = index < bytes.size
            val b = if (hasB) bytes[index++].toInt() and 0xff else 0
            val hasC = index < bytes.size
            val c = if (hasC) bytes[index++].toInt() and 0xff else 0
            output.append(ALPHABET[a ushr 2])
            output.append(ALPHABET[((a and 0x03) shl 4) or (b ushr 4)])
            output.append(if (hasB) ALPHABET[((b and 0x0f) shl 2) or (c ushr 6)] else '=')
            output.append(if (hasC) ALPHABET[c and 0x3f] else '=')
        }
        return output.toString()
    }

    fun decode(value: String): ByteArray {
        val clean = value.filterNot { it.isWhitespace() }
        require(clean.length % 4 == 0) { "Invalid Base64 content" }
        val output = java.io.ByteArrayOutputStream((clean.length / 4) * 3)
        var index = 0
        while (index < clean.length) {
            val c0 = clean[index++]
            val c1 = clean[index++]
            val c2 = clean[index++]
            val c3 = clean[index++]
            val a = ALPHABET.indexOf(c0)
            val b = ALPHABET.indexOf(c1)
            val c = if (c2 == '=') 0 else ALPHABET.indexOf(c2)
            val d = if (c3 == '=') 0 else ALPHABET.indexOf(c3)
            require(a >= 0 && b >= 0 && c >= 0 && d >= 0) { "Invalid Base64 content" }
            require(c2 != '=' || c3 == '=') { "Invalid Base64 padding" }
            output.write((a shl 2) or (b ushr 4))
            if (c2 != '=') output.write(((b and 0x0f) shl 4) or (c ushr 2))
            if (c3 != '=') output.write(((c and 0x03) shl 6) or d)
        }
        return output.toByteArray()
    }
}

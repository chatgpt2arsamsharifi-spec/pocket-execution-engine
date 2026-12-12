package com.pocketexecutionengine.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object PeeLinkQueueScheduler {
    const val PREFS = "pee_bridge_settings"
    const val UNIQUE_PERIODIC_NAME = "pee-link-periodic-poll"
    const val UNIQUE_IMMEDIATE_NAME = "pee-link-immediate-poll"
    const val UNIQUE_CONTINUATION_PREFIX = "pee-link-continuation-"
    const val UNIQUE_WAKE_PREFIX = "pee-link-wake-"
    const val EXECUTION_WORK_TAG = "pee-link-execution"

    fun configure(
        context: Context,
        repository: String,
        branch: String,
        clientId: String,
        allowRemotePython: Boolean,
        allowArtifactUploads: Boolean = false,
        allowRemoteWorkspaceOperations: Boolean = false,
        allowInputDownloads: Boolean = false,
        enabled: Boolean
    ) {
        require(repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
        require(branch.isNotBlank())
        require(clientId.isNotBlank())
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putString("repository", repository)
            .putString("branch", branch)
            .putString("client_id", clientId.trim())
            .putBoolean("allow_remote_python", allowRemotePython)
            .putBoolean("allow_artifact_uploads", allowArtifactUploads)
            .putBoolean("allow_remote_workspace_operations", allowRemoteWorkspaceOperations)
            .putBoolean("allow_input_downloads", allowInputDownloads)
            .putBoolean("enabled", enabled)
        if (!prefs.contains("device_id")) editor.putString("device_id", UUID.randomUUID().toString())
        check(editor.commit()) { "Could not save PEE Link queue settings" }

        val manager = WorkManager.getInstance(context)
        // Keep the queue worker alive whenever the bridge is enabled.
        // It also performs read-only recovery reconciliation and device heartbeat
        // maintenance when remote execution permissions are deliberately disabled.
        if (enabled) {
            val request = PeriodicWorkRequestBuilder<PeeLinkQueueWorker>(15, TimeUnit.MINUTES)
                .addTag(EXECUTION_WORK_TAG)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            manager.enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        } else {
            manager.cancelUniqueWork(UNIQUE_PERIODIC_NAME)
            manager.cancelUniqueWork(UNIQUE_IMMEDIATE_NAME)
            prefs.getString("continuation_name", null)?.let { manager.cancelUniqueWork(it) }
            manager.cancelAllWorkByTag(EXECUTION_WORK_TAG)
            prefs.edit().remove("continuation_name").remove("continuation_pending")
                .remove("queue_wake_at").remove("queue_wake_name").commit()
        }
    }

    fun disable(context: Context) = emergencyStop(context)

    /** Stops queue polling and cancels every tagged PEE Link worker, including an active run. */
    fun emergencyStop(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        check(prefs.edit().putBoolean("enabled", false).commit()) {
            "Could not persist the emergency-stop state"
        }
        val manager = WorkManager.getInstance(context)
        manager.cancelUniqueWork(UNIQUE_PERIODIC_NAME)
        manager.cancelUniqueWork(UNIQUE_IMMEDIATE_NAME)
        prefs.getString("continuation_name", null)?.let { manager.cancelUniqueWork(it) }
        manager.cancelAllWorkByTag(EXECUTION_WORK_TAG)
        check(prefs.edit().remove("continuation_name").remove("continuation_pending")
            .remove("queue_wake_at").remove("queue_wake_name").commit()) {
            "Could not clear scheduled PEE Link wake-up"
        }
    }

    /** Enqueue one continuation when a bounded poll leaves more eligible Tasks. */
    @Synchronized
    fun scheduleContinuation(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", false) ||
            !(prefs.getBoolean("allow_remote_python", false) ||
                prefs.getBoolean("allow_remote_workspace_operations", false)) ||
            prefs.getBoolean("continuation_pending", false)
        ) return
        val workName = UNIQUE_CONTINUATION_PREFIX + UUID.randomUUID()
        val request = OneTimeWorkRequestBuilder<PeeLinkQueueWorker>()
            .addTag(EXECUTION_WORK_TAG)
            .setInitialDelay(1, TimeUnit.SECONDS)
            .setInputData(Data.Builder().putString("continuation_work_name", workName).build())
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        check(prefs.edit().putBoolean("continuation_pending", true).putString("continuation_name", workName).commit()) {
            "Could not persist PEE Link continuation state"
        }
        WorkManager.getInstance(context).enqueueUniqueWork(workName, ExistingWorkPolicy.KEEP, request)
    }

    fun consumeContinuation(context: Context, inputData: Data) {
        val workName = inputData.getString("continuation_work_name") ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(this) {
            if (prefs.getString("continuation_name", null) == workName) {
                check(prefs.edit().remove("continuation_name").remove("continuation_pending").commit()) {
                    "Could not consume PEE Link continuation state"
                }
            }
        }
    }

    /**
     * Repairs a crash after the pending marker was saved but before WorkManager
     * persisted its unique request. Active requests are retained; missing or
     * finished requests release the stale marker for a later poll.
     */
    fun reconcileContinuation(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("continuation_pending", false)) return
        val workName = prefs.getString("continuation_name", null)
        if (workName.isNullOrBlank()) {
            synchronized(this) {
                check(prefs.edit().remove("continuation_pending").commit()) {
                    "Could not repair PEE Link continuation state"
                }
            }
            return
        }
        val workInfos = try {
            WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(workName)
                .get(5, TimeUnit.SECONDS)
        } catch (_: Exception) {
            // An unavailable query is not proof that the work is missing.
            return
        }
        if (PeeLinkContinuationRecovery.shouldClear(
                pending = true,
                storedWorkName = workName,
                queriedWorkName = workName,
                hasActiveWork = workInfos.any { !it.state.isFinished }
            )
        ) {
            synchronized(this) {
                if (prefs.getString("continuation_name", null) == workName) {
                    check(prefs.edit().remove("continuation_name").remove("continuation_pending").commit()) {
                        "Could not clear stale PEE Link continuation state"
                    }
                }
            }
        }
    }

    /**
     * Keeps only the earliest future wake-up across scheduled Tasks and retries.
     * Distinct timestamp-based work names let a running wake worker schedule its
     * successor without replacing or cancelling itself.
     */
    @Synchronized
    fun scheduleWakeAt(context: Context, wakeAt: Instant) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", false) ||
            !(prefs.getBoolean("allow_remote_python", false) ||
                prefs.getBoolean("allow_remote_workspace_operations", false))
        ) return
        val now = Instant.now()
        if (!wakeAt.isAfter(now)) return
        val existingAt = prefs.getString("queue_wake_at", null)?.let {
            try { Instant.parse(it) } catch (_: Exception) { null }
        }
        if (existingAt != null && existingAt.isAfter(now) && !wakeAt.isBefore(existingAt)) return

        prefs.getString("queue_wake_name", null)?.let { WorkManager.getInstance(context).cancelUniqueWork(it) }
        val wakeName = UNIQUE_WAKE_PREFIX + wakeAt.toEpochMilli() + "-" + UUID.randomUUID()
        val delayMillis = java.time.Duration.between(now, wakeAt).toMillis().coerceAtLeast(1_000L)
        val request = OneTimeWorkRequestBuilder<PeeLinkQueueWorker>()
            .addTag(EXECUTION_WORK_TAG)
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .setInputData(
                Data.Builder()
                    .putString("scheduled_wake_at", wakeAt.toString())
                    .putString("scheduled_wake_name", wakeName)
                    .build()
            )
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        check(prefs.edit().putString("queue_wake_at", wakeAt.toString())
            .putString("queue_wake_name", wakeName).commit()) {
            "Could not persist scheduled PEE Link wake-up"
        }
        WorkManager.getInstance(context).enqueueUniqueWork(wakeName, ExistingWorkPolicy.KEEP, request)
    }

    fun consumeScheduledWake(context: Context, inputData: Data) {
        val wakeAt = inputData.getString("scheduled_wake_at") ?: return
        val wakeName = inputData.getString("scheduled_wake_name") ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(this) {
            if (prefs.getString("queue_wake_at", null) == wakeAt &&
                prefs.getString("queue_wake_name", null) == wakeName
            ) {
                check(prefs.edit().remove("queue_wake_at").remove("queue_wake_name").commit()) {
                    "Could not consume scheduled PEE Link wake-up"
                }
            }
        }
    }

    /**
     * Repairs a crash after wake metadata was persisted but before WorkManager
     * stored the unique request. Query failures preserve the marker because
     * they do not prove that the request is absent.
     */
    fun reconcileScheduledWake(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val wakeAt = prefs.getString("queue_wake_at", null)
        val wakeName = prefs.getString("queue_wake_name", null)
        if (wakeAt == null && wakeName == null) return
        if (wakeName.isNullOrBlank()) {
            synchronized(this) {
                if (prefs.getString("queue_wake_at", null) == wakeAt &&
                    prefs.getString("queue_wake_name", null) == wakeName
                ) {
                    check(prefs.edit().remove("queue_wake_at").remove("queue_wake_name").commit()) {
                        "Could not repair malformed PEE Link wake-up state"
                    }
                }
            }
            return
        }
        val workInfos = try {
            WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(wakeName)
                .get(5, TimeUnit.SECONDS)
        } catch (_: Exception) {
            return
        }
        if (PeeLinkScheduledWakeRecovery.shouldClear(
                wakeAt = wakeAt,
                storedWorkName = wakeName,
                queriedWorkName = wakeName,
                hasActiveWork = workInfos.any { !it.state.isFinished }
            )
        ) {
            synchronized(this) {
                if (prefs.getString("queue_wake_at", null) == wakeAt &&
                    prefs.getString("queue_wake_name", null) == wakeName
                ) {
                    check(prefs.edit().remove("queue_wake_at").remove("queue_wake_name").commit()) {
                        "Could not clear stale PEE Link wake-up state"
                    }
                }
            }
        }
    }

    fun checkNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<PeeLinkQueueWorker>()
            .addTag(EXECUTION_WORK_TAG)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_IMMEDIATE_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }
}

class PeeLinkQueueWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): ListenableWorker.Result = processMutex.withLock {
        withContext(Dispatchers.IO) {
        PeeLinkQueueScheduler.consumeScheduledWake(applicationContext, inputData)
        PeeLinkQueueScheduler.consumeContinuation(applicationContext, inputData)
        PeeLinkQueueScheduler.reconcileContinuation(applicationContext)
        PeeLinkQueueScheduler.reconcileScheduledWake(applicationContext)
        val prefs = applicationContext.getSharedPreferences(PeeLinkQueueScheduler.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", false)) {
            return@withContext ListenableWorker.Result.success()
        }

        val repository = prefs.getString("repository", null)
            ?: return@withContext ListenableWorker.Result.failure()
        val branch = prefs.getString("branch", null)
            ?: return@withContext ListenableWorker.Result.failure()
        val clientId = prefs.getString("client_id", null)
            ?: return@withContext ListenableWorker.Result.failure()
        val deviceId = prefs.getString("device_id", null)
            ?: return@withContext ListenableWorker.Result.failure()

        try {
            val tokenStore = GitHubTokenStore(applicationContext)
            val tokenProvider = GitHubAccessTokenProvider(
                clientIdProvider = { clientId },
                credentials = AndroidGitHubCredentialRepository(tokenStore)
            )
            val ledger = SharedPreferencesPeeLinkTaskLedger(
                applicationContext.getSharedPreferences("pee_link_task_ledger", Context.MODE_PRIVATE)
            )
            val activity = PeeLinkQueueActivityStore(applicationContext)
            val queue = PeeLinkGitHubQueueClient(
                repository = repository,
                branch = branch,
                tokenProvider = { tokenProvider() },
                ledger = ledger,
                onInvalidInboxEntry = { taskId ->
                    activity.record(taskId, "invalid_task", "Skipped malformed or expired inbox Task")
                }
            )
            // Publish a small opaque device heartbeat at most once every five minutes.
            // Failure is non-fatal: queue execution and recovery must remain available.
            val heartbeatNow = Instant.now()
            val lastHeartbeat = prefs.getString("device_heartbeat_published_at", null)
                ?.let { runCatching { Instant.parse(it) }.getOrNull() }
            if (lastHeartbeat == null ||
                java.time.Duration.between(lastHeartbeat, heartbeatNow) >= java.time.Duration.ofMinutes(5)
            ) {
                runCatching {
                    queue.publishDeviceHeartbeat(PeeLinkDeviceHeartbeat.create(deviceId, heartbeatNow, "polling"))
                }.onSuccess {
                    prefs.edit().putString("device_heartbeat_published_at", heartbeatNow.toString()).apply()
                }
            }

            // Reconcile uncertain owner actions before considering new work. This path is
            // read-only and remains available even when remote execution opt-ins are off.
            val recoveryStore = PeeLinkRecoveryActionQueueStore(applicationContext)
            val reconciliationNow = Instant.now()
            val reconciliationCandidates = PeeLinkRecoveryReconciliationEngine.selectCandidates(
                recoveryStore.read(),
                reconciliationNow
            )
            for (action in reconciliationCandidates) {
                if (isStopped || !prefs.getBoolean("enabled", false)) break
                try {
                    val inspection = queue.inspectRerunApproval(action.taskId, action.actionId)
                    recoveryStore.reconcile(action.actionId, inspection, Instant.now())
                    val detail = when (inspection.state) {
                        PeeLinkRerunApprovalRemoteState.PENDING -> "Approval marker verified automatically"
                        PeeLinkRerunApprovalRemoteState.CONSUMED -> "Consumed approval marker verified automatically"
                        PeeLinkRerunApprovalRemoteState.NOT_FOUND -> "No approval marker found; action verified not submitted"
                        PeeLinkRerunApprovalRemoteState.PREVIOUS_CONSUMED -> "Only an older consumed approval exists; this action was not submitted"
                    }
                    activity.record(action.taskId, "recovery_reconciled", detail)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    recoveryStore.recordReconciliationAttempt(
                        action.actionId,
                        Instant.now(),
                        PeeLinkRecoveryReconciliationEngine.errorCode(error)
                    )
                    activity.record(
                        action.taskId,
                        "reconciliation_wait",
                        "Automatic read-only reconciliation inconclusive: " +
                            PeeLinkRecoveryReconciliationEngine.errorCode(error)
                    )
                }
            }

            val allowRemoteWorkspaceOperations = prefs.getBoolean("allow_remote_workspace_operations", false)
            val allowRemotePython = prefs.getBoolean("allow_remote_python", false)
            val allowInputDownloads = prefs.getBoolean("allow_input_downloads", false)
            if (!allowRemoteWorkspaceOperations && !allowRemotePython) {
                return@withContext ListenableWorker.Result.success()
            }
            val now = Instant.now()
            val inboxTasks = queue.listInboxTasks()
            val permissionWaitTaskIds = inboxTasks.filter { task ->
                (task.operationType == "workspace" && !allowRemoteWorkspaceOperations) ||
                    (task.operationType == "run_python" && !allowRemotePython) ||
                    (runCatching { PeeLinkInputManifest.parse(task.inputManifest).isNotEmpty() }.getOrDefault(false) &&
                        !allowInputDownloads)
            }.mapTo(linkedSetOf()) { it.taskId }
            inboxTasks.filter { it.taskId in permissionWaitTaskIds }.forEach { task ->
                val detail = when {
                    task.operationType == "workspace" && !allowRemoteWorkspaceOperations ->
                        "Workspace Task is waiting for the device owner's workspace-operation opt-in"
                    task.operationType == "run_python" && !allowRemotePython ->
                        "Python Task is waiting for the device owner's remote-Python opt-in"
                    else -> "Task inputs are waiting for the device owner's input-download opt-in"
                }
                activity.record(task.taskId, "permission_wait", detail)
            }
            val allDiscoveredTasks = inboxTasks.filter { task ->
                isSupportedTask(task, allowRemoteWorkspaceOperations, allowRemotePython, allowInputDownloads)
            }
            val remoteHeartbeatCache = mutableMapOf<String, PeeLinkDeviceHeartbeat?>()
            val recordRemoteClaimStatus: (PeeLinkTask) -> Unit = { task ->
                val claim = queue.inspectClaim(task.taskId, task.idempotencyKey)
                val remoteResult = queue.readResult(task.taskId)
                val heartbeat = claim?.let { remoteClaim ->
                    if (remoteHeartbeatCache.containsKey(remoteClaim.claimedBy)) {
                        remoteHeartbeatCache[remoteClaim.claimedBy]
                    } else {
                        runCatching { queue.readDeviceHeartbeat(remoteClaim.claimedBy) }
                            .getOrNull()
                            .also { remoteHeartbeatCache[remoteClaim.claimedBy] = it }
                    }
                }
                val resolution = PeeLinkRemoteClaimRecovery.resolve(
                    claim, remoteResult, now, deviceId, heartbeat
                )
                if (resolution.markProcessed) ledger.recordCompleted(task.idempotencyKey)
                activity.record(task.taskId, resolution.activityStatus, resolution.detail)
            }
            allDiscoveredTasks.filter { ledger.isClaimedByAnotherDevice(it.taskId) }
                .forEach(recordRemoteClaimStatus)
            val discoveredTasks = allDiscoveredTasks
                .filterNot { ledger.isClaimedByAnotherDevice(it.taskId) }
            val retryWakeTimes = discoveredTasks.mapNotNull { task ->
                ledger.retryAt(task.idempotencyKey)?.let { task.taskId to it }
            }.toMap()
            PeeLinkTaskScheduler.earliestWakeAt(discoveredTasks, retryWakeTimes, now)?.let {
                PeeLinkQueueScheduler.scheduleWakeAt(applicationContext, it)
            }
            val dueCandidates = discoveredTasks.filter { task ->
                task.notBefore == null || !task.notBefore.isAfter(now)
            }
            discoveredTasks.filter { task -> task.notBefore?.isAfter(now) == true }
                .forEach { task ->
                    activity.record(
                        task.taskId,
                        "scheduled_wait",
                        "Task is scheduled for " + task.notBefore
                    )
                }

            // Fetch each dependency Result once per poll cycle, even when several
            // Tasks share the same prerequisite. Missing Results remain pending.
            val dependencyIds = dueCandidates.flatMap { task ->
                (0 until task.dependsOn.length()).map { index -> task.dependsOn.getString(index) }
            }.distinct()
            val dependencyResults = dependencyIds.associateWith { dependencyId ->
                queue.readResult(dependencyId)
            }
            val dependencyCycleTaskIds = PeeLinkDependencyResolver.findCycles(inboxTasks)
            val dependencyReports = dueCandidates.associate { task ->
                val report = PeeLinkDependencyResolver.resolve(task) { dependencyId ->
                    dependencyResults[dependencyId]
                }
                val cycleDependencies = (0 until task.dependsOn.length())
                    .map { index -> task.dependsOn.getString(index) }
                    .filter { it in dependencyCycleTaskIds }
                task.taskId to if (task.taskId in dependencyCycleTaskIds) {
                    report.copy(
                        state = PeeLinkDependencyState.BLOCKED,
                        waitingFor = emptyList(),
                        blockedBy = cycleDependencies.ifEmpty { listOf(task.taskId) }
                    )
                } else report
            }
            // Dashboard persistence is observational only: a local UI-storage
            // failure must never prevent queue processing or Task execution.
            runCatching {
                PeeLinkTaskGraphStore(applicationContext).save(
                    PeeLinkTaskGraphProjection.create(
                        tasks = inboxTasks,
                        dependencyReports = dependencyReports,
                        cycleTaskIds = dependencyCycleTaskIds,
                        now = now,
                        permissionWaitTaskIds = permissionWaitTaskIds
                    )
                )
            }
            dueCandidates.filter { dependencyReports[it.taskId]?.state == PeeLinkDependencyState.WAITING }
                .forEach { task ->
                    val report = dependencyReports.getValue(task.taskId)
                    activity.record(
                        task.taskId,
                        "dependency_wait",
                        "Waiting for dependencies: " + report.waitingFor.joinToString(", ")
                    )
                }
            val processableTasks = dueCandidates.filter { task ->
                val dependencyState = dependencyReports[task.taskId]?.state
                val retryAt = ledger.retryAt(task.idempotencyKey)
                if (dependencyState != PeeLinkDependencyState.BLOCKED && retryAt?.isAfter(now) == true) {
                    activity.record(task.taskId, "retry_wait", "Retry is scheduled for " + retryAt)
                    false
                } else dependencyState != PeeLinkDependencyState.WAITING
            }
            val tasks = PeeLinkTaskScheduler.orderEligible(
                tasks = processableTasks,
                now = now
            ) { true }
            var claimedForCycle = 0
            var continuationNeeded = false
            val completedTaskIdsThisCycle = mutableSetOf<String>()
            for (task in tasks) {
                if (claimedForCycle >= MAX_TASKS_PER_CYCLE) {
                    continuationNeeded = true
                    break
                }
                if (isStopped || !prefs.getBoolean("enabled", false)) break
                val taskRequiresInputDownloads = PeeLinkInputManifest.parse(task.inputManifest).isNotEmpty()
                activity.record(task.taskId, "queued", "Task discovered in GitHub inbox")

                when (queue.claimTask(task, deviceId)) {
                    PeeLinkClaimOutcome.CLAIMED_BY_ANOTHER_DEVICE -> {
                        recordRemoteClaimStatus(task)
                        continue
                    }
                    PeeLinkClaimOutcome.IDEMPOTENCY_KEY_CONFLICT -> {
                        activity.record(
                            task.taskId,
                            "failed",
                            "Task rejected: its idempotency key is already reserved by a different Task ID"
                        )
                        continue
                    }
                    PeeLinkClaimOutcome.ALREADY_PROCESSED -> {
                        activity.record(task.taskId, "completed", "Idempotency key already completed on this device")
                        continue
                    }
                    PeeLinkClaimOutcome.CLAIMED,
                    PeeLinkClaimOutcome.ALREADY_CLAIMED_BY_THIS_DEVICE -> {
                        claimedForCycle++
                        activity.record(task.taskId, "claimed", "Claim owned by this device")
                    }
                }

                var cached = ledger.cachedResult(task.idempotencyKey)
                val dependencyReport = dependencyReports[task.taskId]
                if (cached == null && ledger.executionAttempts(task.idempotencyKey) == 0 &&
                    dependencyReport?.state == PeeLinkDependencyState.BLOCKED
                ) {
                    val blockedResult = PeeLinkResult(
                        taskId = task.taskId,
                        status = PeeLinkStatus.FAILED,
                        startedAt = null,
                        completedAt = Instant.now(),
                        executionDurationMs = 0,
                        exitCode = null,
                        structuredLogs = JSONArray(),
                        errors = JSONArray().apply {
                            dependencyReport.blockedBy.forEach { dependencyId ->
                                val isCycle = task.taskId in dependencyCycleTaskIds
                                put(
                                    JSONObject()
                                        .put(
                                            "type",
                                            if (isCycle) "dependency_cycle" else "dependency_not_completed"
                                        )
                                        .put("dependency_task_id", dependencyId)
                                        .put(
                                            "message",
                                            if (isCycle) {
                                                "The Task dependency graph contains a cycle; no Task in the cycle was executed"
                                            } else {
                                                "A required Task ended without completing successfully"
                                            }
                                        )
                                )
                            }
                        },
                        testResults = JSONArray(),
                        changedFiles = JSONArray(),
                        artifactManifest = JSONArray(),
                        retryable = false
                    )
                    ledger.cacheResult(task.idempotencyKey, blockedResult)
                    queue.publishResult(blockedResult, task.idempotencyKey)
                    activity.record(
                        task.taskId,
                        "failed",
                        if (task.taskId in dependencyCycleTaskIds) {
                            "Task rejected because its dependency graph contains a cycle"
                        } else {
                            "Task blocked because a required dependency did not complete"
                        }
                    )
                    continue
                }
                val interruptedExecution = cached == null && ledger.isExecutionInProgress(task.idempotencyKey)
                val pendingApprovedRerun = ledger.hasPendingApprovedRerun(task.idempotencyKey, task.taskId)
                val cancellableCachedResult = cached != null && (
                    cached.status == PeeLinkStatus.NEEDS_APPROVAL ||
                        (cached.status == PeeLinkStatus.FAILED && cached.retryable)
                )
                if ((cancellableCachedResult || interruptedExecution || pendingApprovedRerun) &&
                    queue.isCancellationRequested(task.taskId)
                ) {
                    val cancelled = if (cached != null) {
                        cached.copy(
                            status = PeeLinkStatus.CANCELLED,
                            completedAt = Instant.now(),
                            retryable = false,
                            errors = JSONArray(cached.errors.toString()).put(
                                JSONObject().put("type", "owner_cancelled")
                                    .put("message", "Owner cancellation was received while the Task awaited recovery approval")
                            )
                        )
                    } else PeeLinkResult(
                        taskId = task.taskId,
                        status = PeeLinkStatus.CANCELLED,
                        startedAt = null,
                        completedAt = Instant.now(),
                        executionDurationMs = null,
                        exitCode = null,
                        structuredLogs = JSONArray(),
                        errors = JSONArray().put(
                            JSONObject().put("type", "owner_cancelled")
                                .put("message", "Owner cancellation was received before interrupted execution recovery")
                        ),
                        testResults = JSONArray(),
                        changedFiles = JSONArray(),
                        artifactManifest = JSONArray(),
                        retryable = false
                    )
                    ledger.cacheResult(task.idempotencyKey, cancelled)
                    ledger.clearExecutionStarted(task.idempotencyKey)
                    ledger.clearPendingApprovedRerun(task.idempotencyKey, task.taskId)
                    queue.publishResult(cancelled, task.idempotencyKey)
                    activity.record(task.taskId, "cancelled", "Owner cancellation applied before recovery approval")
                    continue
                }
                if (cached == null && ledger.isExecutionInProgress(task.idempotencyKey)) {
                    // The process died after recording execution start but before
                    // persisting its outcome. Never blindly replay unknown side effects.
                    val uncertain = PeeLinkResult(
                        taskId = task.taskId,
                        status = PeeLinkStatus.NEEDS_APPROVAL,
                        startedAt = null,
                        completedAt = Instant.now(),
                        executionDurationMs = null,
                        exitCode = null,
                        structuredLogs = JSONArray(),
                        errors = JSONArray().put(
                            JSONObject()
                                .put("type", "interrupted_execution")
                                .put("message", "The app stopped before the execution result was saved. Review workspace changes before authorizing a rerun.")
                        ),
                        testResults = JSONArray(),
                        changedFiles = JSONArray(),
                        artifactManifest = JSONArray(),
                        retryable = false
                    )
                    ledger.cacheResult(task.idempotencyKey, uncertain)
                    ledger.clearExecutionStarted(task.idempotencyKey)
                    ledger.clearPendingApprovedRerun(task.idempotencyKey, task.taskId)
                    queue.publishResult(uncertain)
                    activity.record(task.taskId, "needs_approval", "Interrupted execution requires review; automatic replay blocked")
                    continue
                }
                if (cached?.status == PeeLinkStatus.NEEDS_APPROVAL) {
                    // A local pending marker closes the crash window after remote
                    // approval consumption but before the next execution journal.
                    val alreadyConsumed = ledger.hasPendingApprovedRerun(task.idempotencyKey, task.taskId)
                    val approved = alreadyConsumed || queue.consumeRerunApproval(task.taskId).also { consumed ->
                        if (consumed) ledger.markPendingApprovedRerun(task.idempotencyKey, task.taskId)
                    }
                    if (!approved) {
                        activity.record(
                            task.taskId,
                            "needs_approval",
                            "Waiting for a fresh one-time owner approval before rerunning"
                        )
                        continue
                    }
                    ledger.clearExecutionStarted(task.idempotencyKey)
                    ledger.clearCachedResult(task.idempotencyKey)
                    cached = null
                    activity.record(
                        task.taskId,
                        "claimed",
                        "One-time rerun approval consumed; preparing a new execution attempt"
                    )
                }
                if (cached?.status == PeeLinkStatus.FAILED && cached.retryable) {
                    val decision = PeeLinkRetryPolicy.decide(
                        task.retryPolicy,
                        ledger.executionAttempts(task.idempotencyKey),
                        retryableFailure = true,
                        now = Instant.now()
                    )
                    if (!decision.shouldRetry) {
                        val terminal = cached.copy(retryable = false)
                        ledger.cacheResult(task.idempotencyKey, terminal)
                        ledger.clearRetryAt(task.idempotencyKey)
                        queue.publishResult(terminal, task.idempotencyKey)
                        activity.record(task.taskId, "failed", "Retry stopped: " + decision.terminalReason)
                        continue
                    }
                    val storedRetryAt = ledger.retryAt(task.idempotencyKey)
                    val dueAt = storedRetryAt ?: decision.nextAttemptAt!!
                    if (storedRetryAt == null) ledger.setRetryAt(task.idempotencyKey, dueAt)
                    if (!PeeLinkRetryPolicy.isDue(dueAt, Instant.now())) {
                        val delay = java.time.Duration.between(Instant.now(), dueAt).seconds.coerceAtLeast(1)
                        activity.record(task.taskId, "retry_wait", "Retry scheduled in " + delay + "s")
                        continue
                    }
                    ledger.clearRetryAt(task.idempotencyKey)
                    ledger.clearCachedResult(task.idempotencyKey)
                    cached = null
                }
                val executionResult = cached ?: run {
                    val securityRejection = PeeLinkTaskSecurityPolicy.rejectionReason(
                        task,
                        deviceWorkspaceOperationsEnabled = allowRemoteWorkspaceOperations,
                        devicePythonExecutionEnabled = allowRemotePython,
                        deviceInputDownloadsEnabled = allowInputDownloads
                    )
                    if (securityRejection != null) {
                        val rejected = PeeLinkResult(
                            taskId = task.taskId,
                            status = PeeLinkStatus.FAILED,
                            startedAt = null,
                            completedAt = Instant.now(),
                            executionDurationMs = 0,
                            exitCode = null,
                            structuredLogs = JSONArray(),
                            errors = JSONArray().put(
                                JSONObject().put("type", "security_policy_rejection")
                                    .put("message", securityRejection)
                            ),
                            testResults = JSONArray(),
                            changedFiles = JSONArray(),
                            artifactManifest = JSONArray(),
                            retryable = false
                        )
                        ledger.cacheResult(task.idempotencyKey, rejected)
                        queue.publishResult(rejected, task.idempotencyKey)
                        activity.record(task.taskId, "failed", "Task rejected by execution security policy")
                        continue
                    }
                    // Publish the observable running state before recording that local
                    // Task work has started. A transport failure here is safe to retry and
                    // must not create a false interrupted-execution approval requirement.
                    val runningAt = Instant.now()
                    activity.record(task.taskId, "running", "Preparing approved local Task operation")
                    PeeLinkExecutionStart.begin(
                        publishRunning = {
                            queue.publishResult(
                                PeeLinkResult(
                                    taskId = task.taskId,
                                    status = PeeLinkStatus.RUNNING,
                                    startedAt = runningAt,
                                    completedAt = null,
                                    executionDurationMs = null,
                                    exitCode = null,
                                    structuredLogs = JSONArray(),
                                    errors = JSONArray(),
                                    testResults = JSONArray(),
                                    changedFiles = JSONArray(),
                                    artifactManifest = JSONArray(),
                                    retryable = true
                                )
                            )
                        },
                        recordAttempt = { ledger.recordExecutionAttempt(task.idempotencyKey) },
                        markExecutionStarted = { ledger.markExecutionStarted(task.idempotencyKey) },
                        clearPendingApproval = {
                            // Once the new execution journal is durable, the approval
                            // has authorized exactly this attempt and cannot be reused.
                            ledger.clearPendingApprovedRerun(task.idempotencyKey, task.taskId)
                        }
                    )
                    val taskExecutionResult = try {
                        executeTask(
                            task = task,
                            queue = queue,
                            deviceWorkspaceOperationsEnabled = allowRemoteWorkspaceOperations,
                            deviceInputDownloadsEnabled = allowInputDownloads
                        ) {
                            isStopped || !prefs.getBoolean("enabled", false) ||
                                (taskRequiresInputDownloads &&
                                    !prefs.getBoolean("allow_input_downloads", false)) ||
                                queue.isCancellationRequested(task.taskId)
                        }
                    } catch (transportFailure: PeeLinkInputTransportException) {
                        // Input downloads finish before project code or workspace operations.
                        // The materializer rolls back any partial local writes before this
                        // transport failure escapes, so it is safe to clear the start journal
                        // and let normal GitHub/IO retry handling resume the Task.
                        ledger.clearExecutionStarted(task.idempotencyKey)
                        ledger.rollbackExecutionAttempt(task.idempotencyKey)
                        throw transportFailure.original
                    }
                    taskExecutionResult.also {
                        // Cache execution output before any artifact or result network transfer.
                        ledger.cacheResult(task.idempotencyKey, it)
                        ledger.clearExecutionStarted(task.idempotencyKey)
                    }
                }
                if (executionResult.status == PeeLinkStatus.NEEDS_APPROVAL) {
                    // A cached interrupted execution is unresolved, not complete.
                    // Publish it without completing the idempotency key so an owner
                    // can later authorize a deliberate recovery path.
                    queue.publishResult(executionResult)
                    activity.record(
                        task.taskId,
                        "needs_approval",
                        "Execution outcome is ambiguous; owner review is required before any rerun"
                    )
                    continue
                }
                if (executionResult.status == PeeLinkStatus.CANCELLED) {
                    queue.publishResult(executionResult, task.idempotencyKey)
                    activity.record(task.taskId, "cancelled", "Task stopped after owner cancellation request")
                    continue
                }
                if (executionResult.status == PeeLinkStatus.FAILED && executionResult.retryable) {
                    val decision = PeeLinkRetryPolicy.decide(
                        task.retryPolicy,
                        ledger.executionAttempts(task.idempotencyKey),
                        retryableFailure = true,
                        now = Instant.now()
                    )
                    if (decision.shouldRetry) {
                        ledger.setRetryAt(task.idempotencyKey, decision.nextAttemptAt!!)
                        queue.publishResult(executionResult)
                        activity.record(task.taskId, "retry_wait", "Retry scheduled in " + decision.delaySeconds + "s")
                        continue
                    }
                    val terminal = executionResult.copy(retryable = false)
                    ledger.cacheResult(task.idempotencyKey, terminal)
                    queue.publishResult(terminal)
                    activity.record(task.taskId, "failed", "Retry stopped: " + decision.terminalReason)
                    continue
                }
                val result = uploadTaskArtifacts(
                    task,
                    queue,
                    executionResult,
                    prefs.getBoolean("allow_artifact_uploads", false),
                    onProgress = { progress ->
                        // Persist each successful artifact before attempting the next transfer.
                        ledger.cacheResult(task.idempotencyKey, progress)
                    }
                ).also {
                    ledger.cacheResult(task.idempotencyKey, it)
                }
                queue.publishResult(result, task.idempotencyKey)
                if (result.status == PeeLinkStatus.COMPLETED) {
                    completedTaskIdsThisCycle += task.taskId
                }
                activity.record(
                    task.taskId,
                    if (result.status == PeeLinkStatus.COMPLETED) "completed" else "failed",
                    if (result.status == PeeLinkStatus.COMPLETED) "Task finished successfully" else "Task finished with an execution error"
                )
            }
            val dependencyChainContinuationNeeded = PeeLinkTaskScheduler.hasNewlySatisfiedDependencies(
                dependencyReports.values,
                completedTaskIdsThisCycle
            )
            if ((continuationNeeded || dependencyChainContinuationNeeded) &&
                !isStopped && prefs.getBoolean("enabled", false)
            ) {
                PeeLinkQueueScheduler.scheduleContinuation(applicationContext)
            }
            val latestRetryWakeTimes = discoveredTasks.mapNotNull { task ->
                ledger.retryAt(task.idempotencyKey)?.let { task.taskId to it }
            }.toMap()
            PeeLinkTaskScheduler.earliestWakeAt(discoveredTasks, latestRetryWakeTimes, Instant.now())?.let {
                PeeLinkQueueScheduler.scheduleWakeAt(applicationContext, it)
            }
            ListenableWorker.Result.success()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: GitHubApiException) {
            val activity = PeeLinkQueueActivityStore(applicationContext)
            val retryAt = error.retryAt
            if (retryAt != null && retryAt.isAfter(Instant.now())) {
                PeeLinkQueueScheduler.scheduleWakeAt(applicationContext, retryAt)
                activity.record(
                    "github-rate-limit-0001",
                    "rate_limited",
                    "GitHub HTTP ${error.statusCode}; next queue check scheduled for $retryAt"
                )
                ListenableWorker.Result.success()
            } else {
                activity.record(
                    "github-api-error-0001",
                    "worker_error",
                    "GitHub API HTTP ${error.statusCode}; WorkManager will retry"
                )
                ListenableWorker.Result.retry()
            }
        } catch (error: Exception) {
            PeeLinkQueueActivityStore(applicationContext).record(
                "worker-error-0001",
                "worker_error",
                error.message ?: error::class.java.simpleName
            )
            ListenableWorker.Result.retry()
        }
        }
    }

    private fun isSupportedTask(
        task: PeeLinkTask,
        deviceWorkspaceOperationsEnabled: Boolean,
        devicePythonExecutionEnabled: Boolean,
        deviceInputDownloadsEnabled: Boolean
    ): Boolean = PeeLinkTaskSecurityPolicy.rejectionReason(
        task,
        deviceWorkspaceOperationsEnabled = deviceWorkspaceOperationsEnabled,
        devicePythonExecutionEnabled = devicePythonExecutionEnabled,
        deviceInputDownloadsEnabled = deviceInputDownloadsEnabled
    ) == null

    private suspend fun executeTask(
        task: PeeLinkTask,
        queue: PeeLinkGitHubQueueClient,
        deviceWorkspaceOperationsEnabled: Boolean,
        deviceInputDownloadsEnabled: Boolean,
        cancellationRequested: () -> Boolean
    ): PeeLinkResult {
        val started = Instant.now()
        val workspace = File(App.instance.filesDir, "pee-workspace")
        if (!workspace.exists()) workspace.mkdirs()
        require(workspace.isDirectory) { "Could not initialize the app-private PEE workspace directory" }
        val beforeSnapshot = try {
            WorkspaceSnapshot.capture(workspace)
        } catch (_: Exception) {
            null
        }
        if (task.operationType == "workspace" && !deviceWorkspaceOperationsEnabled) {
            return inputFailureResult(
                task, started, workspace, beforeSnapshot,
                "security_policy_rejection",
                "Remote workspace operations were disabled before input materialization"
            )
        }
        val manifestFiles = PeeLinkInputManifest.parse(task.inputManifest)
        if (task.operationType == "workspace" && beforeSnapshot == null) {
            return inputFailureResult(
                task, started, workspace, beforeSnapshot,
                "workspace_snapshot_error",
                "Could not snapshot the workspace before Task operations"
            )
        }
        if (manifestFiles.isNotEmpty() && beforeSnapshot == null) {
            return inputFailureResult(
                task, started, workspace, beforeSnapshot,
                "workspace_snapshot_error",
                "Could not snapshot the workspace before materializing Task inputs"
            )
        }
        try {
            if (manifestFiles.isEmpty()) JSONArray()
            else {
                check(deviceInputDownloadsEnabled) { "Task input downloads are disabled on this device" }
                check(task.permissionManifest.opt("allow_input_download") == true) {
                    "Task input download permission was not explicitly granted"
                }
                PeeLinkInputMaterializer.materialize(
                    workspace = workspace,
                    taskId = task.taskId,
                    files = manifestFiles,
                    download = { path, maxBytes -> queue.downloadInputFile(task.taskId, path, maxBytes) },
                    cancellationRequested = cancellationRequested
                )
            }
        } catch (error: Exception) {
            if (error is PeeLinkInputTransportException) throw error
            return inputFailureResult(
                task,
                started,
                workspace,
                beforeSnapshot,
                if (error is PeeLinkInputCancelledException) "cancelled" else "input_materialization_error",
                error.message ?: "Could not materialize Task inputs"
            )
        }
        if (task.operationType == "workspace") {
            return executeWorkspaceTask(task, started, workspace, beforeSnapshot!!, cancellationRequested)
        }

        val executionBudget = PeeLinkExecutionBudget(MAX_TASK_EXECUTION_MILLIS)
        val logs = JSONArray()
        val errors = JSONArray()
        if (beforeSnapshot == null) {
            errors.put(JSONObject().put("type", "snapshot_warning")
                .put("message", "Could not snapshot workspace before execution"))
        }
        var exitCode = 0
        var cancelled = false

        require(task.executionSteps.length() in 1..MAX_STEPS) {
            "run_python task must contain between 1 and $MAX_STEPS execution steps"
        }

        val bindBudgetMillis = executionBudget.remainingMillis()
        val executorSession = if (bindBudgetMillis > 0L) {
            kotlinx.coroutines.withTimeoutOrNull(bindBudgetMillis) {
                PeeExecutorClient.openSession(applicationContext)
            }
        } else null
        if (executorSession == null) {
            exitCode = TASK_TIMEOUT_EXIT_CODE
            errors.put(
                JSONObject().put("type", "task_timeout")
                    .put("message", "Task exceeded the ${MAX_TASK_EXECUTION_MILLIS / 60_000} minute total execution budget while starting the Python executor")
            )
        } else try {
            for (index in 0 until task.executionSteps.length()) {
                if (executionBudget.isExpired()) {
                    exitCode = TASK_TIMEOUT_EXIT_CODE
                    errors.put(
                        JSONObject().put("type", "task_timeout")
                            .put("message", "Task exceeded the ${MAX_TASK_EXECUTION_MILLIS / 60_000} minute total execution budget")
                    )
                    break
                }
                if (cancellationRequested()) {
                    cancelled = true
                    errors.put(JSONObject().put("type", "cancelled").put("message", "Owner requested Task cancellation"))
                    break
                }
                val step = task.executionSteps.getJSONObject(index)
                require(step.optString("type") == "run_python") {
                    "Unsupported execution step type"
                }
                val source = step.optString("source")
                require(source.isNotBlank() && source.toByteArray(Charsets.UTF_8).size <= MAX_SOURCE_BYTES) {
                    "Python source is empty or exceeds the 128 KiB task limit"
                }
                val remainingMillis = executionBudget.remainingMillis()
                if (remainingMillis <= 0L) {
                    exitCode = TASK_TIMEOUT_EXIT_CODE
                    errors.put(
                        JSONObject().put("type", "task_timeout")
                            .put("message", "Task exceeded the ${MAX_TASK_EXECUTION_MILLIS / 60_000} minute total execution budget")
                    )
                    break
                }
                val wholeSecondsRemaining = remainingMillis / 1_000L
                if (wholeSecondsRemaining < 1L) {
                    exitCode = TASK_TIMEOUT_EXIT_CODE
                    errors.put(
                        JSONObject().put("type", "task_timeout")
                            .put("message", "Task has less than one second remaining in its total execution budget")
                    )
                    break
                }
                val stepTimeoutSeconds = wholeSecondsRemaining
                    .coerceAtMost(MAX_STEP_TIMEOUT_SECONDS.toLong())
                    .toInt()
                val response = kotlinx.coroutines.withTimeoutOrNull(remainingMillis) {
                    JSONObject(
                        executorSession.execute(
                            source,
                            timeoutSeconds = stepTimeoutSeconds,
                            hardDeadlineMillis = remainingMillis
                        )
                    )
                }
                if (response == null || executionBudget.isExpired()) {
                    exitCode = TASK_TIMEOUT_EXIT_CODE
                    errors.put(
                        JSONObject().put("type", "task_timeout")
                            .put("message", "Task exceeded the ${MAX_TASK_EXECUTION_MILLIS / 60_000} minute total execution budget; active Python execution was interrupted")
                    )
                    break
                }
                val stdout = response.optString("stdout")
                val stderr = response.optString("stderr")
                if (stdout.isNotBlank()) logs.put(JSONObject().put("step", index).put("stream", "stdout").put("text", stdout.take(MAX_LOG_CHARS)))
                if (stderr.isNotBlank()) logs.put(JSONObject().put("step", index).put("stream", "stderr").put("text", stderr.take(MAX_LOG_CHARS)))
                if (response.optBoolean("output_truncated", false)) {
                    errors.put(
                        JSONObject().put("type", "output_truncated")
                            .put("step", index)
                            .put("message", "Captured task output exceeded the 64 KiB per-stream limit and was truncated")
                    )
                }
                if (cancellationRequested()) {
                    cancelled = true
                    errors.put(JSONObject().put("type", "cancelled").put("message", "Owner requested Task cancellation"))
                    break
                }
                if (executionBudget.isExpired()) {
                    exitCode = TASK_TIMEOUT_EXIT_CODE
                    errors.put(
                        JSONObject().put("type", "task_timeout")
                            .put("message", "Task exceeded the ${MAX_TASK_EXECUTION_MILLIS / 60_000} minute total execution budget")
                    )
                    break
                }
                if (response.optInt("exit_code", 1) != 0) {
                    exitCode = response.optInt("exit_code", 1)
                    val error = response.optJSONObject("error") ?: JSONObject().put("message", "Python task failed")
                    errors.put(error.put("step", index))
                    break
                }
            }
        } finally {
            executorSession.close()
        }

        val afterSnapshot = try {
            WorkspaceSnapshot.capture(workspace)
        } catch (error: Exception) {
            errors.put(JSONObject().put("type", "snapshot_warning").put("message", error.message ?: "Could not snapshot workspace after execution"))
            null
        }
        if (!cancelled && exitCode == 0 && cancellationRequested()) {
            cancelled = true
            errors.put(JSONObject().put("type", "cancelled").put("message", "Owner requested Task cancellation during workspace finalization"))
        } else if (!cancelled && exitCode == 0 && executionBudget.isExpired()) {
            exitCode = TASK_TIMEOUT_EXIT_CODE
            errors.put(
                JSONObject().put("type", "task_timeout")
                    .put("message", "Task exceeded the ${MAX_TASK_EXECUTION_MILLIS / 60_000} minute total execution budget during workspace finalization")
            )
        }
        val changedFiles = if (beforeSnapshot != null && afterSnapshot != null) {
            afterSnapshot.changesFrom(beforeSnapshot)
        } else JSONArray()
        val artifactManifest = JSONArray()

        val completed = Instant.now()
        val retryCodes = task.retryPolicy.optJSONArray("retry_on_exit_codes") ?: JSONArray()
        val retryableFailure = exitCode != 0 && (0 until retryCodes.length()).any {
            retryCodes.optInt(it, -1) == exitCode
        }
        return PeeLinkResult(
            taskId = task.taskId,
            status = when {
                cancelled -> PeeLinkStatus.CANCELLED
                exitCode == 0 -> PeeLinkStatus.COMPLETED
                else -> PeeLinkStatus.FAILED
            },
            startedAt = started,
            completedAt = completed,
            executionDurationMs = (completed.toEpochMilli() - started.toEpochMilli()).coerceAtLeast(0),
            exitCode = exitCode,
            structuredLogs = logs,
            errors = errors,
            testResults = JSONArray(),
            changedFiles = changedFiles,
            artifactManifest = artifactManifest,
            retryable = retryableFailure && !cancelled
        )
    }

    private fun executeWorkspaceTask(
        task: PeeLinkTask,
        started: Instant,
        workspace: File,
        beforeSnapshot: WorkspaceSnapshot,
        cancellationRequested: () -> Boolean
    ): PeeLinkResult {
        val operationResult = PeeLinkWorkspaceOperationExecutor.execute(
            workspace = workspace,
            steps = task.executionSteps,
            permissions = task.permissionManifest,
            cancellationRequested = cancellationRequested
        )
        val errors = JSONArray(operationResult.errors.toString())
        var exitCode = if (operationResult.timedOut) {
            PeeLinkWorkspaceOperationExecutor.TASK_TIMEOUT_EXIT_CODE
        } else operationResult.exitCode
        var cancelled = operationResult.cancelled || cancellationRequested()
        val afterSnapshot = try {
            WorkspaceSnapshot.capture(workspace)
        } catch (error: Exception) {
            exitCode = 1
            errors.put(
                JSONObject().put("type", "workspace_snapshot_error")
                    .put("message", error.message ?: "Could not snapshot workspace after operation")
            )
            null
        }
        if (cancelled && errors.length() == 0) {
            errors.put(JSONObject().put("type", "cancelled")
                .put("message", "Owner requested Task cancellation"))
        }
        val completed = Instant.now()
        return PeeLinkResult(
            taskId = task.taskId,
            status = when {
                cancelled -> PeeLinkStatus.CANCELLED
                exitCode == 0 -> PeeLinkStatus.COMPLETED
                else -> PeeLinkStatus.FAILED
            },
            startedAt = started,
            completedAt = completed,
            executionDurationMs = (completed.toEpochMilli() - started.toEpochMilli()).coerceAtLeast(0),
            exitCode = if (cancelled) null else exitCode,
            structuredLogs = operationResult.structuredLogs,
            errors = errors,
            testResults = JSONArray(),
            changedFiles = if (afterSnapshot != null) afterSnapshot.changesFrom(beforeSnapshot) else JSONArray(),
            artifactManifest = JSONArray(),
            retryable = false
        )
    }

    /**
     * Uploads only exact paths requested by the Task, and only when both the
     * device owner and the Task independently grant artifact-transfer permission.
     * Network failures propagate so WorkManager retries from the cached execution
     * Result rather than executing the Python source again.
     */
    private fun inputFailureResult(
        task: PeeLinkTask,
        started: Instant,
        workspace: File,
        beforeSnapshot: WorkspaceSnapshot?,
        errorType: String,
        message: String
    ): PeeLinkResult {
        val cancelled = errorType == "cancelled"
        val afterSnapshot = runCatching { WorkspaceSnapshot.capture(workspace) }.getOrNull()
        val completed = Instant.now()
        return PeeLinkResult(
            taskId = task.taskId,
            status = if (cancelled) PeeLinkStatus.CANCELLED else PeeLinkStatus.FAILED,
            startedAt = started,
            completedAt = completed,
            executionDurationMs = (completed.toEpochMilli() - started.toEpochMilli()).coerceAtLeast(0),
            exitCode = if (cancelled) null else 1,
            structuredLogs = JSONArray(),
            errors = JSONArray().put(JSONObject()
                .put("type", errorType)
                .put("message", message.take(500))),
            testResults = JSONArray(),
            changedFiles = if (beforeSnapshot != null && afterSnapshot != null) {
                afterSnapshot.changesFrom(beforeSnapshot)
            } else JSONArray(),
            artifactManifest = JSONArray(),
            retryable = false
        )
    }

    private fun uploadTaskArtifacts(
        task: PeeLinkTask,
        queue: PeeLinkGitHubQueueClient,
        executionResult: PeeLinkResult,
        deviceArtifactUploadsEnabled: Boolean,
        onProgress: (PeeLinkResult) -> Unit = {}
    ): PeeLinkResult {
        if (!deviceArtifactUploadsEnabled ||
            !task.permissionManifest.optBoolean("allow_artifact_upload", false)
        ) return executionResult

        val allowlist = task.outputRequirements.optJSONArray("include_paths") ?: JSONArray()
        val progress = PeeLinkArtifactUploadProgress(executionResult, onProgress)
        if (allowlist.length() > MAX_ARTIFACT_PATHS) {
            progress.recordError(
                JSONObject().put("type", "artifact_policy_error")
                    .put("message", "Task requested more than $MAX_ARTIFACT_PATHS output paths")
            )
            return progress.result()
        }

        val changedEntries = (0 until executionResult.changedFiles.length()).mapNotNull { index ->
            executionResult.changedFiles.optJSONObject(index)
        }.filter { it.optString("change") == "added" || it.optString("change") == "modified" }
            .associateBy { it.optString("path") }
        val alreadyPublished = progress.result().artifactManifest.let { currentManifest ->
            (0 until currentManifest.length()).mapNotNull { index ->
                currentManifest.optJSONObject(index)
            }.associate { it.optString("path") to it.optString("sha256") }
        }

        // Include artifacts uploaded by earlier attempts in the Task-wide byte budget.
        var uploadedBytes = progress.uploadedBytes()
        val workspace = File(App.instance.filesDir, "pee-workspace")
        for (path in (0 until allowlist.length()).map { allowlist.optString(it) }.distinct()) {
            val changed = changedEntries[path] ?: continue
            try {
                WorkspaceSnapshot.validateRelativePath(path)
                val bytes = WorkspaceSnapshot.readForUpload(
                    workspace,
                    path,
                    PeeLinkGitHubQueueClient.MAX_ARTIFACT_BYTES
                )
                val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it) }
                require(digest == changed.optString("sha256")) {
                    "Output file changed after the workspace snapshot; refusing upload"
                }
                if (alreadyPublished[path] == digest) continue
                require(uploadedBytes + bytes.size <= MAX_ARTIFACT_TOTAL_BYTES) {
                    "Task artifact output exceeds the 2 MiB total upload limit"
                }
                val uploaded = queue.uploadArtifact(task.taskId, path, bytes)
                progress.recordArtifact(uploaded)
                uploadedBytes += bytes.size
            } catch (error: IllegalArgumentException) {
                progress.recordError(
                    JSONObject()
                        .put("type", "artifact_policy_error")
                        .put("path", path.take(240))
                        .put("message", (error.message ?: "Output rejected").take(240))
                )
            }
        }
        return progress.result()
    }

    companion object {
        private val processMutex = Mutex()
        private const val MAX_TASKS_PER_CYCLE = 3
        private const val MAX_STEPS = 10
        private const val MAX_SOURCE_BYTES = 128 * 1024
        private const val MAX_STEP_TIMEOUT_SECONDS = 120
        // Keep task execution comfortably below WorkManager's ten-minute worker limit.
        private const val MAX_TASK_EXECUTION_MILLIS = 7 * 60 * 1_000L
        private const val TASK_TIMEOUT_EXIT_CODE = 124
        private const val MAX_LOG_CHARS = 32 * 1024
        private const val MAX_ARTIFACT_TOTAL_BYTES = 2 * 1024 * 1024
        private const val MAX_ARTIFACT_PATHS = 20
    }
}

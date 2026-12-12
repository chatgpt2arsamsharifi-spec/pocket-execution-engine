package com.pocketexecutionengine.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.FileOutputStream
import java.time.Duration
import java.time.Instant
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun GitHubBuildPanel(
    connected: Boolean,
    clientId: String,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tokenStore = remember(context) { GitHubTokenStore(context) }
    var repositories by remember { mutableStateOf<List<GitHubRepository>>(emptyList()) }
    var branches by remember { mutableStateOf<List<GitHubBranch>>(emptyList()) }
    var selectedRepository by remember { mutableStateOf<GitHubRepository?>(null) }
    var selectedBranch by remember { mutableStateOf<GitHubBranch?>(null) }
    var loading by remember { mutableStateOf(false) }
    var showRepositories by remember { mutableStateOf(false) }
    var showBranches by remember { mutableStateOf(false) }
    var showSyncWarning by remember { mutableStateOf(false) }
    var showEmergencyStopConfirmation by remember { mutableStateOf(false) }
    var showRerunApprovalConfirmation by remember { mutableStateOf(false) }
    var approvingRerun by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var inspectingKotlin by remember { mutableStateOf(false) }
    var kotlinReport by remember { mutableStateOf<KotlinProjectReport?>(null) }
    var buildJob by remember { mutableStateOf<Job?>(null) }
    var selectedBuildOperation by remember { mutableStateOf(BuildOperation.BUILD_AND_TEST) }
    val bridgePreferences = remember(context) {
        context.getSharedPreferences(PeeLinkQueueScheduler.PREFS, android.content.Context.MODE_PRIVATE)
    }
    var allowRemotePython by remember {
        mutableStateOf(bridgePreferences.getBoolean("allow_remote_python", false))
    }
    var allowArtifactUploads by remember {
        mutableStateOf(bridgePreferences.getBoolean("allow_artifact_uploads", false))
    }
    var allowRemoteWorkspaceOperations by remember {
        mutableStateOf(bridgePreferences.getBoolean("allow_remote_workspace_operations", false))
    }
    var allowInputDownloads by remember {
        mutableStateOf(bridgePreferences.getBoolean("allow_input_downloads", false))
    }
    var bridgeEnabled by remember {
        mutableStateOf(bridgePreferences.getBoolean("enabled", false))
    }
    var queueActivity by remember { mutableStateOf<List<PeeLinkQueueActivity>>(emptyList()) }
    var recoveryReviews by remember { mutableStateOf<List<PeeLinkRecoveryReview>>(emptyList()) }
    var recoveryActionAudit by remember { mutableStateOf<List<PeeLinkRecoveryActionAuditEntry>>(emptyList()) }
    var recoveryActionQueue by remember { mutableStateOf<List<PeeLinkRecoveryActionQueueEntry>>(emptyList()) }
    var recoveryActionQueueFilter by remember { mutableStateOf(PeeLinkRecoveryActionQueueFilter.ALL) }
    var recoveryActionQueueSearch by remember { mutableStateOf("") }
    var selectedRecoveryActionId by remember { mutableStateOf<String?>(null) }
    var reconcilingRecoveryActionId by remember { mutableStateOf<String?>(null) }
    var recoveryCenterFilter by remember { mutableStateOf(PeeLinkRecoveryCenterFilter.ALL) }
    var recoveryCenterSearch by remember { mutableStateOf("") }
    var taskGraph by remember { mutableStateOf<PeeLinkTaskGraphSnapshot?>(null) }
    var selectedGraphTaskId by remember { mutableStateOf<String?>(null) }
    var graphSearchQuery by remember { mutableStateOf("") }
    var graphFilter by remember { mutableStateOf(PeeLinkTaskGraphFilter.ALL) }
    var dashboardClock by remember { mutableStateOf(Instant.now()) }
    var resultTaskId by remember { mutableStateOf("") }
    var fetchedResult by remember { mutableStateOf<PeeLinkResult?>(null) }
    var fetchingResult by remember { mutableStateOf(false) }
    var artifactDownloadStatus by remember { mutableStateOf("") }
    var buildStatus by remember { mutableStateOf("Select a repository to inspect its branches.") }

    LaunchedEffect(context) {
        val activityStore = PeeLinkQueueActivityStore(context)
        val graphStore = PeeLinkTaskGraphStore(context)
        val recoveryReviewStore = PeeLinkRecoveryReviewStore(context)
        val recoveryAuditStore = PeeLinkRecoveryActionAuditStore(context)
        val recoveryActionQueueStore = PeeLinkRecoveryActionQueueStore(context)
        while (true) {
            queueActivity = withContext(Dispatchers.IO) { activityStore.recent() }
            taskGraph = withContext(Dispatchers.IO) { graphStore.read() }
            recoveryReviews = withContext(Dispatchers.IO) { recoveryReviewStore.read() }
            recoveryActionAudit = withContext(Dispatchers.IO) { recoveryAuditStore.read() }
            recoveryActionQueue = withContext(Dispatchers.IO) { recoveryActionQueueStore.read() }
            dashboardClock = Instant.now()
            if (selectedGraphTaskId != null &&
                taskGraph?.nodes?.none { it.taskId == selectedGraphTaskId } == true
            ) {
                selectedGraphTaskId = null
            }
            delay(3000)
        }
    }

    fun client(): GitHubActionsClient {
        val provider = GitHubAccessTokenProvider(
            clientIdProvider = { clientId },
            credentials = AndroidGitHubCredentialRepository(tokenStore)
        )
        return GitHubActionsClient({ provider() })
    }

    if (showSyncWarning) {
        AlertDialog(
            onDismissRequest = { showSyncWarning = false },
            title = { Text("Publish workspace to GitHub?") },
            text = {
                Text(
                    "Eligible files from the PEE workspace will be committed to the selected branch. " +
                        "Common build folders and credential-like filenames are excluded, but this is not a secret scanner. " +
                        "Review your workspace before publishing. Existing remote files are preserved and are not deleted."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSyncWarning = false
                        val repository = selectedRepository
                        val branch = selectedBranch
                        if (repository != null && branch != null) {
                            syncing = true
                            scope.launch {
                                try {
                                    val provider = GitHubAccessTokenProvider(
                                        clientIdProvider = { clientId },
                                        credentials = AndroidGitHubCredentialRepository(tokenStore)
                                    )
                                    val result = withContext(Dispatchers.IO) {
                                        GitHubWorkspacePublisher({ provider() }).publish(
                                            File(App.instance.filesDir, "pee-workspace"),
                                            repository.fullName,
                                            branch.name
                                        )
                                    }
                                    buildStatus =
                                        "Workspace published: ${result.fileCount} files, ${result.totalBytes} bytes\n" +
                                            "Commit: ${result.commitSha}"
                                    onStatus(buildStatus)
                                } catch (error: Exception) {
                                    buildStatus = "Workspace publish failed: ${error.message ?: error::class.java.simpleName}"
                                    onStatus(buildStatus)
                                } finally {
                                    syncing = false
                                }
                            }
                        }
                    },
                    enabled = !syncing && buildJob == null
                ) { Text("Publish workspace") }
            },
            dismissButton = {
                TextButton(onClick = { showSyncWarning = false }) { Text("Cancel") }
            }
        )
    }

    if (showRerunApprovalConfirmation) {
        AlertDialog(
            onDismissRequest = {
                if (!approvingRerun) {
                    selectedRecoveryActionId?.let { actionId ->
                        recoveryActionQueue = PeeLinkRecoveryActionQueueStore(context).transition(
                            actionId, PeeLinkRecoveryActionStatus.CANCELLED,
                            detail = "Owner dismissed the confirmation dialog"
                        )
                    }
                    selectedRecoveryActionId = null
                    showRerunApprovalConfirmation = false
                }
            },
            title = { Text("Approve one rerun?") },
            text = {
                Text(
                    "Only approve after reviewing the workspace and any side effects from the interrupted attempt. " +
                        "This creates a one-time GitHub approval that PEE consumes before executing again. " +
                        "If the app stops after consuming the approval but before safely starting, a new approval will be required."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !approvingRerun,
                    onClick = {
                        val queuedAction = recoveryActionQueue.firstOrNull { it.actionId == selectedRecoveryActionId }
                        val taskId = queuedAction?.taskId
                        // Approvals must target the exact repository/branch configured
                        // for the background queue, not merely the current picker.
                        val repository = bridgePreferences.getString("repository", null)
                        val branch = bridgePreferences.getString("branch", null)
                        if (taskId != null && repository != null && branch != null) {
                            approvingRerun = true
                            scope.launch {
                                try {
                                    val provider = GitHubAccessTokenProvider(
                                        clientIdProvider = { clientId },
                                        credentials = AndroidGitHubCredentialRepository(tokenStore)
                                    )
                                    val approvalId = withContext(Dispatchers.IO) {
                                        PeeLinkGitHubQueueClient(
                                            repository = repository,
                                            branch = branch,
                                            tokenProvider = { provider() },
                                            ledger = SharedPreferencesPeeLinkTaskLedger(
                                                context.getSharedPreferences(
                                                    "pee_link_task_ledger",
                                                    android.content.Context.MODE_PRIVATE
                                                )
                                            )
                                        ).createRerunApproval(taskId, queuedAction!!.actionId)
                                    }
                                    recoveryActionQueue = withContext(Dispatchers.IO) {
                                        PeeLinkRecoveryActionQueueStore(context).transition(
                                            queuedAction!!.actionId,
                                            PeeLinkRecoveryActionStatus.APPROVED,
                                            detail = "GitHub accepted the one-time approval marker"
                                        )
                                    }
                                    val auditWarning = runCatching {
                                        recoveryActionAudit = withContext(Dispatchers.IO) {
                                            PeeLinkRecoveryActionAuditStore(context)
                                                .recordApproval(taskId, approvalId)
                                        }
                                    }.exceptionOrNull()?.let {
                                        " Local audit could not be saved: ${it.message ?: it::class.java.simpleName}."
                                    }.orEmpty()
                                    showRerunApprovalConfirmation = false
                                    selectedRecoveryActionId = null
                                    if (bridgeEnabled) {
                                        PeeLinkQueueScheduler.checkNow(context)
                                        buildStatus = "One-time rerun approval recorded ($approvalId). PEE will consume it on the next queue check.$auditWarning"
                                    } else {
                                        buildStatus = "One-time rerun approval recorded ($approvalId). Enable PEE Link queue to process it.$auditWarning"
                                    }
                                    onStatus(buildStatus)
                                } catch (cancelled: CancellationException) {
                                    val actionId = queuedAction?.actionId
                                    if (actionId != null) {
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                PeeLinkRecoveryActionQueueStore(context).transition(
                                                    actionId,
                                                    PeeLinkRecoveryActionStatus.OUTCOME_UNKNOWN,
                                                    detail = "Approval submission was cancelled; inspect the GitHub control marker"
                                                )
                                            }
                                        }
                                    }
                                    throw cancelled
                                } catch (error: Exception) {
                                    val actionId = queuedAction?.actionId
                                    if (actionId != null) {
                                        recoveryActionQueue = runCatching {
                                            withContext(Dispatchers.IO) {
                                                PeeLinkRecoveryActionQueueStore(context).transition(
                                                    actionId,
                                                    PeeLinkRecoveryActionStatus.OUTCOME_UNKNOWN,
                                                    detail = "Approval submission needs reconciliation: ${error.message ?: error::class.java.simpleName}"
                                                )
                                            }
                                        }.getOrElse { recoveryActionQueue }
                                    }
                                    buildStatus = "Could not confirm rerun approval. Check the GitHub control marker before retrying: ${error.message ?: error::class.java.simpleName}"
                                    onStatus(buildStatus)
                                } finally {
                                    approvingRerun = false
                                }
                            }
                        } else {
                            buildStatus = "Enable the PEE Link queue and select its repository and branch before submitting an approval."
                            onStatus(buildStatus)
                        }
                    }
                ) { Text(if (approvingRerun) "Recording approval…" else "Approve one rerun") }
            },
            dismissButton = {
                TextButton(
                    enabled = !approvingRerun,
                    onClick = {
                        selectedRecoveryActionId?.let { actionId ->
                            recoveryActionQueue = PeeLinkRecoveryActionQueueStore(context).transition(
                                actionId, PeeLinkRecoveryActionStatus.CANCELLED,
                                detail = "Owner cancelled before submitting approval"
                            )
                        }
                        selectedRecoveryActionId = null
                        showRerunApprovalConfirmation = false
                    }
                ) { Text("Cancel") }
            }
        )
    }

    if (showEmergencyStopConfirmation) {
        AlertDialog(
            onDismissRequest = { showEmergencyStopConfirmation = false },
            title = { Text("Emergency stop PEE Link?") },
            text = {
                Text(
                    "This disables automatic polling and cancels queued, delayed-retry, and active PEE Link worker jobs on this device. " +
                        "An executing Python step is terminated through the dedicated executor process when cancellation is delivered. " +
                        "External side effects that already happened cannot be rolled back."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showEmergencyStopConfirmation = false
                    PeeLinkQueueScheduler.emergencyStop(context)
                    bridgeEnabled = false
                    buildStatus = "EMERGENCY STOP: PEE Link polling and worker jobs were cancelled on this device."
                    onStatus(buildStatus)
                }) { Text("Stop all PEE Link work") }
            },
            dismissButton = {
                TextButton(onClick = { showEmergencyStopConfirmation = false }) { Text("Keep running") }
            }
        )
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Repository and build worker", style = MaterialTheme.typography.titleMedium)
            Text(
                "GitHub is used to select a repository revision and request builds. Sync the local workspace to the selected branch before dispatching if the build should include uncommitted PEE changes.",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(
                onClick = {
                    inspectingKotlin = true
                    scope.launch {
                        try {
                            val report = withContext(Dispatchers.IO) {
                                KotlinProjectInspector.inspect(File(App.instance.filesDir, "pee-workspace"))
                            }
                            kotlinReport = report
                            buildStatus = buildString {
                                append(if (report.isAndroidProject) "Android/Kotlin project detected" else if (report.isGradleProject) "Gradle/Kotlin project detected" else "Project inspected")
                                append("\nKotlin source files: ${report.kotlinSourceFiles.size}")
                                append("\nKotlin test files: ${report.kotlinTestFiles.size}")
                                append("\nGradle Kotlin DSL files: ${report.gradleKotlinDslFiles.size}")
                                append("\nSource lines: ${report.sourceLineCount}")
                                report.diagnostics.take(5).forEach { append("\n• ").append(it) }
                            }
                            onStatus(buildStatus)
                        } catch (error: Exception) {
                            buildStatus = "Kotlin project inspection failed: ${error.message ?: error::class.java.simpleName}"
                            onStatus(buildStatus)
                        } finally {
                            inspectingKotlin = false
                        }
                    }
                },
                enabled = !inspectingKotlin && !syncing && buildJob == null
            ) { Text(if (inspectingKotlin) "Inspecting Kotlin project…" else "Inspect Kotlin / Android project") }
            kotlinReport?.let { report ->
                Text(
                    "Local inspection: ${if (report.isAndroidProject) "Android" else if (report.isGradleProject) "Gradle" else "generic"} · " +
                        "${report.kotlinSourceFiles.size} Kotlin sources · ${report.kotlinTestFiles.size} tests · " +
                        "${report.gradleKotlinDslFiles.size} Gradle Kotlin DSL files",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Text("Build mode", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    BuildOperation.BUILD_APK to "APK",
                    BuildOperation.RUN_TESTS to "Tests",
                    BuildOperation.BUILD_AND_TEST to "Build + tests"
                ).forEach { (operation, label) ->
                    OutlinedButton(
                        onClick = { selectedBuildOperation = operation },
                        enabled = buildJob == null && !loading && !syncing
                    ) {
                        Text(if (selectedBuildOperation == operation) "✓ $label" else label)
                    }
                }
            }
            Button(
                onClick = {
                    loading = true
                    scope.launch {
                        try {
                            val found = withContext(Dispatchers.IO) { client().listAccessibleRepositories() }
                            repositories = found
                            showRepositories = false
                            showBranches = false
                            if (selectedRepository == null) {
                                selectedRepository = found.firstOrNull {
                                    it.fullName.equals("minabeygani3-cmd/pocket-execution-engine", ignoreCase = true)
                                } ?: found.firstOrNull()
                            }
                            buildStatus = "Loaded ${found.size} repositories (GitHub API first page, up to 100)."
                            selectedRepository?.let { repo ->
                                val foundBranches = withContext(Dispatchers.IO) { client().listBranches(repo.fullName) }
                                branches = foundBranches
                                selectedBranch = foundBranches.firstOrNull { it.name == repo.defaultBranch }
                                    ?: foundBranches.firstOrNull()
                            }
                        } catch (error: Exception) {
                            buildStatus = "Repository discovery failed: ${error.message ?: error::class.java.simpleName}"
                        } finally {
                            loading = false
                        }
                    }
                },
                enabled = connected && !loading && buildJob == null && clientId.isNotBlank()
            ) { Text(if (loading) "Loading repositories…" else "Load repositories") }

            if (repositories.isNotEmpty()) {
                OutlinedButton(
                    onClick = { showRepositories = !showRepositories },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !loading && buildJob == null
                ) { Text(if (showRepositories) "Hide repositories" else "Choose repository (${repositories.size} loaded)") }
                if (showRepositories) LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 160.dp)) {
                    items(repositories, key = { it.fullName }) { repository ->
                        OutlinedButton(
                            onClick = {
                                selectedRepository = repository
                                showRepositories = false
                                showBranches = true
                                selectedBranch = null
                                branches = emptyList()
                                loading = true
                                scope.launch {
                                    try {
                                        val found = withContext(Dispatchers.IO) {
                                            client().listBranches(repository.fullName)
                                        }
                                        branches = found
                                        selectedBranch = found.firstOrNull { it.name == repository.defaultBranch }
                                            ?: found.firstOrNull()
                                        buildStatus = "Loaded ${found.size} branches for ${repository.fullName} (first page, up to 100)."
                                    } catch (error: Exception) {
                                        buildStatus = "Branch discovery failed: ${error.message ?: error::class.java.simpleName}"
                                    } finally {
                                        loading = false
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !loading && buildJob == null
                        ) {
                            Text(
                                (if (selectedRepository?.fullName == repository.fullName) "✓ " else "") +
                                    repository.fullName + if (repository.isPrivate) " · private" else " · public"
                            )
                        }
                    }
                }
            }

            if (branches.isNotEmpty()) {
                OutlinedButton(
                    onClick = { showBranches = !showBranches },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !loading && buildJob == null
                ) { Text(if (showBranches) "Hide branches" else "Choose branch (${branches.size} loaded)") }
                if (showBranches) LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 120.dp)) {
                    items(branches, key = { it.name }) { branch ->
                        OutlinedButton(
                            onClick = { selectedBranch = branch },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = buildJob == null
                        ) {
                            Text(
                                (if (selectedBranch?.name == branch.name) "✓ " else "") + branch.name
                            )
                        }
                    }
                }
            }

            Text(
                "Selected: ${selectedRepository?.fullName ?: "none"} / ${selectedBranch?.name ?: "no branch"}",
                style = MaterialTheme.typography.bodySmall
            )

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("PEE Link automatic task queue", style = MaterialTheme.typography.titleSmall)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(
                            checked = allowRemotePython,
                            onCheckedChange = { enabled ->
                                allowRemotePython = enabled
                                bridgePreferences.edit().putBoolean("allow_remote_python", enabled).commit()
                                if (!enabled && !allowRemoteWorkspaceOperations && bridgeEnabled) {
                                    PeeLinkQueueScheduler.disable(context)
                                    bridgeEnabled = false
                                    buildStatus = "Automatic queue paused because no remote execution capability remains enabled."
                                }
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow remote Python execution")
                            Text(
                                "Only enable for tasks from a repository you trust. Python runs with PEE app permissions and is not an OS sandbox.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(
                            checked = allowRemoteWorkspaceOperations,
                            onCheckedChange = { enabled ->
                                allowRemoteWorkspaceOperations = enabled
                                bridgePreferences.edit()
                                    .putBoolean("allow_remote_workspace_operations", enabled)
                                    .commit()
                                if (!enabled && !allowRemotePython && bridgeEnabled) {
                                    PeeLinkQueueScheduler.disable(context)
                                    bridgeEnabled = false
                                    buildStatus = "Automatic queue paused because no remote execution capability remains enabled."
                                }
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow remote workspace file operations")
                            Text(
                                "Off by default. Allows explicitly authorized Tasks to list, read, and write files only inside the app-private PEE workspace. Read/write permissions are checked per Task, overwrites require an explicit flag, and deletion is not supported.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(
                            checked = allowInputDownloads,
                            onCheckedChange = { enabled ->
                                allowInputDownloads = enabled
                                bridgePreferences.edit().putBoolean("allow_input_downloads", enabled).commit()
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow Task input downloads")
                            Text(
                                "Off by default. Downloads are limited to files under bridge/v1/inputs/{task_id}/, verified against the Task's size and SHA-256, capped at 10 files / 5 MiB total, and never overwrite existing workspace files.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(
                            checked = allowArtifactUploads,
                            onCheckedChange = { enabled ->
                                allowArtifactUploads = enabled
                                bridgePreferences.edit().putBoolean("allow_artifact_uploads", enabled).commit()
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow task artifact uploads")
                            Text(
                                "Off by default. Uploads require this device setting, task permission_manifest.allow_artifact_upload=true, and exact output_requirements.include_paths entries.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    Text(
                        if (bridgeEnabled) "Automatic polling enabled · WorkManager checks about every 15 minutes when network is available."
                        else "Automatic polling is off.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    taskGraph?.let { graph ->
                        val snapshotAgeSeconds = Duration.between(graph.capturedAt, dashboardClock)
                            .seconds.coerceAtLeast(0)
                        val snapshotIsStale = snapshotAgeSeconds > 30 * 60
                        val readyCount = graph.nodes.count { it.state == PeeLinkGraphState.READY }
                        val waitingCount = graph.nodes.count { it.state == PeeLinkGraphState.WAITING }
                        val blockedCount = graph.nodes.count {
                            it.state == PeeLinkGraphState.BLOCKED || it.state == PeeLinkGraphState.CYCLIC
                        }
                        val scheduledCount = graph.nodes.count { it.state == PeeLinkGraphState.SCHEDULED }
                        val permissionWaitCount = graph.nodes.count { it.state == PeeLinkGraphState.PERMISSION_WAIT }
                        Text("Task dependency dashboard", style = MaterialTheme.typography.labelLarge)
                        OutlinedButton(
                            onClick = {
                                try {
                                    val report = PeeLinkTaskDiagnosticsReport.build(
                                        taskGraph,
                                        queueActivity,
                                        Instant.now()
                                    ).toString(2)
                                    val clipboard = context.getSystemService(
                                        android.content.ClipboardManager::class.java
                                    )
                                    clipboard?.setPrimaryClip(
                                        android.content.ClipData.newPlainText(
                                            "PEE Task diagnostics",
                                            report
                                        )
                                    )
                                    artifactDownloadStatus = if (clipboard != null) {
                                        "Privacy-preserving Task diagnostics copied to clipboard."
                                    } else {
                                        "Clipboard service is unavailable."
                                    }
                                } catch (error: Exception) {
                                    artifactDownloadStatus =
                                        "Could not create diagnostics: ${error.message ?: error::class.java.simpleName}"
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Copy privacy-safe diagnostics")
                        }
                        Text(
                            "Copies Task IDs, states, dependency metadata and recent lifecycle timestamps only. " +
                                "Task source, input contents, Result payloads, activity details, credentials and local paths are excluded.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (artifactDownloadStatus.isNotBlank()) {
                            Text(artifactDownloadStatus, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(
                            "${graph.totalTaskCount} Tasks · $readyCount ready · $waitingCount waiting · " +
                                "$blockedCount blocked/cyclic · $scheduledCount scheduled · $permissionWaitCount permission-wait (visible nodes)",
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (graph.omittedTaskCount > 0) {
                            Text(
                                "${graph.omittedTaskCount} additional Tasks omitted from this local view (display limit: ${PeeLinkTaskGraphProjection.MAX_NODES}).",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        OutlinedTextField(
                            value = graphSearchQuery,
                            onValueChange = { graphSearchQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Search Task ID, operation, or dependency") },
                            singleLine = true
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                PeeLinkTaskGraphFilter.ALL to "All",
                                PeeLinkTaskGraphFilter.NEEDS_ATTENTION to "Needs attention",
                                PeeLinkTaskGraphFilter.READY to "Ready",
                                PeeLinkTaskGraphFilter.WAITING to "Waiting",
                                PeeLinkTaskGraphFilter.SCHEDULED to "Scheduled"
                            ).forEach { (filter, label) ->
                                FilterChip(
                                    selected = graphFilter == filter,
                                    onClick = { graphFilter = filter },
                                    label = { Text(label) }
                                )
                            }
                        }
                        val visibleGraphNodes = PeeLinkTaskGraphSearch.filter(
                            graph.nodes,
                            graphSearchQuery,
                            graphFilter
                        )
                        Text(
                            "${visibleGraphNodes.size} of ${graph.nodes.size} visible dashboard nodes",
                            style = MaterialTheme.typography.bodySmall
                        )
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(visibleGraphNodes, key = { it.taskId }) { node ->
                                OutlinedButton(
                                    onClick = {
                                        selectedGraphTaskId =
                                            if (selectedGraphTaskId == node.taskId) null else node.taskId
                                        resultTaskId = node.taskId
                                        fetchedResult = null
                                        artifactDownloadStatus = ""
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(node.taskId, style = MaterialTheme.typography.labelMedium)
                                            Text(node.state.wireValue.uppercase(), style = MaterialTheme.typography.labelSmall)
                                        }
                                        Text(
                                            "${node.operationType} · priority ${node.priority} (effective ${node.effectivePriority})",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        if (node.dependencies.isNotEmpty()) {
                                            Text(
                                                "Depends on: " + node.dependencies.joinToString(", "),
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        graph.nodes.firstOrNull { it.taskId == selectedGraphTaskId }?.let { selected ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text("Task details", style = MaterialTheme.typography.titleSmall)
                                    Text(selected.taskId, style = MaterialTheme.typography.bodyMedium)
                                    Text("Operation: ${selected.operationType}")
                                    Text("State: ${selected.state.wireValue}")
                                    Text("Declared priority: ${selected.priority}")
                                    Text("Effective priority: ${selected.effectivePriority}")
                                    Text("Not before: ${selected.notBefore ?: "Not scheduled"}")
                                    Text("Dependency edges", style = MaterialTheme.typography.labelMedium)
                                    if (selected.dependencies.isEmpty()) {
                                        Text("No prerequisites.", style = MaterialTheme.typography.bodySmall)
                                    } else {
                                        selected.dependencies.forEach { dependencyId ->
                                            val dependencyNode = graph.nodes.firstOrNull {
                                                it.taskId == dependencyId
                                            }
                                            Text(
                                                "$dependencyId → ${dependencyNode?.state?.wireValue ?: "outside local snapshot"}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                    Text("Recent transitions", style = MaterialTheme.typography.labelMedium)
                                    val taskEvents = queueActivity.filter { it.taskId == selected.taskId }.take(8)
                                    if (taskEvents.isEmpty()) {
                                        Text("No local lifecycle events recorded yet.", style = MaterialTheme.typography.bodySmall)
                                    } else {
                                        taskEvents.forEach { event ->
                                            Text(
                                                "${event.status.uppercase()} · ${event.updatedAt} · ${event.detail}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Text(
                            if (snapshotIsStale) {
                                "Snapshot is stale · last captured ${snapshotAgeSeconds / 60} min ago at ${graph.capturedAt}"
                            } else {
                                "Snapshot refreshed ${snapshotAgeSeconds / 60} min ago · captured at ${graph.capturedAt}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (snapshotIsStale) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val recoveryAdvice = PeeLinkRecoveryAdvisor.analyze(
                        taskGraph,
                        queueActivity,
                        dashboardClock
                    )
                    val recoverySummary = PeeLinkRecoveryCenter.summary(recoveryAdvice, recoveryReviews)
                    val visibleRecoveryAdvice = PeeLinkRecoveryCenter.filter(
                        recoveryAdvice,
                        recoveryReviews,
                        recoveryCenterSearch,
                        recoveryCenterFilter
                    )
                    Text("Recovery Control Center", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Review signals, inspect affected Tasks, and track acknowledgements. Marking an item reviewed does not resolve it or change execution state.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Card(modifier = Modifier.weight(1f)) {
                            Column(modifier = Modifier.padding(6.dp)) {
                                Text(recoverySummary.total.toString(), style = MaterialTheme.typography.titleLarge)
                                Text("Total", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Card(modifier = Modifier.weight(1f)) {
                            Column(modifier = Modifier.padding(6.dp)) {
                                Text(
                                    recoverySummary.unreviewed.toString(),
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Text("New", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Card(modifier = Modifier.weight(1f)) {
                            Column(modifier = Modifier.padding(6.dp)) {
                                Text(recoverySummary.reviewed.toString(), style = MaterialTheme.typography.titleLarge)
                                Text("Reviewed", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Card(modifier = Modifier.weight(1f)) {
                            Column(modifier = Modifier.padding(6.dp)) {
                                Text(recoverySummary.urgent.toString(), style = MaterialTheme.typography.titleLarge)
                                Text("Urgent", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = recoveryCenterSearch,
                        onValueChange = { recoveryCenterSearch = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Search recovery signals") },
                        placeholder = { Text("Task ID, issue type, or guidance") }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PeeLinkRecoveryCenterFilter.values().forEach { filter ->
                            FilterChip(
                                selected = recoveryCenterFilter == filter,
                                onClick = { recoveryCenterFilter = filter },
                                label = {
                                    Text(
                                        when (filter) {
                                            PeeLinkRecoveryCenterFilter.ALL -> "All ${recoverySummary.total}"
                                            PeeLinkRecoveryCenterFilter.UNREVIEWED -> "Unreviewed ${recoverySummary.unreviewed}"
                                            PeeLinkRecoveryCenterFilter.REVIEWED -> "Reviewed ${recoverySummary.reviewed}"
                                            PeeLinkRecoveryCenterFilter.URGENT -> "Urgent ${recoverySummary.urgent}"
                                        }
                                    )
                                }
                            )
                        }
                    }
                    if (visibleRecoveryAdvice.isEmpty()) {
                        Text(
                            if (recoveryAdvice.isEmpty()) {
                                "No recovery signals are currently recorded."
                            } else {
                                "No recovery signals match this search and filter."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        visibleRecoveryAdvice.take(20).forEach { advice ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        "${advice.taskId} · ${advice.kind.label}",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    Text(advice.reason, style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        "Next step: ${advice.nextStep}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    val reviewed = PeeLinkRecoveryReviewLedger.isReviewed(
                                        recoveryReviews,
                                        advice.taskId,
                                        advice.kind
                                    )
                                    if (reviewed) {
                                        val reviewedAt = recoveryReviews.first {
                                            it.taskId == advice.taskId && it.kind == advice.kind
                                        }.reviewedAt
                                        Text(
                                            "Reviewed locally · $reviewedAt",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    } else {
                                        Text(
                                            "Not reviewed",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                recoveryReviews = PeeLinkRecoveryReviewStore(context)
                                                    .markReviewed(advice.taskId, advice.kind)
                                            }
                                        ) {
                                            Text(if (reviewed) "Update review" else "Mark reviewed")
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                selectedGraphTaskId = advice.taskId.takeIf { id ->
                                                    taskGraph?.nodes?.any { it.taskId == id } == true
                                                }
                                                resultTaskId = advice.taskId
                                                fetchedResult = null
                                                artifactDownloadStatus = ""
                                            }
                                        ) { Text("Inspect Task") }
                                    }
                                }
                            }
                        }
                        if (visibleRecoveryAdvice.size > 20) {
                            Text(
                                "Showing 20 of ${visibleRecoveryAdvice.size} matching signals. Refine the search to narrow the list.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }

                    Text("Recovery Action Queue", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Actions are stored locally. Only an explicit confirmation submits a GitHub approval. An uncertain network result is marked for reconciliation and must not be blindly repeated.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = recoveryActionQueueSearch,
                        onValueChange = { recoveryActionQueueSearch = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Search action history") },
                        placeholder = { Text("Task ID, action ID, or status") }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PeeLinkRecoveryActionQueueFilter.values().forEach { filter ->
                            val count = PeeLinkRecoveryActionQueueLedger.filter(
                                recoveryActionQueue, filter
                            ).size
                            FilterChip(
                                selected = recoveryActionQueueFilter == filter,
                                onClick = { recoveryActionQueueFilter = filter },
                                label = { Text("${filter.label} · $count") }
                            )
                        }
                    }
                    val visibleRecoveryActions = PeeLinkRecoveryActionQueueLedger.filter(
                        recoveryActionQueue, recoveryActionQueueFilter, recoveryActionQueueSearch
                    )
                    if (visibleRecoveryActions.isEmpty()) {
                        Text("No recovery actions match this filter.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        visibleRecoveryActions.take(10).forEach { action ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        "${action.action.name.replace('_', ' ')} · ${action.taskId}",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    Text(
                                        action.status.label,
                                        color = when (action.status) {
                                            PeeLinkRecoveryActionStatus.APPROVED -> MaterialTheme.colorScheme.primary
                                            PeeLinkRecoveryActionStatus.OUTCOME_UNKNOWN -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        "Updated: ${action.updatedAt}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    action.detail?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (action.status == PeeLinkRecoveryActionStatus.PENDING_CONFIRMATION) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(
                                                onClick = {
                                                    selectedRecoveryActionId = action.actionId
                                                    showRerunApprovalConfirmation = true
                                                }
                                            ) { Text("Review and confirm") }
                                            TextButton(
                                                onClick = {
                                                    recoveryActionQueue = PeeLinkRecoveryActionQueueStore(context).transition(
                                                        action.actionId,
                                                        PeeLinkRecoveryActionStatus.CANCELLED,
                                                        detail = "Owner cancelled queued request from action history"
                                                    )
                                                }
                                            ) { Text("Cancel request") }
                                        }
                                    }
                                    if (action.status == PeeLinkRecoveryActionStatus.OUTCOME_UNKNOWN) {
                                        Text(
                                            "The approval write had an uncertain outcome. Read GitHub before deciding whether another approval is safe.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                        OutlinedButton(
                                            enabled = connected && clientId.isNotBlank() &&
                                                reconcilingRecoveryActionId != action.actionId,
                                            onClick = {
                                                val repository = bridgePreferences.getString("repository", null)
                                                val branch = bridgePreferences.getString("branch", null)
                                                if (repository.isNullOrBlank() || branch.isNullOrBlank()) {
                                                    buildStatus = "Cannot reconcile: configure the PEE Link repository and branch first."
                                                    onStatus(buildStatus)
                                                } else {
                                                    reconcilingRecoveryActionId = action.actionId
                                                    scope.launch {
                                                        try {
                                                            val provider = GitHubAccessTokenProvider(
                                                                clientIdProvider = { clientId },
                                                                credentials = AndroidGitHubCredentialRepository(tokenStore)
                                                            )
                                                            val inspection = withContext(Dispatchers.IO) {
                                                                PeeLinkGitHubQueueClient(
                                                                    repository = repository,
                                                                    branch = branch,
                                                                    tokenProvider = { provider() },
                                                                    ledger = SharedPreferencesPeeLinkTaskLedger(
                                                                        context.getSharedPreferences(
                                                                            "pee_link_task_ledger",
                                                                            android.content.Context.MODE_PRIVATE
                                                                        )
                                                                    )
                                                                ).inspectRerunApproval(action.taskId, action.actionId)
                                                            }
                                                            recoveryActionQueue = withContext(Dispatchers.IO) {
                                                                PeeLinkRecoveryActionQueueStore(context).reconcile(
                                                                    action.actionId, inspection, Instant.now()
                                                                )
                                                            }
                                                            buildStatus = when (inspection.state) {
                                                                PeeLinkRerunApprovalRemoteState.NOT_FOUND ->
                                                                    "GitHub verified that no approval marker exists. The request is reconciled as not submitted; a new request still requires explicit confirmation."
                                                                PeeLinkRerunApprovalRemoteState.PENDING ->
                                                                    "GitHub verified that the one-time approval marker exists. No new approval was submitted."
                                                                PeeLinkRerunApprovalRemoteState.CONSUMED ->
                                                                    "GitHub verified that this action's one-time approval marker was consumed. No new approval was submitted."
                                                                PeeLinkRerunApprovalRemoteState.PREVIOUS_CONSUMED ->
                                                                    "GitHub found only an older consumed approval marker. This action's approval was not submitted; a new request still requires explicit confirmation."
                                                            }
                                                            onStatus(buildStatus)
                                                        } catch (cancelled: CancellationException) {
                                                            throw cancelled
                                                        } catch (error: Exception) {
                                                            buildStatus = "Reconciliation inconclusive. The action remains in Needs reconciliation; no GitHub write was attempted. ${error.message ?: error::class.java.simpleName}"
                                                            onStatus(buildStatus)
                                                        } finally {
                                                            reconcilingRecoveryActionId = null
                                                        }
                                                    }
                                                }
                                            }
                                        ) {
                                            Text(if (reconcilingRecoveryActionId == action.actionId) "Checking GitHub…" else "Reconcile with GitHub")
                                        }
                                    }
                                    if (action.verifiedAt != null) {
                                        Text("Reconciled at: ${action.verifiedAt}", style = MaterialTheme.typography.bodySmall)
                                        action.remoteState?.let {
                                            Text("GitHub marker state: ${it.name}", style = MaterialTheme.typography.bodySmall)
                                        }
                                        action.remoteMarkerSha?.let {
                                            Text("Remote marker SHA: $it", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                        if (visibleRecoveryActions.size > 10) {
                            Text(
                                "Showing 10 of ${visibleRecoveryActions.size} actions. Refine the search to narrow history.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }

                    if (recoveryActionAudit.isNotEmpty()) {
                        Text("Recent recovery actions", style = MaterialTheme.typography.labelLarge)
                        recoveryActionAudit.take(8).forEach { entry ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        "${entry.action.name.replace('_', ' ')} · ${entry.taskId}",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    Text(
                                        "Recorded locally: ${entry.recordedAt}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        "Approval ID: ${entry.approvalId}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                    }

                    val stalledTasks = PeeLinkTaskHealthInspector.findPotentiallyStalled(
                        queueActivity,
                        dashboardClock
                    )
                    if (stalledTasks.isNotEmpty()) {
                        Text(
                            "Potentially stalled Tasks",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(
                            "No new local lifecycle event for at least ${PeeLinkTaskHealthInspector.DEFAULT_STALE_AFTER.toMinutes()} minutes. This is a review signal, not proof of failure; no automatic rerun is performed.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        stalledTasks.take(10).forEach { candidate ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(candidate.taskId, style = MaterialTheme.typography.labelMedium)
                                        Text(
                                            "${candidate.lastKnownStatus.uppercase()} · ${candidate.ageSeconds / 60} min without an update",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            selectedGraphTaskId = candidate.taskId.takeIf { id ->
                                                taskGraph?.nodes?.any { it.taskId == id } == true
                                            }
                                            resultTaskId = candidate.taskId
                                            fetchedResult = null
                                            artifactDownloadStatus = ""
                                        }
                                    ) { Text("Inspect Result") }
                                }
                            }
                        }
                    }
                    if (queueActivity.isNotEmpty()) {
                        Text("Recent Task lifecycle events", style = MaterialTheme.typography.labelLarge)
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(queueActivity, key = { it.eventId }) { item ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(item.status.uppercase(), style = MaterialTheme.typography.labelMedium)
                                            Text(
                                                item.updatedAt.toString().replace("T", " ").take(19),
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                        Text("Task: ${item.taskId}", style = MaterialTheme.typography.bodySmall)
                                        if (item.detail.isNotBlank()) {
                                            Text(item.detail, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Text("No queue activity recorded on this device yet.", style = MaterialTheme.typography.bodySmall)
                    }
                    Text("Retrieve a Task Result", style = MaterialTheme.typography.labelLarge)
                    OutlinedTextField(
                        value = resultTaskId,
                        onValueChange = { resultTaskId = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("PEE Link Task ID") },
                        placeholder = { Text("task-00000001") }
                    )
                    Button(
                        onClick = {
                            val repository = selectedRepository
                            val branch = selectedBranch
                            if (repository != null && branch != null) {
                                fetchingResult = true
                                fetchedResult = null
                                artifactDownloadStatus = ""
                                scope.launch {
                                    try {
                                        val provider = GitHubAccessTokenProvider(
                                            clientIdProvider = { clientId },
                                            credentials = AndroidGitHubCredentialRepository(tokenStore)
                                        )
                                        val loaded = withContext(Dispatchers.IO) {
                                            PeeLinkResultReader(
                                                repository.fullName, branch.name, { provider() }
                                            ).readResult(resultTaskId.trim())
                                        }
                                        fetchedResult = loaded
                                        buildStatus = if (loaded == null) {
                                            "No Result has been published for Task $resultTaskId yet."
                                        } else {
                                            "Task ${loaded.taskId}: ${loaded.status.wireValue}"
                                        }
                                        onStatus(buildStatus)
                                    } catch (error: Exception) {
                                        buildStatus = "Result retrieval failed: ${error.message ?: error::class.java.simpleName}"
                                        onStatus(buildStatus)
                                    } finally {
                                        fetchingResult = false
                                    }
                                }
                            }
                        },
                        enabled = connected && !fetchingResult && !loading && clientId.isNotBlank() &&
                            selectedRepository != null && selectedBranch != null &&
                            resultTaskId.trim().matches(Regex("[A-Za-z0-9._:-]{8,128}"))
                    ) { Text(if (fetchingResult) "Retrieving Result…" else "Fetch Task Result") }

                    fetchedResult?.let { handoff ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("Result: ${handoff.status.wireValue.uppercase()}", style = MaterialTheme.typography.titleSmall)
                                Text("Task: ${handoff.taskId}", style = MaterialTheme.typography.bodySmall)
                                Text("Exit code: ${handoff.exitCode?.toString() ?: "not available"} · Duration: ${handoff.executionDurationMs?.let { "${it} ms" } ?: "not available"}", style = MaterialTheme.typography.bodySmall)
                                Text("Changed files: ${handoff.changedFiles.length()} · Errors: ${handoff.errors.length()} · Artifacts: ${handoff.artifactManifest.length()}", style = MaterialTheme.typography.bodySmall)
                                if (handoff.status == PeeLinkStatus.NEEDS_APPROVAL) {
                                    Text(
                                        "Execution was interrupted and its outcome is ambiguous. Review workspace changes and external side effects before authorizing another attempt.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            val actionStore = PeeLinkRecoveryActionQueueStore(context)
                                            val action = actionStore.enqueue(
                                                handoff.taskId,
                                                PeeLinkRecoveryQueuedAction.APPROVE_ONE_TIME_RERUN
                                            )
                                            recoveryActionQueue = actionStore.read()
                                            selectedRecoveryActionId = action.actionId
                                            showRerunApprovalConfirmation = true
                                        },
                                        enabled = connected && !approvingRerun && !fetchingResult && clientId.isNotBlank() &&
                                            recoveryActionQueue.none {
                                                it.taskId == handoff.taskId &&
                                                    it.status in setOf(
                                                        PeeLinkRecoveryActionStatus.PENDING_CONFIRMATION,
                                                        PeeLinkRecoveryActionStatus.OUTCOME_UNKNOWN
                                                    )
                                            }
                                    ) { Text("Queue one-time rerun approval…") }
                                }
                                if (handoff.structuredLogs.length() > 0) {
                                    Text("Structured logs", style = MaterialTheme.typography.labelMedium)
                                    (0 until minOf(handoff.structuredLogs.length(), 8)).forEach { index ->
                                        Text(handoff.structuredLogs.optJSONObject(index)?.toString() ?: handoff.structuredLogs.opt(index).toString(), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                if (handoff.errors.length() > 0) {
                                    Text("Errors", style = MaterialTheme.typography.labelMedium)
                                    (0 until minOf(handoff.errors.length(), 8)).forEach { index ->
                                        Text(handoff.errors.optJSONObject(index)?.toString() ?: handoff.errors.opt(index).toString(), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                if (handoff.artifactManifest.length() > 0) {
                                    Text("Verified output artifacts", style = MaterialTheme.typography.labelMedium)
                                    (0 until handoff.artifactManifest.length()).forEach { index ->
                                        val entry = handoff.artifactManifest.optJSONObject(index)
                                        if (entry != null) {
                                            Text("${entry.optString("path")} · ${entry.optLong("size_bytes")} bytes", style = MaterialTheme.typography.bodySmall)
                                            OutlinedButton(
                                                onClick = {
                                                    val repository = selectedRepository
                                                    val branch = selectedBranch
                                                    if (repository != null && branch != null) {
                                                        scope.launch {
                                                            try {
                                                                val provider = GitHubAccessTokenProvider(
                                                                    clientIdProvider = { clientId },
                                                                    credentials = AndroidGitHubCredentialRepository(tokenStore)
                                                                )
                                                                val bytes = withContext(Dispatchers.IO) {
                                                                    PeeLinkResultReader(
                                                                        repository.fullName, branch.name, { provider() }
                                                                    ).downloadArtifact(handoff.taskId, JSONObject(entry.toString()))
                                                                }
                                                                val workspace = File(App.instance.filesDir, "pee-workspace")
                                                                val relative = "bridge-downloads/${handoff.taskId}/${entry.getString("path")}"
                                                                val target = File(workspace, relative).canonicalFile
                                                                val root = workspace.canonicalFile
                                                                check(target.path.startsWith(root.path + File.separator)) {
                                                                    "Artifact destination escapes the PEE workspace"
                                                                }
                                                                withContext(Dispatchers.IO) {
                                                                    check(target.parentFile?.let { it.exists() || it.mkdirs() } == true) {
                                                                        "Could not create artifact download directory"
                                                                    }
                                                                    FileOutputStream(target).use { it.write(bytes) }
                                                                }
                                                                artifactDownloadStatus = "Verified and saved: ${target.relativeTo(root).path}"
                                                                onStatus(artifactDownloadStatus)
                                                            } catch (error: Exception) {
                                                                artifactDownloadStatus = "Artifact download failed: ${error.message ?: error::class.java.simpleName}"
                                                                onStatus(artifactDownloadStatus)
                                                            }
                                                        }
                                                    }
                                                },
                                                enabled = connected && !fetchingResult && clientId.isNotBlank()
                                            ) { Text("Verify and save artifact") }
                                        }
                                    }
                                }
                                if (artifactDownloadStatus.isNotBlank()) {
                                    Text(artifactDownloadStatus, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val repository = selectedRepository
                                val branch = selectedBranch
                                if (repository != null && branch != null) {
                                    try {
                                        PeeLinkQueueScheduler.configure(
                                            context = context,
                                            repository = repository.fullName,
                                            branch = branch.name,
                                            clientId = clientId,
                                            allowRemotePython = allowRemotePython,
                                            allowArtifactUploads = allowArtifactUploads,
                                            allowRemoteWorkspaceOperations = allowRemoteWorkspaceOperations,
                                            allowInputDownloads = allowInputDownloads,
                                            enabled = true
                                        )
                                        bridgeEnabled = true
                                        buildStatus = "PEE Link automatic queue enabled for ${repository.fullName}@${branch.name}. Background checks use Android WorkManager's 15-minute minimum interval."
                                        onStatus(buildStatus)
                                    } catch (error: Exception) {
                                        buildStatus = "Could not enable PEE Link: ${error.message}"
                                        onStatus(buildStatus)
                                    }
                                }
                            },
                            enabled = connected && (allowRemotePython || allowRemoteWorkspaceOperations) && clientId.isNotBlank() &&
                                selectedRepository != null && selectedBranch != null && !syncing
                        ) { Text(if (bridgeEnabled) "Update queue" else "Enable queue") }
                        OutlinedButton(
                            onClick = {
                                PeeLinkQueueScheduler.checkNow(context)
                                buildStatus = "A queue check was scheduled."
                                onStatus(buildStatus)
                            },
                            enabled = connected && bridgeEnabled && (allowRemotePython || allowRemoteWorkspaceOperations)
                        ) { Text("Check now") }
                        OutlinedButton(
                            onClick = {
                                PeeLinkQueueScheduler.disable(context)
                                bridgeEnabled = false
                                buildStatus = "PEE Link automatic queue disabled."
                                onStatus(buildStatus)
                            },
                            enabled = bridgeEnabled
                        ) { Text("Disable") }
                        OutlinedButton(
                            onClick = { showEmergencyStopConfirmation = true },
                            enabled = bridgeEnabled
                        ) { Text("Emergency stop") }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { showSyncWarning = true },
                    enabled = connected && !syncing && buildJob == null &&
                        selectedRepository != null && selectedBranch != null
                ) { Text(if (syncing) "Publishing…" else "Sync workspace") }
                Button(
                    onClick = {
                        val repository = selectedRepository ?: return@Button
                        val branch = selectedBranch ?: return@Button
                        val operation = selectedBuildOperation
                        buildJob = scope.launch {
                            try {
                                buildStatus = "Dispatching ${operation.wireValue} for ${repository.fullName}@${branch.name}…"
                                val api = client()
                                val receipt = withContext(Dispatchers.IO) {
                                    api.dispatchBuild(repository.fullName, branch.name, operation)
                                }
                                buildStatus = "Accepted. Request ID: ${receipt.requestId}. Finding workflow run…"
                                var run: GitHubWorkflowRun? = null
                                for (attempt in 0 until 12) {
                                    run = withContext(Dispatchers.IO) { api.findDispatchedRun(receipt) }
                                    if (run != null) break
                                    if (attempt < 11) delay(2500)
                                }
                                val matched = run ?: throw IllegalStateException(
                                    "GitHub accepted the dispatch, but the matching run was not visible yet. Request ID: ${receipt.requestId}"
                                )
                                buildStatus = "Run #${matched.id}: ${matched.status}. ${matched.htmlUrl}"
                                var finished = matched
                                var elapsedSeconds = 0
                                while (finished.status != "completed" && elapsedSeconds < 1800) {
                                    delay(8000)
                                    elapsedSeconds += 8
                                    finished = withContext(Dispatchers.IO) {
                                        api.getRun(repository.fullName, matched.id)
                                    }
                                    buildStatus = "Run #${finished.id}: ${finished.status} · ${elapsedSeconds}s elapsed"
                                }
                                if (finished.status == "completed") {
                                    val jobs = withContext(Dispatchers.IO) {
                                        api.getRunJobs(repository.fullName, finished.id)
                                    }
                                    val details = jobs.joinToString("\n") { job ->
                                        "${job.name}: ${job.conclusion ?: job.status}"
                                    }
                                    buildStatus = "Run #${finished.id}: ${finished.conclusion ?: "completed"}\n$details\n${finished.htmlUrl}"
                                    onStatus(buildStatus)
                                    if (finished.conclusion == "success" && operation != BuildOperation.RUN_TESTS) {
                                        val artifact = withContext(Dispatchers.IO) {
                                            api.getRunArtifacts(repository.fullName, finished.id)
                                                .firstOrNull {
                                                    it.name == "pocket-execution-engine-debug" && !it.expired
                                                }
                                        }
                                        if (artifact == null) {
                                            buildStatus += "\nNo downloadable debug APK artifact was found for this run."
                                        } else {
                                            buildStatus += "\nDownloading APK artifact…"
                                            onStatus(buildStatus)
                                            val provider = GitHubAccessTokenProvider(
                                                clientIdProvider = { clientId },
                                                credentials = AndroidGitHubCredentialRepository(tokenStore)
                                            )
                                            val downloaded = withContext(Dispatchers.IO) {
                                                GitHubArtifactDownloader({ provider() }).downloadAndExtract(
                                                    repository.fullName,
                                                    artifact.id,
                                                    File(App.instance.filesDir, "pee-workspace/build-artifacts")
                                                )
                                            }
                                            val apkPaths = downloaded.apkFiles.joinToString("\n") { it.absolutePath }
                                            buildStatus += "\nAPK saved locally:\n$apkPaths"
                                            if (downloaded.metadataFiles.isNotEmpty()) {
                                                buildStatus += "\nBuild metadata: ${downloaded.metadataFiles.first().absolutePath}"
                                            }
                                        }
                                    }
                                    onStatus(buildStatus)
                                } else {
                                    buildStatus = "Run #${finished.id} is still active after 30 minutes. Monitoring stopped; GitHub continues independently."
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                buildStatus = "Build request failed: ${error.message ?: error::class.java.simpleName}"
                                onStatus(buildStatus)
                            } finally {
                                buildJob = null
                            }
                        }
                    },
                    enabled = connected && buildJob == null && !loading && !syncing &&
                        selectedRepository != null && selectedBranch != null
                ) {
                    Text(
                        if (buildJob != null) "Build running…"
                        else when (selectedBuildOperation) {
                            BuildOperation.BUILD_APK -> "Build APK"
                            BuildOperation.RUN_TESTS -> "Run Kotlin / Android tests"
                            BuildOperation.BUILD_AND_TEST -> "Build and test"
                        }
                    )
                }
                OutlinedButton(
                    onClick = {
                        buildJob?.cancel()
                        buildJob = null
                        buildStatus = "Stopped monitoring. Any already-dispatched GitHub workflow continues independently."
                    },
                    enabled = buildJob != null
                ) { Text("Stop monitoring") }
            }
            Text(buildStatus, style = MaterialTheme.typography.bodySmall)
            if (!connected) {
                Text("Connect GitHub above to enable repository discovery and build dispatch.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

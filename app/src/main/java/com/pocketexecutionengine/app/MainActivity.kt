package com.pocketexecutionengine.app

import android.net.Uri
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) { ExecutionScreen() }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun ExecutionScreen() {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var source by remember {
        mutableStateOf(
            "print(\"Hello from Pocket Execution Engine!\")\n" +
                "print(17 + 25)\n" +
                "for i in range(3):\n    print(\"Run\", i + 1)"
        )
    }
    var filePath by remember { mutableStateOf("main.py") }
    var output by remember { mutableStateOf("Python runtime is starting…") }
    var running by remember { mutableStateOf(false) }
    var runtimeReady by remember { mutableStateOf(false) }
    var workspacePath by remember { mutableStateOf("") }
    var exporting by remember { mutableStateOf(false) }
    var pendingArchive by remember { mutableStateOf<File?>(null) }
    var importing by remember { mutableStateOf(false) }
    var showImportWarning by remember { mutableStateOf(false) }

    val githubPreferences = remember {
        context.getSharedPreferences("pee_github_settings", android.content.Context.MODE_PRIVATE)
    }
    var githubClientId by remember {
        mutableStateOf(githubPreferences.getString("github_app_client_id", "") ?: "")
    }
    val githubTokenStore = remember { GitHubTokenStore(context) }
    val githubDeviceClient = remember { GitHubAppDeviceFlowClient() }
    var githubConnected by remember { mutableStateOf(githubTokenStore.readAccessToken() != null) }
    var githubAuthorization by remember { mutableStateOf<GitHubDeviceAuthorization?>(null) }
    var githubAuthStatus by remember {
        mutableStateOf(if (githubConnected) "GitHub account connected on this device." else "GitHub is not connected.")
    }
    var githubAuthJob by remember { mutableStateOf<Job?>(null) }

    val saveArchiveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { destination: Uri? ->
        val archive = pendingArchive
        pendingArchive = null
        if (destination == null) {
            archive?.delete()
            output = "Archive export cancelled."
        } else if (archive == null) {
            output = "Export failed: temporary archive was not available."
        } else {
            scope.launch {
                output = try {
                    withContext(Dispatchers.IO) {
                        val target = context.contentResolver.openOutputStream(destination)
                            ?: throw IllegalStateException("Could not open selected destination")
                        target.use { sink -> FileInputStream(archive).use { input -> input.copyTo(sink) } }
                        "Saved project ZIP.\n${archive.length()} bytes."
                    }
                } catch (error: Exception) {
                    "Export failed: " + (error.message ?: error::class.java.simpleName)
                } finally {
                    archive.delete()
                }
            }
        }
    }


    val importArchiveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) {
            output = "Project import cancelled."
        } else {
            scope.launch {
                importing = true
                output = "Importing project archive…"
                val temporary = File(context.cacheDir, "pee-import-${System.currentTimeMillis()}.zip")
                try {
                    val result = withContext(Dispatchers.IO) {
                        val input = context.contentResolver.openInputStream(uri)
                            ?: throw IllegalStateException("Could not open selected archive")
                        input.use { source ->
                            temporary.outputStream().use { sink ->
                                val buffer = ByteArray(32 * 1024)
                                var copied = 0L
                                while (true) {
                                    val count = source.read(buffer)
                                    if (count < 0) break
                                    copied += count
                                    require(copied <= 50L * 1024L * 1024L) { "Selected ZIP exceeds the 50 MiB upload limit" }
                                    sink.write(buffer, 0, count)
                                }
                            }
                        }
                        WorkspaceArchiveImporter.importZip(
                            temporary,
                            File(App.instance.filesDir, "pee-workspace")
                        )
                    }
                    output = "Project imported successfully.\nFiles: ${result.fileCount}\nExpanded size: ${result.uncompressedBytes} bytes"
                } catch (error: Exception) {
                    output = "Import failed: " + (error.message ?: error::class.java.simpleName)
                } finally {
                    temporary.delete()
                    importing = false
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        try {
            workspacePath = withContext(Dispatchers.IO) {
                if (!Python.isStarted()) Python.start(AndroidPlatform(App.instance))
                val module = Python.getInstance().getModule("pee_runtime")
                module.callAttr(
                    "configure_workspace",
                    File(App.instance.filesDir, "pee-workspace").absolutePath
                ).toString()
            }
            runtimeReady = true
            output = "Python runtime ready.\nWorkspace: $workspacePath"
        } catch (error: Exception) {
            output = "Runtime initialization failed:\n" +
                (error.message ?: error::class.java.simpleName)
        }
    }


    if (showImportWarning) {
        AlertDialog(
            onDismissRequest = { showImportWarning = false },
            title = { Text("Replace current workspace?") },
            text = {
                Text(
                    "Importing a ZIP replaces the entire current PEE workspace. " +
                        "Export your current project first if you need to keep it."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showImportWarning = false
                        importArchiveLauncher.launch(
                            arrayOf("application/zip", "application/octet-stream")
                        )
                    }
                ) { Text("Choose ZIP") }
            },
            dismissButton = {
                TextButton(onClick = { showImportWarning = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Pocket Execution Engine", style = MaterialTheme.typography.headlineSmall)
        Text(
            if (runtimeReady) "Embedded Python · Ready" else "Embedded Python · Initializing",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.secondary
        )
        Text("Workspace: " + if (runtimeReady) "Ready" else "Preparing", style = MaterialTheme.typography.labelSmall)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("GitHub build connection", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (githubConnected) "Connected · credentials encrypted with Android Keystore"
                    else "Not connected",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = githubClientId,
                    onValueChange = { githubClientId = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("GitHub App Client ID") },
                    supportingText = { Text("Public app identifier only. Never enter a client secret or password.") }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            githubPreferences.edit().putString("github_app_client_id", githubClientId.trim()).apply()
                            githubAuthJob?.cancel()
                            githubAuthJob = scope.launch {
                                try {
                                    githubAuthStatus = "Requesting GitHub device authorization…"
                                    val authorization = withContext(Dispatchers.IO) {
                                        githubDeviceClient.requestDeviceAuthorization(githubClientId.trim())
                                    }
                                    githubAuthorization = authorization
                                    githubAuthStatus = "Enter the code below on GitHub. Waiting for approval…"
                                    val browser = Intent(Intent.ACTION_VIEW, Uri.parse(GitHubAppDeviceFlowClient.VERIFICATION_URI))
                                    context.startActivity(browser)
                                    var interval = authorization.intervalSeconds
                                    while (java.time.Instant.now().isBefore(authorization.expiresAt)) {
                                        delay(interval * 1000L)
                                        val result = withContext(Dispatchers.IO) {
                                            githubDeviceClient.pollForAuthorization(
                                                githubClientId.trim(),
                                                authorization,
                                                interval
                                            )
                                        }
                                        when (result) {
                                            GitHubDevicePollResult.Pending -> {
                                                githubAuthStatus = "Waiting for GitHub approval…"
                                            }
                                            is GitHubDevicePollResult.SlowDown -> {
                                                interval = result.nextIntervalSeconds
                                                githubAuthStatus = "GitHub requested slower polling. Waiting…"
                                            }
                                            is GitHubDevicePollResult.Authorized -> {
                                                withContext(Dispatchers.IO) {
                                                    githubTokenStore.saveCredentials(result.credentials)
                                                }
                                                githubConnected = true
                                                githubAuthorization = null
                                                githubAuthStatus = "GitHub connected. Credentials are encrypted at rest."
                                                break
                                            }
                                            GitHubDevicePollResult.Expired -> {
                                                githubAuthStatus = "Device code expired. Start a new connection."
                                                githubAuthorization = null
                                                break
                                            }
                                            GitHubDevicePollResult.Denied -> {
                                                githubAuthStatus = "GitHub authorization was denied."
                                                githubAuthorization = null
                                                break
                                            }
                                            is GitHubDevicePollResult.Failed -> {
                                                githubAuthStatus = "GitHub authorization failed: " + result.code
                                                githubAuthorization = null
                                                break
                                            }
                                        }
                                    }
                                    if (githubAuthorization != null &&
                                        !java.time.Instant.now().isBefore(authorization.expiresAt)
                                    ) {
                                        githubAuthorization = null
                                        githubAuthStatus = "Device code expired. Start a new connection."
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    githubAuthorization = null
                                    githubAuthStatus = "GitHub connection failed: " +
                                        (error.message ?: error::class.java.simpleName)
                                } finally {
                                    githubAuthJob = null
                                }
                            }
                        },
                        enabled = !githubConnected && githubAuthJob == null && githubClientId.isNotBlank()
                    ) { Text(if (githubAuthJob != null) "Authorizing…" else "Connect GitHub") }
                    OutlinedButton(
                        onClick = {
                            githubAuthJob?.cancel()
                            githubAuthJob = null
                            githubAuthorization = null
                            PeeLinkQueueScheduler.disable(context)
                            githubTokenStore.clear()
                            githubConnected = false
                            githubAuthStatus = "GitHub disconnected and local credentials cleared."
                        },
                        enabled = githubConnected || githubAuthJob != null
                    ) { Text("Disconnect") }
                }
                githubAuthorization?.let { authorization ->
                    Text("Your one-time GitHub code:", style = MaterialTheme.typography.labelMedium)
                    Text(
                        authorization.userCode,
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text("Approval page: " + authorization.verificationUri, style = MaterialTheme.typography.bodySmall)
                }
                Text(githubAuthStatus, style = MaterialTheme.typography.bodySmall)
            }
        }
        GitHubBuildPanel(
            connected = githubConnected,
            clientId = githubClientId,
            onStatus = { output = it }
        )
        OutlinedTextField(
            value = filePath,
            onValueChange = { filePath = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Workspace file path (e.g. app/src/main/java/MainActivity.kt)") }
        )
        OutlinedTextField(
            value = source,
            onValueChange = { source = it },
            modifier = Modifier.fillMaxWidth().weight(1f),
            minLines = 8,
            label = { Text(filePath.substringAfterLast("/")) },
            textStyle = MaterialTheme.typography.bodyMedium
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    scope.launch {
                        running = true
                        output = "Executing…"
                        output = try {
                            withContext(Dispatchers.IO) {
                                Python.getInstance().getModule("pee_runtime")
                                    .callAttr("run_code", source).toString()
                            }
                        } catch (error: Exception) {
                            "Execution bridge failed:\n" +
                                (error.message ?: error::class.java.simpleName)
                        }
                        running = false
                    }
                },
                enabled = runtimeReady && !running && !exporting && !importing && filePath.endsWith(".py", ignoreCase = true)
            ) { Text(if (running) "Running…" else "Run Python") }
            OutlinedButton(
                onClick = { output = "Kotlin source editing is supported. Kotlin compilation/execution is being added as a separate toolchain; it is not falsely routed through Python." },
                enabled = runtimeReady && !running && !exporting && (filePath.endsWith(".kt", ignoreCase = true) || filePath.endsWith(".kts", ignoreCase = true))
            ) { Text("Kotlin status") }
            OutlinedButton(onClick = { source = "" }, enabled = !running && !exporting) { Text("Clear") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        output = try {
                            withContext(Dispatchers.IO) {
                                Python.getInstance().getModule("pee_runtime")
                                    .callAttr("write_file", filePath, source).toString()
                            }
                            "Saved $filePath to workspace.\n$workspacePath"
                        } catch (error: Exception) {
                            "Save failed: ${error.message}"
                        }
                    }
                },
                enabled = runtimeReady && !running && !exporting
            ) { Text("Save file") }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        try {
                            source = withContext(Dispatchers.IO) {
                                Python.getInstance().getModule("pee_runtime")
                                    .callAttr("read_file", filePath).toString()
                            }
                            output = "Loaded $filePath from workspace."
                        } catch (error: Exception) {
                            output = "Open failed: ${error.message}"
                        }
                    }
                },
                enabled = runtimeReady && !running && !exporting
            ) { Text("Open file") }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        output = withContext(Dispatchers.IO) {
                            Python.getInstance().getModule("pee_runtime")
                                .callAttr("list_files").toString()
                        }
                    }
                },
                enabled = runtimeReady && !running && !exporting
            ) { Text("Files") }
        }
        Button(
            onClick = {
                scope.launch {
                    exporting = true
                    output = "Preparing project archive…"
                    try {
                        val result = withContext(Dispatchers.IO) {
                            val root = File(App.instance.filesDir, "pee-workspace")
                            val archiveDir = File(context.cacheDir, "pee-exports")
                            if (!archiveDir.exists() && !archiveDir.mkdirs()) {
                                throw IllegalStateException("Could not create temporary export directory")
                            }
                            WorkspaceArchiveExporter.export(
                                workspaceRoot = root,
                                destination = File(archiveDir, "pocket-workspace.zip")
                            )
                        }
                        pendingArchive = result.archive
                        output = "Archive prepared.\nFiles: ${result.fileCount}\nUncompressed: ${result.uncompressedBytes} bytes\nZIP: ${result.archiveBytes} bytes\n\nFilename exclusions are a convenience filter, not a secret scan. Review the project before sharing."
                        saveArchiveLauncher.launch("pocket-workspace.zip")
                    } catch (error: Exception) {
                        output = "Archive preparation failed:\n" +
                            (error.message ?: error::class.java.simpleName)
                    } finally {
                        exporting = false
                    }
                }
            },
            enabled = runtimeReady && !running && !exporting
        ) { Text(if (exporting) "Preparing ZIP…" else "Export project ZIP") }

        OutlinedButton(
            onClick = { showImportWarning = true },
            enabled = runtimeReady && !running && !exporting && !importing
        ) { Text(if (importing) "Importing ZIP…" else "Import project ZIP") }
        Text("Console", style = MaterialTheme.typography.titleMedium)
        Card(modifier = Modifier.fillMaxWidth().weight(0.65f)) {
            Text(
                output,
                modifier = Modifier.fillMaxWidth().padding(12.dp)
                    .verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

package com.pocketexecutionengine.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import kotlinx.coroutines.Dispatchers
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
                enabled = runtimeReady && !running && filePath.endsWith(".py", ignoreCase = true)
            ) { Text(if (running) "Running…" else "Run Python") }
            OutlinedButton(
                onClick = { output = "Kotlin source editing is supported. Kotlin compilation/execution is being added as a separate toolchain; it is not falsely routed through Python." },
                enabled = runtimeReady && !running && (filePath.endsWith(".kt", ignoreCase = true) || filePath.endsWith(".kts", ignoreCase = true))
            ) { Text("Kotlin status") }
            OutlinedButton(onClick = { source = "" }, enabled = !running) { Text("Clear") }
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
                enabled = runtimeReady && !running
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
                enabled = runtimeReady && !running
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
                enabled = runtimeReady && !running
            ) { Text("Files") }
        }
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

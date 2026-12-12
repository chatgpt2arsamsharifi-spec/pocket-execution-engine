package com.pocketexecutionengine.app

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.Debug
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.util.Log
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs embedded Python in a secondary app process so the caller can terminate
 * the executor process if a step stops responding.
 *
 * This is process separation, not an isolated UID or a security sandbox.
 */
class PeeExecutorService : Service() {
    private lateinit var executorThread: HandlerThread
    private lateinit var messenger: Messenger
    private var pythonStartupError: Exception? = null

    override fun onCreate() {
        super.onCreate()
        // Initialize Chaquopy once in the service process lifecycle, on its
        // main thread, before the execution HandlerThread is created.
        try {
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(this))
            }
        } catch (error: Exception) {
            pythonStartupError = error
            Log.e(TAG, "Could not initialize Chaquopy in the executor process", error)
        }
        executorThread = HandlerThread("PEE-Python-Executor").apply { start() }
        messenger = Messenger(Handler(executorThread.looper) { message ->
            handleMessage(message)
        })
    }

    private fun handleMessage(message: Message): Boolean {
        if (message.what != MSG_EXECUTE) return false
        val reply = message.replyTo ?: return true

        try {
            reply.send(Message.obtain(null, MSG_STARTED).apply {
                arg1 = Process.myPid()
            })
        } catch (_: Exception) {
            return true
        }

        val source = message.data.getString(KEY_SOURCE).orEmpty()
        val timeoutSeconds = message.data.getInt(KEY_TIMEOUT_SECONDS, DEFAULT_TIMEOUT_SECONDS)
        val executionFinished = AtomicBoolean(false)
        val memoryWatchdog = Thread({
            while (!executionFinished.get()) {
                val pssKb = Debug.getPss()
                if (pssKb > MAX_PSS_KB) {
                    try {
                        reply.send(Message.obtain(null, MSG_RESOURCE_LIMIT).apply { arg1 = pssKb.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() })
                    } catch (_: Exception) {
                        // The caller may have disconnected; local enforcement remains active.
                    }
                    try { Thread.sleep(1_000) } catch (_: InterruptedException) { return@Thread }
                    if (!executionFinished.get()) Process.killProcess(Process.myPid())
                    return@Thread
                }
                try { Thread.sleep(MEMORY_CHECK_INTERVAL_MILLIS) } catch (_: InterruptedException) { return@Thread }
            }
        }, "PEE-Memory-Watchdog").apply {
            isDaemon = true
            start()
        }
        val response = try {
            require(source.isNotBlank()) { "Python source is empty" }
            require(source.toByteArray(Charsets.UTF_8).size <= MAX_SOURCE_BYTES) {
                "Python source exceeds the 128 KiB limit"
            }
            require(timeoutSeconds in 1..MAX_TIMEOUT_SECONDS) {
                "Python timeout is outside the supported range"
            }

            pythonStartupError?.let { startupError ->
                throw IllegalStateException(
                    "Python runtime initialization failed: ${startupError.message ?: startupError::class.java.simpleName}",
                    startupError
                )
            }
            check(Python.isStarted()) { "Python runtime is not initialized in the executor process" }
            val workspace = File(applicationContext.filesDir, "pee-workspace")
            Python.getInstance().getModule("pee_runtime")
                .callAttr("configure_workspace", workspace.absolutePath)
            Python.getInstance().getModule("pee_runtime")
                .callAttr("run_task", source, timeoutSeconds).toString()
        } catch (error: Exception) {
            if (BuildConfig.DEBUG) Log.e(TAG, "Python task execution failed", error)
            JSONObject()
                .put("exit_code", 1)
                .put("stdout", "")
                .put("stderr", "")
                .put("output_truncated", false)
                .put(
                    "error",
                    JSONObject()
                        .put("type", error::class.java.simpleName)
                        .put("message", (error.message ?: "Python executor failed").take(2000))
                )
                .toString()
        } finally {
            executionFinished.set(true)
            memoryWatchdog.interrupt()
        }

        try {
            reply.send(Message.obtain(null, MSG_RESULT).apply {
                data = android.os.Bundle().apply { putString(KEY_RESULT, response) }
            })
        } catch (_: Exception) {
            // The caller may have timed out and terminated or unbound from us.
        }
        return true
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        executorThread.quitSafely()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PeeExecutorService"
        const val MSG_EXECUTE = 1
        const val MSG_STARTED = 2
        const val MSG_RESULT = 3
        const val MSG_RESOURCE_LIMIT = 4
        const val KEY_SOURCE = "source"
        const val KEY_TIMEOUT_SECONDS = "timeout_seconds"
        const val KEY_RESULT = "result"
        const val DEFAULT_TIMEOUT_SECONDS = 120
        const val MAX_TIMEOUT_SECONDS = 300
        const val MAX_SOURCE_BYTES = 128 * 1024
        const val MAX_PSS_KB = 512 * 1024L
        const val MEMORY_CHECK_INTERVAL_MILLIS = 500L
    }
}

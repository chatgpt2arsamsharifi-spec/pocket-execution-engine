package com.pocketexecutionengine.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Messenger client for the secondary-process Chaquopy executor. */
object PeeExecutorClient {
    suspend fun execute(
        context: Context,
        source: String,
        timeoutSeconds: Int = PeeExecutorService.DEFAULT_TIMEOUT_SECONDS
    ): String {
        require(source.isNotBlank()) { "Python source is empty" }
        require(source.toByteArray(Charsets.UTF_8).size <= PeeExecutorService.MAX_SOURCE_BYTES) {
            "Python source exceeds the 128 KiB limit"
        }
        require(timeoutSeconds in 1..PeeExecutorService.MAX_TIMEOUT_SECONDS) {
            "Python timeout is outside the supported range"
        }

        val timeoutMillis = timeoutSeconds * 1_000L + TERMINATION_GRACE_MILLIS
        val response = withTimeoutOrNull(timeoutMillis) {
            suspendCancellableCoroutine<String> { continuation ->
                val appContext = context.applicationContext
                val remotePid = AtomicInteger(-1)
                val bindLock = Any()
                var bindReturned = false
                var bindAccepted = false
                var unbindRequested = false
                var unbound = false

                lateinit var connection: ServiceConnection
                fun unbind() {
                    val shouldUnbind = synchronized(bindLock) {
                        if (!bindReturned) {
                            unbindRequested = true
                            false
                        } else if (bindAccepted && !unbound) {
                            unbound = true
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldUnbind) {
                        runCatching { appContext.unbindService(connection) }
                    }
                }

                val replyMessenger = Messenger(
                    Handler(Looper.getMainLooper()) { message ->
                        when (message.what) {
                            PeeExecutorService.MSG_STARTED -> {
                                val pid = message.arg1
                                remotePid.set(pid)
                                if (!continuation.isActive && pid > 0) {
                                    Process.killProcess(pid)
                                    unbind()
                                }
                                true
                            }
                            PeeExecutorService.MSG_RESOURCE_LIMIT -> {
                                val pssKb = message.arg1
                                if (continuation.isActive) continuation.resume(resourceLimitEnvelope(pssKb))
                                val pid = remotePid.get()
                                if (pid > 0) Process.killProcess(pid)
                                unbind()
                                true
                            }
                            PeeExecutorService.MSG_RESULT -> {
                                val result = message.data.getString(PeeExecutorService.KEY_RESULT)
                                    ?: errorEnvelope("Executor returned an empty response")
                                if (continuation.isActive) continuation.resume(result)
                                unbind()
                                true
                            }
                            else -> false
                        }
                    }
                )

                connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: android.os.IBinder?) {
                        if (!continuation.isActive) {
                            unbind()
                            return
                        }
                        if (binder == null) {
                            continuation.resumeWithException(
                                IllegalStateException("Python executor service returned no binder")
                            )
                            unbind()
                            return
                        }
                        try {
                            val request = Message.obtain(null, PeeExecutorService.MSG_EXECUTE).apply {
                                data = Bundle().apply {
                                    putString(PeeExecutorService.KEY_SOURCE, source)
                                    putInt(PeeExecutorService.KEY_TIMEOUT_SECONDS, timeoutSeconds)
                                }
                                replyTo = replyMessenger
                            }
                            Messenger(binder).send(request)
                        } catch (error: RemoteException) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                            unbind()
                        }
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(
                                IllegalStateException("Python executor process disconnected")
                            )
                        }
                        unbind()
                    }
                }

                continuation.invokeOnCancellation {
                    val pid = remotePid.get()
                    if (pid > 0) {
                        // Same app UID: terminate only the dedicated executor process.
                        Process.killProcess(pid)
                    }
                    unbind()
                }

                if (!continuation.isActive) return@suspendCancellableCoroutine
                try {
                    val accepted = appContext.bindService(
                        Intent(appContext, PeeExecutorService::class.java),
                        connection,
                        Context.BIND_AUTO_CREATE
                    )
                    val shouldUnbind = synchronized(bindLock) {
                        bindReturned = true
                        bindAccepted = accepted
                        if (unbindRequested && accepted && !unbound) {
                            unbound = true
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldUnbind) {
                        runCatching { appContext.unbindService(connection) }
                    }
                    if (!accepted) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(
                                IllegalStateException("Could not bind to Python executor service")
                            )
                        }
                    } else if (!continuation.isActive) {
                        unbind()
                    }
                } catch (error: Exception) {
                    synchronized(bindLock) {
                        bindReturned = true
                        bindAccepted = false
                    }
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        }

        return response ?: JSONObject()
            .put("exit_code", 1)
            .put("stdout", "")
            .put("stderr", "")
            .put("output_truncated", false)
            .put(
                "error",
                JSONObject()
                    .put("type", "TimeoutError")
                    .put("message", "Executor process did not return before the hard caller deadline")
            )
            .toString()
    }

    private fun resourceLimitEnvelope(pssKb: Int): String = JSONObject()
        .put("exit_code", 1)
        .put("stdout", "")
        .put("stderr", "")
        .put("output_truncated", false)
        .put(
            "error",
            JSONObject()
                .put("type", "ResourceLimitExceeded")
                .put("message", "Executor process exceeded the ${PeeExecutorService.MAX_PSS_KB / 1024} MiB PSS budget (measured ${pssKb / 1024} MiB)")
        )
        .toString()

    private fun errorEnvelope(message: String): String = JSONObject()
        .put("exit_code", 1)
        .put("stdout", "")
        .put("stderr", "")
        .put("output_truncated", false)
        .put("error", JSONObject().put("type", "ExecutorError").put("message", message))
        .toString()

    private const val TERMINATION_GRACE_MILLIS = 5_000L
}

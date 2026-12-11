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
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Messenger client for the secondary-process Chaquopy executor. */
object PeeExecutorClient {
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun openSession(context: Context): PeeExecutorSession {
        val appContext = context.applicationContext
        return suspendCancellableCoroutine { continuation ->
            val bindReturned = AtomicBoolean(false)
            val bindAccepted = AtomicBoolean(false)
            val unbindRequested = AtomicBoolean(false)
            val unbound = AtomicBoolean(false)
            lateinit var connection: ServiceConnection
            val sessionRef = AtomicReference<PeeExecutorSession?>(null)

            fun unbindIfReady() {
                if (!bindReturned.get()) {
                    unbindRequested.set(true)
                    return
                }
                if (bindAccepted.get() && unbound.compareAndSet(false, true)) {
                    runCatching { appContext.unbindService(connection) }
                }
            }

            connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: android.os.IBinder?) {
                    if (!continuation.isActive) {
                        unbindIfReady()
                        return
                    }
                    if (binder == null) {
                        continuation.tryResumeWithException(
                            IllegalStateException("Python executor service returned no binder")
                        )?.let(continuation::completeResume)
                        unbindIfReady()
                        return
                    }
                    val session = PeeExecutorSession({ unbindIfReady() }, Messenger(binder))
                    sessionRef.set(session)
                    val token = continuation.tryResume(session)
                    if (token != null) {
                        continuation.completeResume(token)
                    } else {
                        // Cancellation may win after the initial isActive check.
                        // Close the just-created session so its service binding is not leaked.
                        session.close()
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    sessionRef.get()?.onDisconnected()
                    continuation.tryResumeWithException(
                        IllegalStateException("Python executor process disconnected during bind")
                    )?.let(continuation::completeResume)
                    unbindIfReady()
                }
            }

            continuation.invokeOnCancellation { unbindIfReady() }
            try {
                val accepted = appContext.bindService(
                    Intent(appContext, PeeExecutorService::class.java),
                    connection,
                    Context.BIND_AUTO_CREATE
                )
                bindAccepted.set(accepted)
                bindReturned.set(true)
                if (unbindRequested.get()) unbindIfReady()
                if (!accepted) {
                    continuation.tryResumeWithException(
                        IllegalStateException("Could not bind to Python executor service")
                    )?.let(continuation::completeResume)
                }
            } catch (error: Exception) {
                bindReturned.set(true)
                bindAccepted.set(false)
                continuation.tryResumeWithException(error)?.let(continuation::completeResume)
            }
        }
    }

    /** Convenience API for one-shot callers. Multi-step Tasks should reuse a session. */
    suspend fun execute(
        context: Context,
        source: String,
        timeoutSeconds: Int = PeeExecutorService.DEFAULT_TIMEOUT_SECONDS
    ): String {
        val session = openSession(context)
        return try {
            session.execute(source, timeoutSeconds)
        } finally {
            session.close()
        }
    }
}

/**
 * Holds one Android service binding for a complete Task, preserving Chaquopy's
 * persistent Python namespace between that Task's execution steps.
 */
class PeeExecutorSession internal constructor(
    private val unbindService: () -> Unit,
    private val remote: Messenger
) : AutoCloseable {
    private val requestMutex = Mutex()
    private val closed = AtomicBoolean(false)
    private val remotePid = AtomicInteger(-1)
    private val pending = AtomicReference<CancellableContinuation<String>?>(null)

    private val replyMessenger = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            when (message.what) {
                PeeExecutorService.MSG_STARTED -> {
                    val pid = message.arg1
                    remotePid.set(pid)
                    if (closed.get() && pid > 0) Process.killProcess(pid)
                    true
                }
                PeeExecutorService.MSG_RESOURCE_LIMIT -> {
                    val pssKb = message.arg1
                    pending.getAndSet(null)?.let {
                        if (it.isActive) it.resume(resourceLimitEnvelope(pssKb))
                    }
                    terminateExecutor()
                    true
                }
                PeeExecutorService.MSG_RESULT -> {
                    val result = message.data.getString(PeeExecutorService.KEY_RESULT)
                        ?: errorEnvelope("Executor returned an empty response")
                    pending.getAndSet(null)?.let {
                        if (it.isActive) it.resume(result)
                    }
                    true
                }
                else -> false
            }
        }
    )

    suspend fun execute(
        source: String,
        timeoutSeconds: Int = PeeExecutorService.DEFAULT_TIMEOUT_SECONDS,
        hardDeadlineMillis: Long? = null
    ): String = requestMutex.withLock {
        check(!closed.get()) { "Python executor session is closed" }
        require(source.isNotBlank()) { "Python source is empty" }
        require(source.toByteArray(Charsets.UTF_8).size <= PeeExecutorService.MAX_SOURCE_BYTES) {
            "Python source exceeds the 128 KiB limit"
        }
        require(timeoutSeconds in 1..PeeExecutorService.MAX_TIMEOUT_SECONDS) {
            "Python timeout is outside the supported range"
        }

        val stepDeadlineMillis = timeoutSeconds * 1_000L + TERMINATION_GRACE_MILLIS
        val timeoutMillis = hardDeadlineMillis?.let { minOf(stepDeadlineMillis, it.coerceAtLeast(1L)) }
            ?: stepDeadlineMillis
        val response = withTimeoutOrNull(timeoutMillis) {
            suspendCancellableCoroutine { continuation ->
                pending.set(continuation)
                continuation.invokeOnCancellation {
                    pending.compareAndSet(continuation, null)
                    terminateExecutor()
                }
                if (closed.get()) {
                    pending.compareAndSet(continuation, null)
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            IllegalStateException("Python executor session is closed")
                        )
                    }
                    return@suspendCancellableCoroutine
                }
                try {
                    val request = Message.obtain(null, PeeExecutorService.MSG_EXECUTE).apply {
                        data = Bundle().apply {
                            putString(PeeExecutorService.KEY_SOURCE, source)
                            putInt(PeeExecutorService.KEY_TIMEOUT_SECONDS, timeoutSeconds)
                        }
                        replyTo = replyMessenger
                    }
                    remote.send(request)
                } catch (error: RemoteException) {
                    pending.compareAndSet(continuation, null)
                    if (continuation.isActive) continuation.resumeWithException(error)
                    terminateExecutor()
                }
            }
        }

        response ?: run {
            terminateExecutor()
            timeoutEnvelope()
        }
    }

    private fun terminateExecutor() {
        val pid = remotePid.getAndSet(-1)
        if (pid > 0) Process.killProcess(pid)
        close()
    }

    internal fun onDisconnected() {
        remotePid.set(-1)
        closed.set(true)
        pending.getAndSet(null)?.let {
            if (it.isActive) {
                it.resumeWithException(IllegalStateException("Python executor process disconnected"))
            }
        }
        runCatching { unbindService() }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { unbindService() }
        }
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

    private fun timeoutEnvelope(): String = JSONObject()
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

    private fun errorEnvelope(message: String): String = JSONObject()
        .put("exit_code", 1)
        .put("stdout", "")
        .put("stderr", "")
        .put("output_truncated", false)
        .put("error", JSONObject().put("type", "ExecutorError").put("message", message))
        .toString()

    companion object {
        private const val TERMINATION_GRACE_MILLIS = 5_000L
    }
}

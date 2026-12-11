package com.pocketexecutionengine.app

import java.util.concurrent.TimeUnit

/**
 * Monotonic elapsed-time budget for one remote Task execution.
 * The injected clock keeps the policy deterministic in unit tests.
 */
internal class PeeLinkExecutionBudget(
    maxDurationMillis: Long,
    private val nowNanos: () -> Long = System::nanoTime
) {
    private val startedAtNanos: Long = nowNanos()
    private val durationNanos: Long

    init {
        require(maxDurationMillis > 0) { "Execution budget must be positive" }
        durationNanos = TimeUnit.MILLISECONDS.toNanos(maxDurationMillis)
    }

    private fun elapsedNanos(): Long = (nowNanos() - startedAtNanos).coerceAtLeast(0L)

    fun isExpired(): Boolean = elapsedNanos() >= durationNanos

    fun remainingMillis(): Long =
        TimeUnit.NANOSECONDS.toMillis((durationNanos - elapsedNanos()).coerceAtLeast(0L))
}

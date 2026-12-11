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
    private val deadlineNanos: Long

    init {
        require(maxDurationMillis > 0) { "Execution budget must be positive" }
        val now = nowNanos()
        val durationNanos = TimeUnit.MILLISECONDS.toNanos(maxDurationMillis)
        require(Long.MAX_VALUE - now >= durationNanos) { "Execution budget deadline overflow" }
        deadlineNanos = now + durationNanos
    }

    fun isExpired(): Boolean = nowNanos() >= deadlineNanos

    fun remainingMillis(): Long =
        TimeUnit.NANOSECONDS.toMillis((deadlineNanos - nowNanos()).coerceAtLeast(0L))
}

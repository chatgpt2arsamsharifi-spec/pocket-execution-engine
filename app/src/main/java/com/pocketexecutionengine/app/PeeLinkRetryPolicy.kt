package com.pocketexecutionengine.app

import org.json.JSONObject
import java.time.Duration
import java.time.Instant

/**
 * Deterministic, bounded Task-level retry decisions.
 *
 * max_attempts counts total executions, including the first. Retry is opt-in:
 * the Task must request more than one attempt and the failure must be marked
 * retryable by the execution layer. Transport failures remain WorkManager retries.
 */
data class PeeLinkRetryDecision(
    val shouldRetry: Boolean,
    val attemptsUsed: Int,
    val maxAttempts: Int,
    val nextAttemptAt: Instant?,
    val delaySeconds: Long,
    val terminalReason: String?
)

object PeeLinkRetryPolicy {
    const val DEFAULT_MAX_ATTEMPTS = 1
    const val MAX_ALLOWED_ATTEMPTS = 5
    const val DEFAULT_INITIAL_DELAY_SECONDS = 60L
    const val DEFAULT_MAX_DELAY_SECONDS = 3600L
    const val ABSOLUTE_MAX_DELAY_SECONDS = 86400L

    fun decide(
        policy: JSONObject,
        attemptsUsed: Int,
        retryableFailure: Boolean,
        now: Instant
    ): PeeLinkRetryDecision {
        require(attemptsUsed >= 0) { "attempts_used cannot be negative" }
        val maxAttempts = policy.optInt("max_attempts", DEFAULT_MAX_ATTEMPTS)
        val initialDelay = policy.optLong("initial_delay_seconds", DEFAULT_INITIAL_DELAY_SECONDS)
        val maxDelay = policy.optLong("max_delay_seconds", DEFAULT_MAX_DELAY_SECONDS)
        require(maxAttempts in 1..MAX_ALLOWED_ATTEMPTS) {
            "retry_policy.max_attempts must be between 1 and $MAX_ALLOWED_ATTEMPTS"
        }
        require(initialDelay in 1..ABSOLUTE_MAX_DELAY_SECONDS) {
            "retry_policy.initial_delay_seconds is outside the allowed range"
        }
        require(maxDelay in initialDelay..ABSOLUTE_MAX_DELAY_SECONDS) {
            "retry_policy.max_delay_seconds must be >= initial delay and <= $ABSOLUTE_MAX_DELAY_SECONDS"
        }

        val reason = when {
            !retryableFailure -> "failure_not_retryable"
            attemptsUsed >= maxAttempts -> "maximum_attempts_reached"
            else -> null
        }
        if (reason != null) {
            return PeeLinkRetryDecision(
                shouldRetry = false,
                attemptsUsed = attemptsUsed,
                maxAttempts = maxAttempts,
                nextAttemptAt = null,
                delaySeconds = 0,
                terminalReason = reason
            )
        }

        val exponent = (attemptsUsed - 1).coerceAtLeast(0).coerceAtMost(30)
        val multiplier = 1L shl exponent
        val delay = try {
            Math.multiplyExact(initialDelay, multiplier)
        } catch (_: ArithmeticException) {
            Long.MAX_VALUE
        }.coerceAtMost(maxDelay)

        return PeeLinkRetryDecision(
            shouldRetry = true,
            attemptsUsed = attemptsUsed,
            maxAttempts = maxAttempts,
            nextAttemptAt = now.plusSeconds(delay),
            delaySeconds = delay,
            terminalReason = null
        )
    }

    fun isDue(nextAttemptAt: Instant?, now: Instant): Boolean =
        nextAttemptAt == null || !nextAttemptAt.isAfter(now)
}

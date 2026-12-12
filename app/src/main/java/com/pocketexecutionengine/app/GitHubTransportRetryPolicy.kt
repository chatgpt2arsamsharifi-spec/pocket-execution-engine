package com.pocketexecutionengine.app

import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class GitHubRetryDecision(
    val shouldRetry: Boolean,
    val delayMillis: Long
)

/**
 * Conservative retry policy for idempotent GitHub reads only.
 *
 * Writes (including workflow_dispatch POSTs and Contents API PUTs) are never
 * automatically replayed because their outcome may be ambiguous after a
 * connection failure. Long server-requested rate-limit waits are returned to
 * the caller so WorkManager can retry later instead of sleeping in a worker.
 */
object GitHubTransportRetryPolicy {
    const val MAX_ATTEMPTS = 3
    const val MAX_AUTOMATIC_WAIT_MILLIS = 5_000L
    private const val BASE_DELAY_MILLIS = 500L
    private const val MAX_BACKOFF_MILLIS = 2_000L

    private val transientStatuses = setOf(408, 425, 429, 500, 502, 503, 504)

    fun decide(
        method: String,
        statusCode: Int?,
        headers: Map<String, String>,
        responseBody: String,
        attempt: Int,
        ioFailure: Boolean = false,
        nowEpochSeconds: Long = Instant.now().epochSecond
    ): GitHubRetryDecision {
        if (!method.equals("GET", ignoreCase = true) || attempt !in 1 until MAX_ATTEMPTS) {
            return GitHubRetryDecision(false, 0)
        }

        if (ioFailure) return backoff(attempt)

        val normalized = headers.mapKeys { it.key.lowercase(Locale.ROOT) }
        val rateLimited403 = statusCode == 403 && (
            normalized["x-ratelimit-remaining"] == "0" ||
                responseBody.contains("rate limit", ignoreCase = true)
            )
        if ((statusCode == null || statusCode !in transientStatuses) && !rateLimited403) {
            return GitHubRetryDecision(false, 0)
        }

        val retryAfterSeconds = parseRetryAfterSeconds(normalized["retry-after"], nowEpochSeconds)
        val resetEpoch = normalized["x-ratelimit-reset"]?.trim()?.toLongOrNull()
        val serverDelay = when {
            retryAfterSeconds != null && retryAfterSeconds >= 0 ->
                if (retryAfterSeconds <= MAX_AUTOMATIC_WAIT_MILLIS / 1_000L) retryAfterSeconds * 1_000L else Long.MAX_VALUE
            rateLimited403 && resetEpoch != null -> {
                val seconds = (resetEpoch - nowEpochSeconds).coerceAtLeast(0)
                if (seconds <= MAX_AUTOMATIC_WAIT_MILLIS / 1_000L) seconds * 1_000L else Long.MAX_VALUE
            }
            else -> null
        }
        if (serverDelay != null) {
            return if (serverDelay <= MAX_AUTOMATIC_WAIT_MILLIS) {
                GitHubRetryDecision(true, serverDelay.coerceAtLeast(250L))
            } else {
                GitHubRetryDecision(false, 0)
            }
        }

        return backoff(attempt)
    }

    fun rateLimitRetryAt(
        statusCode: Int,
        headers: Map<String, String>,
        responseBody: String,
        now: Instant = Instant.now()
    ): Instant? {
        val normalized = headers.mapKeys { it.key.lowercase(Locale.ROOT) }
        val rateLimited403 = statusCode == 403 && (
            normalized["x-ratelimit-remaining"] == "0" ||
                responseBody.contains("rate limit", ignoreCase = true)
            )
        if (statusCode != 429 && !rateLimited403) return null

        val retryAfter = parseRetryAfterSeconds(normalized["retry-after"], now.epochSecond)
        val resetEpoch = normalized["x-ratelimit-reset"]?.trim()?.toLongOrNull()
        val delaySeconds = when {
            retryAfter != null && retryAfter > 0 -> retryAfter
            rateLimited403 && resetEpoch != null -> (resetEpoch - now.epochSecond).coerceAtLeast(0)
            else -> return null
        }
        // Keep malformed or implausibly distant server hints from creating
        // effectively permanent WorkManager work.
        if (delaySeconds !in 1..86_400) return null
        return try {
            now.plusSeconds(delaySeconds)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseRetryAfterSeconds(value: String?, nowEpochSeconds: Long): Long? {
        val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        raw.toLongOrNull()?.let { return it.takeIf { seconds -> seconds >= 0 } }
        return try {
            val targetEpochSeconds = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().epochSecond
            (targetEpochSeconds - nowEpochSeconds).coerceAtLeast(0)
        } catch (_: Exception) {
            null
        }
    }

    private fun backoff(attempt: Int): GitHubRetryDecision {
        val multiplier = 1L shl (attempt - 1).coerceAtLeast(0)
        return GitHubRetryDecision(
            shouldRetry = true,
            delayMillis = (BASE_DELAY_MILLIS * multiplier).coerceAtMost(MAX_BACKOFF_MILLIS)
        )
    }
}

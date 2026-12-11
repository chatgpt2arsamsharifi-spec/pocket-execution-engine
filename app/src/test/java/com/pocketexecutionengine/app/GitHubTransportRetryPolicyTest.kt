package com.pocketexecutionengine.app

import org.junit.Assert.*
import org.junit.Test

class GitHubTransportRetryPolicyTest {
    @Test
    fun retriesTransientGetWithBoundedExponentialBackoff() {
        val first = GitHubTransportRetryPolicy.decide("GET", 503, emptyMap(), "", 1)
        val second = GitHubTransportRetryPolicy.decide("GET", 502, emptyMap(), "", 2)
        val finalAttempt = GitHubTransportRetryPolicy.decide("GET", 503, emptyMap(), "", 3)

        assertTrue(first.shouldRetry)
        assertEquals(500L, first.delayMillis)
        assertTrue(second.shouldRetry)
        assertEquals(1_000L, second.delayMillis)
        assertFalse(finalAttempt.shouldRetry)
    }

    @Test
    fun neverReplaysWritesAfterAmbiguousFailures() {
        for (method in listOf("POST", "PUT", "PATCH", "DELETE")) {
            val decision = GitHubTransportRetryPolicy.decide(method, 503, emptyMap(), "", 1)
            assertFalse("$method must not be replayed automatically", decision.shouldRetry)
        }
    }

    @Test
    fun retriesIoFailuresOnlyForGet() {
        val get = GitHubTransportRetryPolicy.decide(
            method = "GET",
            statusCode = null,
            headers = emptyMap(),
            responseBody = "",
            attempt = 1,
            ioFailure = true
        )
        val post = GitHubTransportRetryPolicy.decide(
            method = "POST",
            statusCode = null,
            headers = emptyMap(),
            responseBody = "",
            attempt = 1,
            ioFailure = true
        )

        assertTrue(get.shouldRetry)
        assertEquals(500L, get.delayMillis)
        assertFalse(post.shouldRetry)
    }

    @Test
    fun honorsShortRetryAfterAndDefersLongRateLimitWaits() {
        val short = GitHubTransportRetryPolicy.decide(
            "GET", 429, mapOf("Retry-After" to "3"), "", 1
        )
        val long = GitHubTransportRetryPolicy.decide(
            "GET", 429, mapOf("retry-after" to "60"), "", 1
        )

        assertTrue(short.shouldRetry)
        assertEquals(3_000L, short.delayMillis)
        assertFalse(long.shouldRetry)
    }

    @Test
    fun honorsHttpDateRetryAfterValues() {
        val short = GitHubTransportRetryPolicy.decide(
            method = "GET",
            statusCode = 429,
            headers = mapOf("Retry-After" to "Thu, 01 Jan 1970 00:00:03 GMT"),
            responseBody = "",
            attempt = 1,
            nowEpochSeconds = 0
        )
        val scheduled = GitHubTransportRetryPolicy.rateLimitRetryAt(
            statusCode = 429,
            headers = mapOf("Retry-After" to "Thu, 01 Jan 1970 00:02:00 GMT"),
            responseBody = "",
            now = java.time.Instant.EPOCH
        )

        assertTrue(short.shouldRetry)
        assertEquals(3_000L, short.delayMillis)
        assertEquals(java.time.Instant.ofEpochSecond(120), scheduled)
    }

    @Test
    fun recognizesPrimaryAndSecondaryRateLimitResponses() {
        val primary = GitHubTransportRetryPolicy.decide(
            "GET", 403,
            mapOf("X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to "1005"),
            "",
            1,
            nowEpochSeconds = 1000
        )
        val secondary = GitHubTransportRetryPolicy.decide(
            "GET", 403,
            mapOf("Retry-After" to "2"),
            "You have exceeded a secondary rate limit.",
            1
        )
        val ordinaryForbidden = GitHubTransportRetryPolicy.decide(
            "GET", 403, emptyMap(), "Resource forbidden", 1
        )

        assertTrue(primary.shouldRetry)
        assertEquals(5_000L, primary.delayMillis)
        assertTrue(secondary.shouldRetry)
        assertEquals(2_000L, secondary.delayMillis)
        assertFalse(ordinaryForbidden.shouldRetry)
    }

    @Test
    fun convertsLongRateLimitHintsIntoScheduledWakeTimes() {
        val primary = GitHubTransportRetryPolicy.rateLimitRetryAt(
            statusCode = 403,
            headers = mapOf("X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to "4600"),
            responseBody = "",
            now = java.time.Instant.ofEpochSecond(1000)
        )
        val secondary = GitHubTransportRetryPolicy.rateLimitRetryAt(
            statusCode = 429,
            headers = mapOf("Retry-After" to "120"),
            responseBody = "",
            now = java.time.Instant.ofEpochSecond(1000)
        )
        val ordinaryForbidden = GitHubTransportRetryPolicy.rateLimitRetryAt(
            statusCode = 403,
            headers = emptyMap(),
            responseBody = "Permission denied",
            now = java.time.Instant.ofEpochSecond(1000)
        )

        assertEquals(java.time.Instant.ofEpochSecond(4600), primary)
        assertEquals(java.time.Instant.ofEpochSecond(1120), secondary)
        assertNull(ordinaryForbidden)
    }

    @Test
    fun ignoresInvalidOrUnreasonablyLongRateLimitHints() {
        assertNull(
            GitHubTransportRetryPolicy.rateLimitRetryAt(
                429, mapOf("Retry-After" to "not-a-number"), "", java.time.Instant.EPOCH
            )
        )
        assertNull(
            GitHubTransportRetryPolicy.rateLimitRetryAt(
                429, mapOf("Retry-After" to "999999"), "", java.time.Instant.EPOCH
            )
        )
    }

    @Test
    fun doesNotRetryPermanentErrorsOrExceedAttemptLimit() {
        assertFalse(
            GitHubTransportRetryPolicy.decide("GET", 404, emptyMap(), "", 1).shouldRetry
        )
        assertFalse(
            GitHubTransportRetryPolicy.decide("GET", 503, emptyMap(), "", 3).shouldRetry
        )
    }
}

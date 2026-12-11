package com.pocketexecutionengine.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class PeeLinkRetryPolicyTest {
    private val now = Instant.parse("2026-12-11T12:00:00Z")

    @Test
    fun retriesOnlyWhenFailureIsRetryableAndAttemptsRemain() {
        val policy = JSONObject().put("max_attempts", 3)
        val decision = PeeLinkRetryPolicy.decide(policy, 1, true, now)
        assertTrue(decision.shouldRetry)
        assertEquals(60L, decision.delaySeconds)
        assertEquals(now.plusSeconds(60), decision.nextAttemptAt)
    }

    @Test
    fun defaultsToNoAutomaticTaskRetry() {
        val decision = PeeLinkRetryPolicy.decide(JSONObject(), 1, true, now)
        assertFalse(decision.shouldRetry)
        assertEquals("maximum_attempts_reached", decision.terminalReason)
    }

    @Test
    fun permanentFailureNeverRetries() {
        val policy = JSONObject().put("max_attempts", 5)
        val decision = PeeLinkRetryPolicy.decide(policy, 1, false, now)
        assertFalse(decision.shouldRetry)
        assertEquals("failure_not_retryable", decision.terminalReason)
    }

    @Test
    fun usesCappedExponentialBackoff() {
        val policy = JSONObject()
            .put("max_attempts", 5)
            .put("initial_delay_seconds", 30)
            .put("max_delay_seconds", 100)
        assertEquals(30, PeeLinkRetryPolicy.decide(policy, 1, true, now).delaySeconds)
        assertEquals(60, PeeLinkRetryPolicy.decide(policy, 2, true, now).delaySeconds)
        assertEquals(100, PeeLinkRetryPolicy.decide(policy, 3, true, now).delaySeconds)
        assertEquals(100, PeeLinkRetryPolicy.decide(policy, 4, true, now).delaySeconds)
    }

    @Test
    fun dueCheckDoesNotReleaseEarly() {
        val due = now.plusSeconds(60)
        assertFalse(PeeLinkRetryPolicy.isDue(due, now))
        assertTrue(PeeLinkRetryPolicy.isDue(due, due))
        assertTrue(PeeLinkRetryPolicy.isDue(null, now))
    }

    @Test
    fun rejectsUnsafePolicyBounds() {
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkRetryPolicy.decide(JSONObject().put("max_attempts", 99), 1, true, now)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkRetryPolicy.decide(
                JSONObject().put("initial_delay_seconds", 100).put("max_delay_seconds", 10),
                1, true, now
            )
        }
    }
}

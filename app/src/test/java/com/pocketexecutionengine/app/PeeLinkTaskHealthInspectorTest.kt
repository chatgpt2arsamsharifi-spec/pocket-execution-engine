package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

class PeeLinkTaskHealthInspectorTest {
    private val now = Instant.parse("2026-12-12T03:00:00Z")

    private fun event(
        taskId: String,
        status: String,
        ageMinutes: Long
    ) = PeeLinkQueueActivity(
        eventId = "$taskId-$status-$ageMinutes",
        taskId = taskId,
        status = status,
        updatedAt = now.minus(Duration.ofMinutes(ageMinutes)),
        detail = ""
    )

    @Test
    fun flagsOnlyOldestLatestInProgressTransitions() {
        val events = listOf(
            event("task-running-old1", "running", 20),
            event("task-running-old1", "claimed", 22),
            event("task-running-new1", "running", 5),
            event("task-remote-old01", "remote_claimed", 30),
            event("task-claimed-old01", "claimed", 15),
            event("task-complete-old1", "running", 40),
            event("task-complete-old1", "completed", 35),
            event("task-waiting-old01", "dependency_wait", 60)
        )

        val candidates = PeeLinkTaskHealthInspector.findPotentiallyStalled(events, now)

        assertEquals(
            listOf("task-remote-old01", "task-claimed-old01", "task-running-old1"),
            candidates.map { it.taskId }
        )
        assertEquals("running", candidates.last().lastKnownStatus)
        assertEquals(20 * 60L, candidates.last().ageSeconds)
    }

    @Test
    fun usesCustomThresholdAndNeverFlagsFutureTimestamps() {
        val events = listOf(
            event("task-short-age01", "running", 3),
            event("task-future-0001", "claimed", -5)
        )

        assertEquals(
            1,
            PeeLinkTaskHealthInspector.findPotentiallyStalled(
                events,
                now,
                staleAfter = Duration.ofMinutes(2)
            ).size
        )
        assertTrue(
            PeeLinkTaskHealthInspector.findPotentiallyStalled(
                events,
                now,
                staleAfter = Duration.ofMinutes(10)
            ).isEmpty()
        )
    }

    @Test
    fun rejectsNonPositiveStaleThreshold() {
        try {
            PeeLinkTaskHealthInspector.findPotentiallyStalled(
                emptyList(),
                now,
                staleAfter = Duration.ZERO
            )
            throw AssertionError("Expected invalid threshold rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("positive"))
        }
    }
}

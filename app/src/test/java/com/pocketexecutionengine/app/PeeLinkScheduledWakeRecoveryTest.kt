package com.pocketexecutionengine.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeeLinkScheduledWakeRecoveryTest {
    @Test
    fun clearsMarkerWhenWorkRequestIsMissingOrFinished() {
        assertTrue(PeeLinkScheduledWakeRecovery.shouldClear(
            "2026-12-11T20:00:00Z", "pee-link-wake-1", "pee-link-wake-1", false
        ))
    }

    @Test
    fun retainsMarkerWhileWakeIsEnqueuedOrRunning() {
        assertFalse(PeeLinkScheduledWakeRecovery.shouldClear(
            "2026-12-11T20:00:00Z", "pee-link-wake-1", "pee-link-wake-1", true
        ))
    }

    @Test
    fun doesNotClearAReplacedWakeMarker() {
        assertFalse(PeeLinkScheduledWakeRecovery.shouldClear(
            "2026-12-11T20:00:00Z", "pee-link-wake-1", "pee-link-wake-2", false
        ))
    }

    @Test
    fun clearsMalformedTimestampOrIncompleteMarker() {
        assertTrue(PeeLinkScheduledWakeRecovery.shouldClear(
            "not-an-instant", "pee-link-wake-1", "pee-link-wake-1", true
        ))
        assertTrue(PeeLinkScheduledWakeRecovery.shouldClear(
            "2026-12-11T20:00:00Z", null, "", false
        ))
    }

    @Test
    fun preservesAnEmptyMarker() {
        assertFalse(PeeLinkScheduledWakeRecovery.shouldClear(null, null, "", false))
    }
}

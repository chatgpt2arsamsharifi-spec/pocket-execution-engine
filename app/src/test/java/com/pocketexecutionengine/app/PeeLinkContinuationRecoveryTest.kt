package com.pocketexecutionengine.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeeLinkContinuationRecoveryTest {
    @Test
    fun clearsPendingMarkerWhenNamedWorkIsMissingOrFinished() {
        assertTrue(PeeLinkContinuationRecovery.shouldClear(
            pending = true,
            storedWorkName = "pee-link-continuation-1",
            queriedWorkName = "pee-link-continuation-1",
            hasActiveWork = false
        ))
    }

    @Test
    fun retainsMarkerWhileContinuationIsEnqueuedOrRunning() {
        assertFalse(PeeLinkContinuationRecovery.shouldClear(
            pending = true,
            storedWorkName = "pee-link-continuation-1",
            queriedWorkName = "pee-link-continuation-1",
            hasActiveWork = true
        ))
    }

    @Test
    fun doesNotClearMarkerForDifferentWorkName() {
        assertFalse(PeeLinkContinuationRecovery.shouldClear(
            pending = true,
            storedWorkName = "pee-link-continuation-1",
            queriedWorkName = "pee-link-continuation-2",
            hasActiveWork = false
        ))
    }

    @Test
    fun clearsMalformedPendingMarkerWithoutAWorkName() {
        assertTrue(PeeLinkContinuationRecovery.shouldClear(
            pending = true,
            storedWorkName = null,
            queriedWorkName = "",
            hasActiveWork = false
        ))
    }

    @Test
    fun ignoresAlreadyClearedPendingFlag() {
        assertFalse(PeeLinkContinuationRecovery.shouldClear(
            pending = false,
            storedWorkName = "pee-link-continuation-1",
            queriedWorkName = "pee-link-continuation-1",
            hasActiveWork = false
        ))
    }
}

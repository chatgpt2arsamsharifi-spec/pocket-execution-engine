package com.pocketexecutionengine.app

import java.time.Instant

/** Pure decision for repairing a persisted delayed-wake marker. */
internal object PeeLinkScheduledWakeRecovery {
    fun shouldClear(
        wakeAt: String?,
        storedWorkName: String?,
        queriedWorkName: String,
        hasActiveWork: Boolean
    ): Boolean {
        if (wakeAt.isNullOrBlank() || storedWorkName.isNullOrBlank()) {
            return wakeAt != null || storedWorkName != null
        }
        if (storedWorkName != queriedWorkName) return false
        if (runCatching { Instant.parse(wakeAt) }.isFailure) return true
        return !hasActiveWork
    }
}

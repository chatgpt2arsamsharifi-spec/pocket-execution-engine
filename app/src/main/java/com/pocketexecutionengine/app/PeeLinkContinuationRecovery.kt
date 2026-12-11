package com.pocketexecutionengine.app

/** Pure decision for repairing a persisted continuation marker. */
internal object PeeLinkContinuationRecovery {
    fun shouldClear(
        pending: Boolean,
        storedWorkName: String?,
        queriedWorkName: String,
        hasActiveWork: Boolean
    ): Boolean {
        if (!pending) return false
        if (storedWorkName.isNullOrBlank()) return true
        if (storedWorkName != queriedWorkName) return false
        return !hasActiveWork
    }
}

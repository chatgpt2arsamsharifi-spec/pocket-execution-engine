package com.pocketexecutionengine.app

import java.time.Duration
import java.time.Instant

enum class PeeLinkCrossDeviceState {
    SELF_OWNED,
    OTHER_DEVICE_ACTIVE,
    OTHER_DEVICE_STALE,
    REMOTE_RESULT_TERMINAL,
    REMOTE_RESULT_ACTIVE,
    REMOTE_RESULT_RETRYABLE,
    REMOTE_RESULT_NEEDS_APPROVAL,
    CLAIM_UNAVAILABLE,
    CLAIM_CLOCK_SKEW
}

data class PeeLinkCrossDeviceAssessment(
    val state: PeeLinkCrossDeviceState,
    val activityStatus: String,
    val detail: String,
    val ownerDeviceId: String? = null,
    val ageMinutes: Long? = null,
    val deviceHealth: PeeLinkDeviceHealthState? = null,
    val requiresOwnerReview: Boolean = false,
    val markProcessed: Boolean = false
)

/**
 * Read-only cross-device evidence assessment.
 *
 * A claim marker is an ownership record, not a renewable lease. This engine
 * classifies observations only; it never deletes, rewrites, or takes over a
 * claim and never authorizes a second execution.
 */
object PeeLinkCrossDeviceClaimIntelligence {
    fun assess(
        claim: PeeLinkClaimInspection?,
        result: PeeLinkResult?,
        now: Instant,
        localDeviceId: String,
        heartbeat: PeeLinkDeviceHeartbeat? = null,
        staleAfter: Duration = PeeLinkClaimInspection.STALE_AFTER
    ): PeeLinkCrossDeviceAssessment {
        require(localDeviceId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) {
            "Invalid local device ID"
        }
        require(!staleAfter.isNegative && !staleAfter.isZero) {
            "Stale threshold must be positive"
        }
        if (result != null && claim != null) {
            require(result.taskId == claim.taskId) {
                "Remote Result Task ID does not match claim"
            }
        }

        val owner = claim?.claimedBy
        require(heartbeat == null || heartbeat.deviceId == owner) {
            "Heartbeat device ID does not match the observed claim owner"
        }
        val age = claim?.claimedAt?.let {
            Duration.between(it, now).seconds.coerceAtLeast(0) / 60
        }

        // A validated Result is stronger evidence than claim age or a missing
        // claim marker. Do not lose a terminal remote outcome due to clock skew.
        when (result?.status) {
            PeeLinkStatus.COMPLETED -> return PeeLinkCrossDeviceAssessment(
                PeeLinkCrossDeviceState.REMOTE_RESULT_TERMINAL, "completed",
                "Remote device published a completed Result.",
                owner, age, markProcessed = true
            )
            PeeLinkStatus.FAILED -> if (result?.retryable != true) {
                return PeeLinkCrossDeviceAssessment(
                    PeeLinkCrossDeviceState.REMOTE_RESULT_TERMINAL, "failed",
                    "Remote device published a terminal failed Result.",
                    owner, age, markProcessed = true
                )
            } else {
                return PeeLinkCrossDeviceAssessment(
                    PeeLinkCrossDeviceState.REMOTE_RESULT_RETRYABLE, "retry_wait",
                    "Remote device published a retryable failure; its retry policy remains authoritative.",
                    owner, age
                )
            }
            PeeLinkStatus.CANCELLED -> return PeeLinkCrossDeviceAssessment(
                PeeLinkCrossDeviceState.REMOTE_RESULT_TERMINAL, "cancelled",
                "Remote device published a cancelled Result.",
                owner, age, markProcessed = true
            )
            PeeLinkStatus.NEEDS_APPROVAL -> return PeeLinkCrossDeviceAssessment(
                PeeLinkCrossDeviceState.REMOTE_RESULT_NEEDS_APPROVAL, "needs_approval",
                "Remote execution outcome is ambiguous and requires owner approval.",
                owner, age, requiresOwnerReview = true
            )
            PeeLinkStatus.QUEUED, PeeLinkStatus.CLAIMED, PeeLinkStatus.RUNNING -> return PeeLinkCrossDeviceAssessment(
                PeeLinkCrossDeviceState.REMOTE_RESULT_ACTIVE, "remote_claimed",
                when (result?.status) {
                    PeeLinkStatus.RUNNING -> "Remote device reports that execution is running."
                    PeeLinkStatus.CLAIMED -> "Remote device reports that the Task is claimed."
                    else -> "Remote device reports that the Task is queued."
                },
                owner, age
            )
            null -> Unit
        }

        if (claim == null) {
            return PeeLinkCrossDeviceAssessment(
                PeeLinkCrossDeviceState.CLAIM_UNAVAILABLE,
                "claim_unavailable",
                "Claim marker could not be read; ownership is unknown. No takeover was attempted.",
                requiresOwnerReview = true
            )
        }
        if (claim.claimedAt?.isAfter(now) == true) {
            return PeeLinkCrossDeviceAssessment(
                PeeLinkCrossDeviceState.CLAIM_CLOCK_SKEW,
                "claim_clock_skew",
                "Claim timestamp is ahead of this device clock; freshness cannot be established.",
                ownerDeviceId = owner,
                ageMinutes = age,
                requiresOwnerReview = true
            )
        }
        if (owner == localDeviceId) {
            return PeeLinkCrossDeviceAssessment(
                PeeLinkCrossDeviceState.SELF_OWNED,
                "self_claim_observed",
                "The remote claim marker matches this device; local and remote claim ledgers should be reconciled (age: ${age ?: "unknown"} min).",
                owner, age, requiresOwnerReview = true
            )
        }
        val stale = claim.isStale(now, staleAfter)
        val health = heartbeat?.healthAt(now)
        if (owner != localDeviceId && stale && health == PeeLinkDeviceHealthState.ONLINE) {
            return PeeLinkCrossDeviceAssessment(
                PeeLinkCrossDeviceState.OTHER_DEVICE_ACTIVE,
                "cross_device_owner",
                "Claim is old, but device $owner sent a recent heartbeat (age: ${age ?: "unknown"} min); waiting for its Result.",
                owner, age, deviceHealth = health
            )
        }
        return if (stale) {
            PeeLinkCrossDeviceAssessment(
                PeeLinkCrossDeviceState.OTHER_DEVICE_STALE,
                "stale_claim_review",
                "Claim owned by $owner is ${age ?: "at least ${staleAfter.toMinutes()}"} minutes old. It is not a lease and was not taken over.",
                owner, age, deviceHealth = health, requiresOwnerReview = true
            )
        } else {
            PeeLinkCrossDeviceAssessment(
                PeeLinkCrossDeviceState.OTHER_DEVICE_ACTIVE,
                "cross_device_owner",
                "Task is claimed by $owner (claim age: ${age ?: "unknown"} min); waiting for its Result. Ownership remains unchanged.",
                owner, age, deviceHealth = health
            )
        }
    }
}

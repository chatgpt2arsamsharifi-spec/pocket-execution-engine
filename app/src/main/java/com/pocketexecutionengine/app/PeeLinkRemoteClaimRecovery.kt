package com.pocketexecutionengine.app

import java.time.Instant

data class PeeLinkRemoteClaimResolution(
    val activityStatus: String,
    val detail: String,
    val markProcessed: Boolean
)

/**
 * Reconciles a remote-owned claim with its published Result.
 * This never authorizes takeover or a second execution.
 */
object PeeLinkRemoteClaimRecovery {
    fun resolve(
        claim: PeeLinkClaimInspection?,
        result: PeeLinkResult?,
        now: Instant
    ): PeeLinkRemoteClaimResolution {
        if (result != null && claim != null) {
            require(result.taskId == claim.taskId) {
                "Remote Result Task ID does not match claim"
            }
        }
        when (result?.status) {
            PeeLinkStatus.COMPLETED -> return PeeLinkRemoteClaimResolution(
                "completed", "Remote device published a completed Result", true
            )
            PeeLinkStatus.FAILED -> if (!result.retryable) {
                return PeeLinkRemoteClaimResolution(
                    "failed", "Remote device published a terminal failed Result", true
                )
            } else {
                return PeeLinkRemoteClaimResolution(
                    "retry_wait", "Remote device published a retryable failure; waiting for its retry policy", false
                )
            }
            PeeLinkStatus.CANCELLED -> return PeeLinkRemoteClaimResolution(
                "cancelled", "Remote device published a cancelled Result", true
            )
            PeeLinkStatus.NEEDS_APPROVAL -> return PeeLinkRemoteClaimResolution(
                "needs_approval", "Remote execution was interrupted and requires owner approval", false
            )
            PeeLinkStatus.QUEUED, PeeLinkStatus.CLAIMED, PeeLinkStatus.RUNNING -> {
                // A live remote Result is stronger evidence than the age of its
                // original claim marker, which is not a renewable lease.
                val detail = when (result.status) {
                    PeeLinkStatus.RUNNING -> "Remote device reports that execution is running"
                    PeeLinkStatus.CLAIMED -> "Remote device reports that the Task is claimed"
                    else -> "Remote device reports that the Task is queued"
                }
                return PeeLinkRemoteClaimResolution("remote_claimed", detail, false)
            }
            null -> Unit
        }
        if (claim?.isStale(now) == true) {
            return PeeLinkRemoteClaimResolution(
                "stale_claim_review",
                "Claim by ${claim.claimedBy} is at least ${PeeLinkClaimInspection.STALE_AFTER.toMinutes()} minutes old; no automatic takeover was attempted",
                false
            )
        }
        val detail = if (claim != null) {
            "Claimed by ${claim.claimedBy}; no terminal Result is available"
        } else {
            "Claim exists but its owner or timestamp could not be read"
        }
        return PeeLinkRemoteClaimResolution("remote_claimed", detail, false)
    }
}

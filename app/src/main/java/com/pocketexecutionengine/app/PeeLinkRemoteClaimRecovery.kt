package com.pocketexecutionengine.app

import java.time.Instant

data class PeeLinkRemoteClaimResolution(
    val activityStatus: String,
    val detail: String,
    val markProcessed: Boolean
)

/**
 * Compatibility facade for remote-claim recovery. Classification is delegated
 * to the read-only cross-device intelligence engine.
 */
object PeeLinkRemoteClaimRecovery {
    fun resolve(
        claim: PeeLinkClaimInspection?,
        result: PeeLinkResult?,
        now: Instant,
        localDeviceId: String = "local-device-unavailable",
        heartbeat: PeeLinkDeviceHeartbeat? = null
    ): PeeLinkRemoteClaimResolution {
        val assessment = PeeLinkCrossDeviceClaimIntelligence.assess(
            claim = claim,
            result = result,
            now = now,
            localDeviceId = localDeviceId,
            heartbeat = heartbeat
        )
        return PeeLinkRemoteClaimResolution(
            activityStatus = assessment.activityStatus,
            detail = assessment.detail,
            markProcessed = assessment.markProcessed
        )
    }
}

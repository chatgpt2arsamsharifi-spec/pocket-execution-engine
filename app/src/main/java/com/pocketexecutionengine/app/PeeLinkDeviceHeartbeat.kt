package com.pocketexecutionengine.app

import org.json.JSONObject
import java.time.Duration
import java.time.Instant

enum class PeeLinkDeviceHealthState {
    ONLINE,
    STALE,
    CLOCK_SKEW,
    UNAVAILABLE
}

data class PeeLinkDeviceHeartbeat(
    val deviceId: String,
    val lastSeenAt: Instant,
    val appState: String
) {
    fun toJson(): JSONObject {
        require(DEVICE_ID.matches(deviceId)) { "Invalid heartbeat device ID" }
        require(appState in APP_STATES) { "Invalid heartbeat app state" }
        return JSONObject()
            .put("protocol_version", PeeLinkTask.CURRENT_VERSION)
            .put("device_id", deviceId)
            .put("last_seen_at", lastSeenAt.toString())
            .put("app_state", appState)
    }

    fun healthAt(
        now: Instant,
        onlineWindow: Duration = DEFAULT_ONLINE_WINDOW
    ): PeeLinkDeviceHealthState {
        require(!onlineWindow.isNegative && !onlineWindow.isZero)
        if (lastSeenAt.isAfter(now.plusSeconds(MAX_CLOCK_SKEW_SECONDS))) {
            return PeeLinkDeviceHealthState.CLOCK_SKEW
        }
        val age = Duration.between(lastSeenAt, now)
        return if (age <= onlineWindow) PeeLinkDeviceHealthState.ONLINE
        else PeeLinkDeviceHealthState.STALE
    }

    companion object {
        val DEFAULT_ONLINE_WINDOW: Duration = Duration.ofMinutes(30)
        const val MAX_CLOCK_SKEW_SECONDS = 5 * 60L
        private val DEVICE_ID = Regex("[A-Za-z0-9._:-]{8,128}")
        private val APP_STATES = setOf("idle", "polling", "working", "recovering")

        fun create(deviceId: String, now: Instant, appState: String = "idle") =
            PeeLinkDeviceHeartbeat(deviceId, now, appState).also {
                require(DEVICE_ID.matches(deviceId))
                require(appState in APP_STATES)
            }

        fun fromJson(json: JSONObject, expectedDeviceId: String): PeeLinkDeviceHeartbeat {
            require(json.optString("protocol_version") == PeeLinkTask.CURRENT_VERSION) {
                "Unsupported device heartbeat protocol version"
            }
            val deviceId = json.optString("device_id")
            require(DEVICE_ID.matches(deviceId) && deviceId == expectedDeviceId) {
                "Heartbeat device ID does not match its repository path"
            }
            val lastSeen = Instant.parse(json.getString("last_seen_at"))
            val state = json.optString("app_state")
            require(state in APP_STATES) { "Invalid device heartbeat state" }
            return PeeLinkDeviceHeartbeat(deviceId, lastSeen, state)
        }
    }
}

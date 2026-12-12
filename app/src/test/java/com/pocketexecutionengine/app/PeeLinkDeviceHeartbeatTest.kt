package com.pocketexecutionengine.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class PeeLinkDeviceHeartbeatTest {
    private val now = Instant.parse("2026-12-12T14:00:00Z")
    private val id = "device-health-0001"

    @Test fun recentHeartbeatMeansOnline() {
        val heartbeat = PeeLinkDeviceHeartbeat.create(id, now.minusSeconds(60), "working")
        assertEquals(PeeLinkDeviceHealthState.ONLINE, heartbeat.healthAt(now))
    }

    @Test fun oldHeartbeatMeansStale() {
        val heartbeat = PeeLinkDeviceHeartbeat.create(id, now.minusSeconds(31 * 60L))
        assertEquals(PeeLinkDeviceHealthState.STALE, heartbeat.healthAt(now))
    }

    @Test fun futureHeartbeatBeyondToleranceMeansClockSkew() {
        val heartbeat = PeeLinkDeviceHeartbeat.create(id, now.plusSeconds(6 * 60L))
        assertEquals(PeeLinkDeviceHealthState.CLOCK_SKEW, heartbeat.healthAt(now))
    }

    @Test fun heartbeatRoundTripsAndChecksPathIdentity() {
        val original = PeeLinkDeviceHeartbeat.create(id, now, "recovering")
        val parsed = PeeLinkDeviceHeartbeat.fromJson(original.toJson(), id)
        assertEquals(original, parsed)
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkDeviceHeartbeat.fromJson(original.toJson(), "device-other-0001")
        }
    }

    @Test fun directConstructionCannotSerializeInvalidDeviceIdentity() {
        val invalid = PeeLinkDeviceHeartbeat("../other", now, "polling")
        assertThrows(IllegalArgumentException::class.java) { invalid.toJson() }
    }

    @Test fun invalidStateIsRejected() {
        val json = JSONObject()
            .put("protocol_version", PeeLinkTask.CURRENT_VERSION)
            .put("device_id", id)
            .put("last_seen_at", now.toString())
            .put("app_state", "secret-data")
        assertThrows(IllegalArgumentException::class.java) {
            PeeLinkDeviceHeartbeat.fromJson(json, id)
        }
    }
}

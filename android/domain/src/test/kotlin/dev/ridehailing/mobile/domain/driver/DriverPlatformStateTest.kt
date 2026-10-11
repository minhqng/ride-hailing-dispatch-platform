package dev.ridehailing.mobile.domain.driver

import dev.ridehailing.mobile.domain.location.LocationSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverPlatformStateTest {

    @Test
    fun defaultState_isInitializedCorrectly() {
        val state = DriverPlatformState()
        assertEquals(PermissionState.NotDetermined, state.permissionState)
        assertEquals(LocationServiceState.Disabled, state.locationServiceState)
        assertEquals(TrackingState.Stopped, state.trackingState)
        assertNull(state.lastKnownSample)
    }

    @Test
    fun permissionAndTrackingDimensions_remainIndependent() {
        // Precise granted but tracking stopped
        val grantedStopped = DriverPlatformState(
            permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
            locationServiceState = LocationServiceState.Enabled,
            trackingState = TrackingState.Stopped
        )
        assertEquals(TrackingState.Stopped, grantedStopped.trackingState)
        assertEquals(PermissionState.Granted(LocationPrecision.PRECISE), grantedStopped.permissionState)

        // Tracking running while permission is approximate
        val runningApprox = DriverPlatformState(
            permissionState = PermissionState.Granted(LocationPrecision.APPROXIMATE),
            locationServiceState = LocationServiceState.Enabled,
            trackingState = TrackingState.Running(sessionId = "sess-1", startedAt = 1000L)
        )
        assertTrue(runningApprox.trackingState is TrackingState.Running)
        assertEquals(PermissionState.Granted(LocationPrecision.APPROXIMATE), runningApprox.permissionState)
    }

    @Test
    fun sampleUpdate_retainsPlatformDimensions() {
        val sample = LocationSample(
            messageId = "m-1",
            deviceSessionId = "sess-1",
            sequenceNo = 0L,
            latitude = 10.0,
            longitude = 106.0,
            capturedAt = 2000L
        )
        val state = DriverPlatformState(
            permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
            locationServiceState = LocationServiceState.Enabled,
            trackingState = TrackingState.Running(sessionId = "sess-1", startedAt = 1000L),
            lastKnownSample = sample
        )
        assertEquals(sample, state.lastKnownSample)
        assertEquals("sess-1", (state.trackingState as TrackingState.Running).sessionId)
    }
}

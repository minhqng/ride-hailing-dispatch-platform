package dev.ridehailing.mobile.navigation

import dev.ridehailing.mobile.domain.driver.TrackingState
import org.junit.Assert.assertEquals
import org.junit.Test

class ForegroundTrackingActionTest {

    @Test
    fun `Running starts the service only when it is not already running`() {
        assertEquals(
            ForegroundTrackingAction.Start,
            foregroundTrackingAction(TrackingState.Running("session-1", 1L), serviceRunning = false)
        )
        assertEquals(
            ForegroundTrackingAction.None,
            foregroundTrackingAction(TrackingState.Running("session-1", 1L), serviceRunning = true)
        )
    }

    @Test
    fun `non-running tracking releases a service that outlived it`() {
        for (state in listOf(
            TrackingState.Stopped,
            TrackingState.Stopping,
            TrackingState.Error("capture failed"),
            TrackingState.RecoveryRequired("rotation")
        )) {
            assertEquals(
                "$state must stop a running service",
                ForegroundTrackingAction.Stop,
                foregroundTrackingAction(state, serviceRunning = true)
            )
            assertEquals(
                "$state must not start a service",
                ForegroundTrackingAction.None,
                foregroundTrackingAction(state, serviceRunning = false)
            )
        }
    }

    @Test
    fun `Starting never starts or stops the foreground service`() {
        assertEquals(
            ForegroundTrackingAction.None,
            foregroundTrackingAction(TrackingState.Starting, serviceRunning = false)
        )
        assertEquals(
            ForegroundTrackingAction.None,
            foregroundTrackingAction(TrackingState.Starting, serviceRunning = true)
        )
    }
}

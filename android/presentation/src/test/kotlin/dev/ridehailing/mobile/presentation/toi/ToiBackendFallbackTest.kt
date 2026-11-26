package dev.ridehailing.mobile.presentation.toi

import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Without both injected tokens the demo must behave exactly as today. */
class ToiBackendFallbackTest {
    @Test
    fun noTokens_keepsLocalMatchingFlow() {
        val state = ToiDemoState()

        assertFalse(state.isBackend)
        assertTrue(state.route.isNotEmpty())
        assertEquals(ToiRouteState.Idle, state.routeState)

        state.confirmBooking()
        assertEquals(ToiTripStage.Searching, state.tripStage)
        assertEquals(ToiDemoScreen.Matching, state.screen)

        state.assignDriver()
        assertEquals(ToiTripStage.DriverAssigned, state.tripStage)
        assertEquals(ToiDemoScreen.ActiveTrip, state.screen)
    }

    @Test
    fun noTokens_keepsLocalDriverLifecycle() {
        val state = ToiDemoState()
        state.switchToDriver()

        state.acceptOffer()
        assertEquals(ToiTripStage.DriverAssigned, state.tripStage)
        assertEquals(ToiDemoScreen.DriverPickup, state.screen)

        state.arrivePickup()
        state.startDriverTrip()
        assertEquals(ToiTripStage.InTrip, state.tripStage)

        state.completeDriverTrip()
        assertEquals(ToiTripStage.Completed, state.tripStage)
        assertEquals(ToiDemoScreen.DriverComplete, state.screen)
    }

    @Test
    fun partialSession_staysLocal() {
        val riderOnly = ToiBackendSession(
            gateway = "http://10.0.2.2:8080",
            riderToken = "rider-token",
            driverToken = "",
            driverId = "driver-a",
            driverSessionEpoch = 1,
            driverSessionId = "session",
        )
        val state = ToiDemoState(backendSession = riderOnly)

        assertFalse(state.isBackend)
        state.confirmBooking()
        assertEquals(ToiDemoScreen.Matching, state.screen)
        assertEquals(ToiTripStage.Searching, state.tripStage)
    }

    @Test
    fun routeFailure_keepsLocalGeometryAndFlagsFallback() {
        val resolution = resolveToiRoute(
            fallbackRoute = ToiDemoData.route,
            fallbackDistanceKm = 4.3,
            fallbackDurationSeconds = 12.0,
            result = Result.failure(IOException("offline")),
        )

        assertEquals(ToiDemoData.route, resolution.points)
        assertEquals(4.3, resolution.distanceKm, 0.0001)
        assertEquals(12.0, resolution.durationSeconds, 0.0001)
        assertEquals(ToiRouteState.Fallback, resolution.state)
        assertEquals("demo", resolution.source)
    }
}

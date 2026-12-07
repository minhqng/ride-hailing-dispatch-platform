package dev.ridehailing.mobile.domain.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the production capture contract to the server's eligibility deadline.
 *
 * Matching measures freshness from the **device** capture timestamp against a
 * 60 s window (`CandidateEligibility` + `NearbyDrivers`), so the defaults below
 * are not tuning preferences: they are what keeps an online, stationary Driver
 * matchable at all.
 */
class LocationCaptureConfigTest {

    private companion object {
        /** `NearbyDrivers` freshness threshold: 60 s, measured from device capture. */
        const val FRESHNESS_WINDOW_MILLIS = 60_000L

        /** Minimum fixes that must fit inside one window to absorb one loss. */
        const val MIN_FIXES_PER_WINDOW = 4
    }

    @Test
    fun `defaults deliver several fixes inside one freshness window`() {
        val config = LocationCaptureConfig()
        val fixesPerWindow = FRESHNESS_WINDOW_MILLIS / config.intervalMillis
        assertTrue(
            "A default capture interval of ${config.intervalMillis} ms fits only $fixesPerWindow fixes " +
                "into the ${FRESHNESS_WINDOW_MILLIS} ms freshness window; at least $MIN_FIXES_PER_WINDOW " +
                "are required so one lost fix or a slow acquisition cannot age a stationary Driver out.",
            fixesPerWindow >= MIN_FIXES_PER_WINDOW
        )
    }

    @Test
    fun `defaults never gate delivery on physical displacement`() {
        assertEquals(
            "requestLocationUpdates withholds delivery until the device moves minDistanceMeters, " +
                "so any positive default silences a stationary online Driver",
            0f,
            LocationCaptureConfig().minDistanceMeters,
            0f
        )
    }

    @Test
    fun `defaults keep the fastest interval inside the delivery interval`() {
        val config = LocationCaptureConfig()
        assertTrue(config.fastestIntervalMillis in 1..config.intervalMillis)
    }

    @Test
    fun `explicit capture values still validate unchanged`() {
        val config = LocationCaptureConfig(
            intervalMillis = 3_000L,
            minDistanceMeters = 2.0f,
            fastestIntervalMillis = 1_000L
        )
        assertEquals(3_000L, config.intervalMillis)
        assertEquals(2.0f, config.minDistanceMeters, 0f)
        assertEquals(1_000L, config.fastestIntervalMillis)
    }
}

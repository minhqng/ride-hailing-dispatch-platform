package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.DriverLocationSnapshot
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure proofs for the Rider active-trip remaining-time estimate.
 *
 * The estimator must never invent a Driver position: missing, malformed or
 * stale location input yields null, while a fresh real location yields the
 * 20 km/h urban estimate that the screen renders with a "~".
 */
class RiderTripEtaTest {

    private val pickup = GeoPoint(10.772, 106.698)
    private val dropoff = GeoPoint(10.818, 106.652)
    private val capturedAt = "2026-12-08T02:00:00Z"
    private val capturedAtMillis = Instant.parse(capturedAt).toEpochMilli()

    private fun info(state: String) = RiderActiveTripUiState.ActiveTripInfo(
        tripId = "trip-eta-1",
        statusVersion = 3L,
        matchingRound = 0,
        assignedDriverId = "driver-a",
        reservationId = "res-1",
        fareAmountMinor = 49_000L,
        fareCurrency = "VND",
        pickup = pickup,
        dropoff = dropoff,
        state = state
    )

    private fun driver(latitude: Double, longitude: Double, captured: String? = capturedAt) =
        DriverLocationSnapshot(
            driverId = "driver-a",
            point = GeoPoint(latitude, longitude),
            capturedAt = captured
        )

    private fun at(secondsAfterCapture: Long): Long = capturedAtMillis + secondsAfterCapture * 1_000L

    @Test
    fun `en route driver gets a twenty kilometre per hour urban estimate`() {
        // 0.01 degrees latitude ≈ 1.11 km → 3.34 min at 20 km/h → 4 minutes.
        val estimate = RiderTripEta.estimate(
            state = RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED")),
            driver = driver(10.782, 106.698),
            nowEpochMillis = at(30),
        )

        assertNotNull(estimate)
        val eta = estimate!!
        assertEquals(RiderEtaTarget.PICKUP, eta.target)
        assertEquals(4, eta.minutes)
        assertFalse(eta.routeBased)
        assertEquals("Tài xế còn ~4 phút", RiderTripEta.headline(eta))
        assertTrue(RiderTripEta.detail(eta).startsWith("~1,1 km"))
        assertTrue(RiderTripEta.detail(eta).contains("ước tính"))
    }

    @Test
    fun `reserved and ready states use the same pickup estimate`() {
        val location = driver(10.782, 106.698)
        val reserved = RiderTripEta.estimate(
            RiderActiveTripUiState.Assigned(info("DRIVER_RESERVED")),
            location,
            nowEpochMillis = at(0)
        )
        val ready = RiderTripEta.estimate(
            RiderActiveTripUiState.ReadyToStart(info("READY_TO_START")),
            location,
            nowEpochMillis = at(0)
        )

        assertNotNull(reserved)
        assertNotNull(ready)
        assertEquals(RiderEtaTarget.PICKUP, reserved!!.target)
        assertEquals(RiderEtaTarget.PICKUP, ready!!.target)
    }

    @Test
    fun `in progress estimates to the dropoff`() {
        val estimate = RiderTripEta.estimate(
            state = RiderActiveTripUiState.InProgress(info("IN_PROGRESS")),
            driver = driver(10.782, 106.698),
            nowEpochMillis = at(10),
        )

        assertNotNull(estimate)
        val eta = estimate!!
        assertEquals(RiderEtaTarget.DROPOFF, eta.target)
        assertTrue(eta.minutes > 0)
        assertTrue(RiderTripEta.headline(eta).startsWith("Còn ~"))
        assertTrue(RiderTripEta.headline(eta).endsWith("phút tới điểm trả"))
    }

    @Test
    fun `loaded route replaces straight line for the riding leg`() {
        val route = listOf(
            GeoPoint(10.782, 106.698),
            GeoPoint(10.782, 106.652),
            dropoff,
        )
        val location = driver(10.782, 106.698)
        val straight = RiderTripEta.estimate(
            state = RiderActiveTripUiState.InProgress(info("IN_PROGRESS")),
            driver = location,
            routePoints = emptyList(),
            nowEpochMillis = at(0),
        )
        val routed = RiderTripEta.estimate(
            state = RiderActiveTripUiState.InProgress(info("IN_PROGRESS")),
            driver = location,
            routePoints = route,
            nowEpochMillis = at(0),
        )

        assertNotNull(straight)
        assertNotNull(routed)
        val straightEta = straight!!
        val routedEta = routed!!
        assertFalse(straightEta.routeBased)
        assertTrue(routedEta.routeBased)
        assertTrue(routedEta.distanceMeters > straightEta.distanceMeters)
        assertTrue(RiderTripEta.detail(routedEta).contains("theo lộ trình"))
    }

    @Test
    fun `matching never carries an estimate without an assignment`() {
        assertNull(
            RiderTripEta.estimate(
                state = RiderActiveTripUiState.Matching(info("MATCHING")),
                driver = driver(10.782, 106.698),
                nowEpochMillis = at(0)
            )
        )
        assertNull(
            RiderTripEta.estimate(
                state = RiderActiveTripUiState.Completed(info("COMPLETED")),
                driver = driver(10.782, 106.698),
                nowEpochMillis = at(0)
            )
        )
    }

    @Test
    fun `missing location or timestamp hides the estimate`() {
        val state = RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED"))
        assertNull(RiderTripEta.estimate(state, null, nowEpochMillis = at(0)))
        assertNull(
            RiderTripEta.estimate(
                state,
                driver(10.782, 106.698, captured = null),
                nowEpochMillis = at(0)
            )
        )
        assertNull(
            RiderTripEta.estimate(
                state,
                driver(10.782, 106.698, captured = "not-a-timestamp"),
                nowEpochMillis = at(0)
            )
        )
    }

    @Test
    fun `location from another driver never feeds the estimate`() {
        val state = RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED"))
        val foreign = DriverLocationSnapshot(
            driverId = "driver-b",
            point = GeoPoint(10.782, 106.698),
            capturedAt = capturedAt
        )

        assertNull(RiderTripEta.estimate(state, foreign, nowEpochMillis = at(0)))
    }

    @Test
    fun `location older than two minutes hides the estimate`() {
        val state = RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED"))
        val location = driver(10.782, 106.698)

        assertNotNull(
            RiderTripEta.estimate(
                state,
                location,
                nowEpochMillis = at(RiderTripEta.MAX_LOCATION_AGE_MILLIS / 1_000L)
            )
        )
        assertNull(
            RiderTripEta.estimate(
                state,
                location,
                nowEpochMillis = at(RiderTripEta.MAX_LOCATION_AGE_MILLIS / 1_000L + 1L)
            )
        )
    }

    @Test
    fun `driver at the pickup reports arrival instead of zero minutes`() {
        val estimate = RiderTripEta.estimate(
            state = RiderActiveTripUiState.Accepted(info("DRIVER_ARRIVED")),
            driver = driver(pickup.latitude, pickup.longitude),
            nowEpochMillis = at(0),
        )

        assertNotNull(estimate)
        val eta = estimate!!
        assertEquals(0, eta.minutes)
        assertEquals("Tài xế đã ở điểm hẹn", RiderTripEta.headline(eta))
    }

    @Test
    fun `distance labels use metres below one kilometre and comma decimals above`() {
        assertEquals("0 m", RiderTripEta.formatDistance(0.0))
        assertEquals("600 m", RiderTripEta.formatDistance(600.0))
        assertEquals("1,2 km", RiderTripEta.formatDistance(1_234.0))
        assertEquals("12,3 km", RiderTripEta.formatDistance(12_345.0))
    }

    @Test
    fun `capturedAt accepts both server ISO shapes and rejects blanks`() {
        assertEquals(capturedAtMillis, RiderTripEta.parseCapturedAtMillis(capturedAt))
        assertEquals(
            Instant.parse("2026-12-08T09:00:00+07:00").toEpochMilli(),
            RiderTripEta.parseCapturedAtMillis("2026-12-08T09:00:00+07:00")
        )
        assertNull(RiderTripEta.parseCapturedAtMillis(null))
        assertNull(RiderTripEta.parseCapturedAtMillis(" "))
    }
}

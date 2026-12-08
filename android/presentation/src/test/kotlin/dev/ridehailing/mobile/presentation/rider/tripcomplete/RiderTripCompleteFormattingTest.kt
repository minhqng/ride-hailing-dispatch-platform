package dev.ridehailing.mobile.presentation.rider.tripcomplete

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.presentation.rider.activetrip.DriverProfileUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Post-trip copy proofs: the driver card reads the canonical profile, a known
 * name never becomes "Đang cập nhật", loading is distinct from "no ratings
 * yet", and the receipt/rating visibility follows the completed server state.
 */
class RiderTripCompleteFormattingTest {

    private fun profile(
        displayName: String? = "Nguyen Minh",
        ratingAverage: Double? = null,
        ratingCount: Int = 0
    ) = DriverProfileSnapshot(
        driverId = "driver-a",
        displayName = displayName,
        vehicleModel = "Honda Vision",
        vehicleColor = "Trắng",
        vehiclePlate = "29A-123.45",
        ratingAverage = ratingAverage,
        ratingCount = ratingCount
    )

    private fun receipt(
        state: String = "COMPLETED",
        rating: RideRating? = null,
        totalMinor: Long = 20_000L
    ) = RideReceipt(
        tripId = "trip-1",
        state = state,
        serviceTier = "CAR",
        paymentMethod = "CASH",
        pickup = GeoPoint(10.0, 106.0),
        dropoff = GeoPoint(10.1, 106.1),
        distanceKm = 4.3,
        fareMinor = totalMinor,
        tipMinor = 0L,
        discountMinor = 0L,
        totalMinor = totalMinor,
        chargedMinor = totalMinor,
        currency = "VND",
        paymentAuthorized = true,
        paymentStatus = "CASH_COLLECTED",
        driverId = "driver-a",
        requestedAt = "2026-12-09T08:00:00Z",
        completedAt = "2026-12-09T08:20:00Z",
        rating = rating
    )

    @Test
    fun `a known driver name comes from the canonical profile`() {
        assertEquals("Nguyen Minh", RiderTripCompleteFormat.driverName(profile()))
        assertEquals(
            "Nguyen Minh",
            RiderTripCompleteFormat.driverName(
                DriverProfileUiState.Loaded(profile(displayName = "  Nguyen Minh  "))
            )
        )
    }

    @Test
    fun `only a missing or loading name reads the placeholder`() {
        assertEquals(
            "Đang cập nhật",
            RiderTripCompleteFormat.driverName(profile(displayName = "  "))
        )
        assertEquals(
            "Đang cập nhật",
            RiderTripCompleteFormat.driverName(DriverProfileUiState.Loading)
        )
        // No real profile means the card is hidden instead of claiming a name.
        assertNull(RiderTripCompleteFormat.driverName(DriverProfileUiState.Unavailable))
        assertNull(RiderTripCompleteFormat.driverName(DriverProfileUiState.Unknown))
    }

    @Test
    fun `loading is distinct from a driver with no ratings`() {
        assertEquals(
            "Chưa có đánh giá",
            RiderTripCompleteFormat.driverRating(profile(ratingAverage = null, ratingCount = 0))
        )
        assertEquals(
            "Đang cập nhật",
            RiderTripCompleteFormat.driverRating(DriverProfileUiState.Loading)
        )
        assertEquals(
            "Đang cập nhật",
            RiderTripCompleteFormat.driverRating(
                profile(ratingAverage = null, ratingCount = 3)
            )
        )
        assertNull(RiderTripCompleteFormat.driverRating(DriverProfileUiState.Failed))
        assertEquals(
            "4,9 · 128 đánh giá",
            RiderTripCompleteFormat.driverRating(
                profile(ratingAverage = 4.9, ratingCount = 128)
            )
        )
    }

    @Test
    fun `post-trip fare uses the shared currency formatter`() {
        assertEquals("20.000 ₫", RiderTripCompleteFormat.fareLabel(receipt()))
        assertFalse(RiderTripCompleteFormat.fareLabel(receipt())!!.contains("VND"))
        assertNull(RiderTripCompleteFormat.fareLabel(null))
    }

    @Test
    fun `only a completed receipt is shown and rateable`() {
        assertTrue(RiderTripCompleteFormat.receiptVisible(receipt()))
        assertFalse(RiderTripCompleteFormat.receiptVisible(receipt(state = "CANCELLED")))
        assertFalse(RiderTripCompleteFormat.receiptVisible(receipt(state = "MATCH_FAILED")))
        assertFalse(RiderTripCompleteFormat.receiptVisible(null))

        assertTrue(RiderTripCompleteFormat.canRate(receipt()))
        assertFalse(RiderTripCompleteFormat.canRate(receipt(state = "CANCELLED")))
        assertFalse(
            RiderTripCompleteFormat.canRate(
                receipt(
                    rating = RideRating(
                        tripId = "trip-1",
                        stars = 5,
                        tipMinor = 0L,
                        driverId = "driver-a",
                        createdAt = "2026-12-09T08:21:00Z"
                    )
                )
            )
        )
    }

    @Test
    fun `rating copy separates empty from submitted`() {
        assertEquals("Chưa có đánh giá", RiderTripCompleteFormat.ratingSummary(null))
        assertEquals(
            "Bạn đã đánh giá 4/5",
            RiderTripCompleteFormat.ratingSummary(
                RideRating(
                    tripId = "trip-1",
                    stars = 4,
                    tipMinor = 5_000L,
                    driverId = "driver-a",
                    createdAt = "2026-12-09T08:21:00Z"
                )
            )
        )
    }
}

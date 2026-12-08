package dev.ridehailing.mobile.presentation.rider.history

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.presentation.geocode.PlaceLabel
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * Presentation-only formatting oracle for the redesigned history surface.
 * It proves that server values are formatted or passed through verbatim and
 * that rating eligibility is limited to COMPLETED trips without a rating.
 */
class RiderTripHistoryFormattingTest {

    private fun receipt(
        state: String = "COMPLETED",
        rating: RideRating? = null
    ) = RideReceipt(
        tripId = "trip-1",
        state = state,
        serviceTier = "CAR",
        paymentMethod = "CARD",
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        distanceKm = 7.17,
        fareMinor = 152000L,
        tipMinor = 10000L,
        discountMinor = 0L,
        totalMinor = 162000L,
        chargedMinor = 162000L,
        currency = "VND",
        paymentAuthorized = true,
        paymentStatus = "CAPTURED",
        driverId = "driver-a",
        requestedAt = "2026-11-27T08:00:00Z",
        completedAt = "2026-11-27T08:10:00Z",
        rating = rating
    )

    @Test
    fun `known server states map to Vietnamese labels and unknown states pass through`() {
        assertEquals("Đã hoàn thành", historyStatusLabel("COMPLETED"))
        assertEquals("Đang di chuyển", historyStatusLabel("IN_PROGRESS"))
        assertEquals("Đã huỷ", historyStatusLabel("CANCELLED"))
        assertEquals("Không tìm thấy tài xế", historyStatusLabel("MATCH_FAILED"))
        // The history endpoint returns live trips too, so an arrived driver must
        // never surface as the raw server token.
        assertEquals("Tài xế đã đến", historyStatusLabel("DRIVER_ARRIVED"))
        assertEquals("Tài xế đã nhận chuyến", historyStatusLabel("DRIVER_ACCEPTED"))
        assertEquals("SOME_FUTURE_STATE", historyStatusLabel("SOME_FUTURE_STATE"))
    }

    @Test
    fun `service tiers map to the booking vocabulary without inventing an unknown tier`() {
        assertEquals("Xe máy", historyServiceLabel("MOTORBIKE"))
        assertEquals("Ô tô", historyServiceLabel("CAR"))
        assertEquals("Xe lớn", historyServiceLabel("LARGE_CAR"))
        assertEquals("Chuyến TỚI", historyServiceLabel(null))
        assertEquals("FUTURE_TIER", historyServiceLabel("FUTURE_TIER"))
    }

    @Test
    fun `timestamps render in the device zone and unparseable values stay verbatim`() {
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        assertEquals(
            "27/11/2026 · 15:00",
            historyWhenLabel("2026-11-27T08:00:00Z", zone)
        )
        assertEquals(
            "27/11/2026 · 08:00",
            historyWhenLabel("2026-11-27T08:00:00+07:00", zone)
        )
        assertEquals("not-a-date", historyWhenLabel("not-a-date", zone))
    }

    @Test
    fun `route values use real place labels and never raw coordinates`() {
        val point = GeoPoint(10.772, 106.698)
        val resolved = PlaceLabelUiState.Resolved(
            PlaceLabel(displayName = "12 Nguyễn Huệ, Phường Bến Nghé, Quận 1")
        )

        assertEquals(
            "12 Nguyễn Huệ, Phường Bến Nghé, Quận 1",
            historyRouteValue(point, resolved, "Điểm đón")
        )
        assertEquals(
            "Đang xác định địa chỉ",
            historyRouteValue(point, PlaceLabelUiState.Loading, "Điểm đón")
        )
        assertEquals(
            "Điểm đón",
            historyRouteValue(point, PlaceLabelUiState.Unavailable, "Điểm đón")
        )
        assertEquals(
            "Điểm đón",
            historyRouteValue(point, null, "Điểm đón")
        )
        assertEquals(
            "Đang cập nhật",
            historyRouteValue(null, resolved, "Điểm đón")
        )
        assertEquals(
            "A numeric-only label is unusable",
            "Điểm đón",
            historyRouteValue(
                point,
                PlaceLabelUiState.Resolved(PlaceLabel(displayName = "12123")),
                "Điểm đón"
            )
        )
    }

    @Test
    fun `rating is offered only for a completed trip without a server rating`() {
        assertTrue(canRateHistoryReceipt(receipt()))
        assertFalse(
            canRateHistoryReceipt(
                receipt(
                    rating = RideRating(
                        tripId = "trip-1",
                        stars = 5,
                        tipMinor = 5000L,
                        driverId = "driver-a",
                        createdAt = "2026-11-27T08:11:00Z"
                    )
                )
            )
        )
        assertFalse(canRateHistoryReceipt(receipt(state = "CANCELLED")))
        assertFalse(canRateHistoryReceipt(receipt(state = "MATCH_FAILED")))
    }

    @Test
    fun `rating captions cover the whole one-to-five scale`() {
        assertEquals("Tuyệt vời! Cảm ơn bạn.", historyRatingCaption(5))
        assertEquals("Rất tốt", historyRatingCaption(4))
        assertEquals("Ổn", historyRatingCaption(3))
        assertEquals("Cần cải thiện", historyRatingCaption(2))
        assertEquals("Rất tiếc vì trải nghiệm này", historyRatingCaption(1))
    }

    @Test
    fun `only a completed trip exposes the receipt action`() {
        assertTrue(historyReceiptAvailable("COMPLETED"))
        assertTrue(historyReceiptAvailable("completed"))
        assertFalse(historyReceiptAvailable("CANCELLED"))
        assertFalse(historyReceiptAvailable("cancelled"))
        assertFalse(historyReceiptAvailable("MATCH_FAILED"))
    }

    @Test
    fun `a loaded completed receipt without a rating reads no rating yet`() {
        // The empty state is a settled server fact; the loading sheet is a
        // different body, so "Đang cập nhật" must not appear here.
        assertEquals("Chưa có đánh giá", historyRatingEmptyLabel(receipt()))
        assertNull(
            historyRatingEmptyLabel(
                receipt(
                    rating = RideRating(
                        tripId = "trip-1",
                        stars = 4,
                        tipMinor = 0L,
                        driverId = "driver-a",
                        createdAt = "2026-11-27T08:11:00Z"
                    )
                )
            )
        )
        assertNull(historyRatingEmptyLabel(receipt(state = "CANCELLED")))
        assertNull(historyRatingEmptyLabel(receipt(state = "MATCH_FAILED")))
    }

    @Test
    fun `cancelled and failed trips show no receipt affordance copy`() {
        assertEquals(
            "Chuyến đã huỷ — không phát sinh cước.",
            historyNoReceiptCopy("CANCELLED")
        )
        assertEquals(
            "Không tìm thấy tài xế — không phát sinh cước.",
            historyNoReceiptCopy("MATCH_FAILED")
        )
        assertNull(historyNoReceiptCopy("COMPLETED"))
        assertNull(historyNoReceiptCopy("IN_PROGRESS"))
    }
}

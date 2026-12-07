package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.presentation.geocode.PlaceLabel
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import dev.ridehailing.mobile.presentation.toi.ToiTripFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure presentation proofs for the Rider redesign: state -> headline/step,
 * profile visibility, fare/payment formatting and action availability.
 */
class RiderActiveTripPresentationTest {

    private fun info(
        state: String,
        assignedDriverId: String? = "driver-a",
        paymentMethod: String? = "CASH",
        isPaymentAuthorized: Boolean = false,
        arrivedAt: String? = null
    ) = RiderActiveTripUiState.ActiveTripInfo(
        tripId = "trip-1",
        statusVersion = 5,
        matchingRound = 1,
        assignedDriverId = assignedDriverId,
        reservationId = assignedDriverId?.let { "res-1" },
        isPaymentAuthorized = isPaymentAuthorized,
        fareAmountMinor = 185000,
        fareCurrency = "VND",
        paymentMethod = paymentMethod,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        state = state,
        arrivedAt = arrivedAt
    )

    @Test
    fun `state drives the factual headline and progress step`() {
        val matching = RiderActiveTripPresentation.copy(
            RiderActiveTripUiState.Matching(info("MATCHING", assignedDriverId = null))
        )
        assertEquals("Đang tìm tài xế", matching.headline)
        assertEquals(0, matching.progressStep)

        val enRoute = RiderActiveTripPresentation.copy(
            RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED"))
        )
        assertEquals("Tài xế đang đến", enRoute.headline)
        assertEquals(0, enRoute.progressStep)

        val arrived = RiderActiveTripPresentation.copy(
            RiderActiveTripUiState.Accepted(info("DRIVER_ARRIVED"))
        )
        assertEquals("Tài xế đã đến", arrived.headline)
        assertEquals(1, arrived.progressStep)

        // READY_TO_START without an arrival timestamp means payment is already
        // authorized while the driver is still en route: the rider must not be
        // told the driver has arrived.
        val readyEnRoute = RiderActiveTripPresentation.copy(
            RiderActiveTripUiState.ReadyToStart(info("READY_TO_START"))
        )
        assertEquals("Tài xế đang đến", readyEnRoute.headline)
        assertEquals(0, readyEnRoute.progressStep)

        val readyArrived = RiderActiveTripPresentation.copy(
            RiderActiveTripUiState.ReadyToStart(
                info("READY_TO_START", arrivedAt = "2026-12-06T11:57:22Z")
            )
        )
        assertEquals("Tài xế đã đến", readyArrived.headline)
        assertEquals(1, readyArrived.progressStep)

        val inProgress = RiderActiveTripPresentation.copy(
            RiderActiveTripUiState.InProgress(info("IN_PROGRESS"))
        )
        assertEquals("Đang di chuyển", inProgress.headline)
        assertEquals(2, inProgress.progressStep)

        val completed = RiderActiveTripPresentation.copy(
            RiderActiveTripUiState.Completed(info("COMPLETED"))
        )
        assertEquals("Chuyến đã hoàn tất", completed.headline)
        assertEquals(3, completed.progressStep)
    }

    @Test
    fun `pill detail uses resolved place labels and honest fallbacks`() {
        val labels = RiderActiveTripPlaceLabels(
            pickup = PlaceLabelUiState.Resolved(
                PlaceLabel("12 Nguyễn Huệ, Phường Bến Nghé, Quận 1")
            ),
            dropoff = PlaceLabelUiState.Resolved(
                PlaceLabel("Chợ Bến Thành, Phường Bến Thành, Quận 1")
            )
        )
        val enRoute = RiderActiveTripPresentation.copy(
            RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED")),
            labels
        )
        assertTrue(enRoute.pillDetail.contains("12 Nguyễn Huệ"))
        assertFalse(enRoute.pillDetail.contains("10.77200"))

        val inProgress = RiderActiveTripPresentation.copy(
            RiderActiveTripUiState.InProgress(info("IN_PROGRESS")),
            labels
        )
        assertTrue(inProgress.pillDetail.contains("Chợ Bến Thành"))

        val loading = RiderActiveTripPresentation.copy(
            RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED")),
            RiderActiveTripPlaceLabels(
                pickup = PlaceLabelUiState.Loading,
                dropoff = PlaceLabelUiState.Loading
            )
        )
        assertEquals("Điểm đón · Đang xác định địa chỉ", loading.pillDetail)
    }

    @Test
    fun `stop values fall back to neutral names instead of coordinates`() {
        val trip = info("DRIVER_ACCEPTED")
        assertEquals("Điểm đón", RiderActiveTripPresentation.pickupValue(trip))
        assertEquals("Điểm đến", RiderActiveTripPresentation.dropoffValue(trip))

        val labels = RiderActiveTripPlaceLabels(
            pickup = PlaceLabelUiState.Resolved(PlaceLabel("12 Nguyễn Huệ")),
            dropoff = PlaceLabelUiState.Unavailable
        )
        assertEquals("12 Nguyễn Huệ", RiderActiveTripPresentation.pickupValue(trip, labels))
        assertEquals("Điểm đến", RiderActiveTripPresentation.dropoffValue(trip, labels))
    }

    @Test
    fun `profile card is visible only for a real loaded profile`() {
        assertFalse(DriverProfileUiState.Unknown.isVisible)
        assertFalse(DriverProfileUiState.Loading.isVisible)
        assertFalse(DriverProfileUiState.Unavailable.isVisible)
        assertFalse(DriverProfileUiState.Failed.isVisible)
        assertTrue(
            DriverProfileUiState.Loaded(
                DriverProfileSnapshot(driverId = "driver-a", displayName = "Nguyễn Minh")
            ).isVisible
        )
    }

    @Test
    fun `profile read is eligible only while an assignment is current`() {
        assertTrue(
            RiderActiveTripPresentation.profileEligible(
                RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED"))
            )
        )
        assertTrue(
            RiderActiveTripPresentation.profileEligible(
                RiderActiveTripUiState.InProgress(info("IN_PROGRESS"))
            )
        )
        assertFalse(
            RiderActiveTripPresentation.profileEligible(
                RiderActiveTripUiState.Matching(info("MATCHING", assignedDriverId = null))
            )
        )
        assertFalse(
            RiderActiveTripPresentation.profileEligible(
                RiderActiveTripUiState.Cancelled(info("CANCELLED"))
            )
        )
    }

    @Test
    fun `rider actions follow the existing cancel and chat policy`() {
        val accepted = RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED"))
        assertTrue(RiderActiveTripPresentation.canCancel(accepted))
        assertTrue(RiderActiveTripPresentation.canChat(accepted))

        val inProgress = RiderActiveTripUiState.InProgress(info("IN_PROGRESS"))
        assertFalse(RiderActiveTripPresentation.canCancel(inProgress))
        assertTrue(RiderActiveTripPresentation.canChat(inProgress))

        val completed = RiderActiveTripUiState.Completed(info("COMPLETED"))
        assertFalse(RiderActiveTripPresentation.canCancel(completed))
        assertFalse(RiderActiveTripPresentation.canChat(completed))
    }

    @Test
    fun `fare and payment labels use real server values`() {
        val info = info("DRIVER_ACCEPTED", paymentMethod = "CARD")
        assertEquals("185.000 ₫", RiderActiveTripPresentation.fareLabel(info))
        assertEquals("Thẻ", RiderActiveTripPresentation.paymentLabel(info))
        assertEquals(
            "Đã xác thực · Ví",
            RiderActiveTripPresentation.paymentLabel(
                info.copy(paymentMethod = "WALLET", isPaymentAuthorized = true)
            )
        )
        assertEquals(
            "Đang cập nhật",
            RiderActiveTripPresentation.paymentLabel(info.copy(paymentMethod = null))
        )
    }

    @Test
    fun `missing profile fields render as updating copy`() {
        val empty = DriverProfileSnapshot(driverId = "driver-a")
        assertEquals("Đang cập nhật", ToiTripFormat.nameLabel(empty))
        assertEquals("Đang cập nhật", ToiTripFormat.vehicleLabel(empty))
        assertEquals("Đang cập nhật", ToiTripFormat.plateLabel(empty))
        assertEquals("Đang cập nhật", ToiTripFormat.ratingLabel(empty))

        val named = empty.copy(
            displayName = "Nguyễn Minh",
            vehicleModel = "Toyota Vios",
            vehicleColor = "Trắng",
            vehiclePlate = "51A-123.45",
            ratingAverage = 4.75,
            ratingCount = 8
        )
        assertEquals("NM", ToiTripFormat.driverInitials(named.displayName))
        assertEquals("Toyota Vios · Trắng", ToiTripFormat.vehicleLabel(named))
        assertEquals("51A-123.45", ToiTripFormat.plateLabel(named))
        assertEquals("4,8 · 8 đánh giá", ToiTripFormat.ratingLabel(named))
    }

    @Test
    fun `coordinates never fabricate a fallback point`() {
        assertEquals("Đang cập nhật", ToiTripFormat.coordinateLabel(null))
        assertEquals("10.77200, 106.69800", ToiTripFormat.coordinateLabel(GeoPoint(10.772, 106.698)))
    }
}

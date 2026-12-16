package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.presentation.geocode.PlaceLabel
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import dev.ridehailing.mobile.presentation.toi.ToiTripFormat
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        arrivedAt: String? = null,
        onlinePaid: Boolean = false,
        paymentStatus: String? = null,
        cashCollected: Boolean = false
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
        arrivedAt = arrivedAt,
        onlinePaid = onlinePaid,
        onlinePaidAt = if (onlinePaid) "2026-12-08T12:00:00Z" else null,
        paymentStatus = paymentStatus,
        cashCollected = cashCollected
    )

    @Test
    fun `state drives the factual headline and progress step`() {
        val matching = RiderActiveTripPresentation.copy(
            RiderActiveTripUiState.Matching(info("MATCHING", assignedDriverId = null))
        )
        assertEquals("Đang tìm tài xế", matching.headline)
        assertEquals("Chúng tôi đang tìm tài xế gần bạn.", matching.subtitle)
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
    fun `a reserved driver exposes no identity before acceptance`() {
        val reserved = RiderActiveTripUiState.Assigned(info("DRIVER_RESERVED"))
        assertFalse(
            "a reserved (not accepted) driver must not show name/plate/vehicle",
            RiderActiveTripPresentation.profileEligible(reserved)
        )
        assertTrue(RiderActiveTripPresentation.driverSearchCardVisible(reserved))
        assertFalse(RiderActiveTripPresentation.driverAccepted(reserved))

        val accepted = RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED"))
        assertTrue(RiderActiveTripPresentation.profileEligible(accepted))
        assertFalse(RiderActiveTripPresentation.driverSearchCardVisible(accepted))
        assertTrue(RiderActiveTripPresentation.driverAccepted(accepted))
    }

    @Test
    fun `cancel dialog copy follows the actual assignment`() {
        val matching = RiderActiveTripPresentation.cancelDialogCopy(
            RiderActiveTripUiState.Matching(info("MATCHING", assignedDriverId = null))
        )
        assertEquals("Huỷ yêu cầu đặt xe?", matching.title)
        assertFalse(matching.message.contains("trên đường tới điểm hẹn"))

        val reserved = RiderActiveTripPresentation.cancelDialogCopy(
            RiderActiveTripUiState.Assigned(info("DRIVER_RESERVED"))
        )
        assertEquals("Huỷ yêu cầu đặt xe?", reserved.title)

        val enRoute = RiderActiveTripPresentation.cancelDialogCopy(
            RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED"))
        )
        assertEquals("Huỷ chuyến này?", enRoute.title)
        assertEquals("Tài xế đã nhận chuyến và đang tới điểm hẹn — huỷ chuyến?", enRoute.message)

        val arrived = RiderActiveTripPresentation.cancelDialogCopy(
            RiderActiveTripUiState.Accepted(info("DRIVER_ARRIVED"))
        )
        assertEquals("Tài xế đã tới điểm hẹn — huỷ chuyến?", arrived.message)

        val authorizedEnRoute = RiderActiveTripPresentation.cancelDialogCopy(
            RiderActiveTripUiState.ReadyToStart(info("READY_TO_START"))
        )
        assertEquals(
            "payment authorization alone must not claim arrival",
            "Tài xế đã nhận chuyến và đang tới điểm hẹn — huỷ chuyến?",
            authorizedEnRoute.message
        )

        val readyAtPickup = RiderActiveTripPresentation.cancelDialogCopy(
            RiderActiveTripUiState.ReadyToStart(
                info("READY_TO_START", arrivedAt = "2026-12-13T15:30:00Z")
            )
        )
        assertEquals("Tài xế đã tới điểm hẹn — huỷ chuyến?", readyAtPickup.message)
    }

    @Test
    fun `cash copy is uncollected until the server records collection`() {
        val awaitingCash = RiderActiveTripUiState.ReadyToStart(info("READY_TO_START"))
        assertEquals(
            "Thanh toán tiền mặt khi kết thúc chuyến",
            RiderActiveTripPresentation.copy(awaitingCash).subtitle
        )
        assertEquals(
            "Thanh toán tiền mặt khi kết thúc chuyến",
            RiderActiveTripPresentation.paymentStatusLine(info("IN_PROGRESS"))
        )

        val collectedInfo = info("IN_PROGRESS", cashCollected = true)
        assertEquals("Đã thu tiền mặt", RiderActiveTripPresentation.paymentStatusLine(collectedInfo))
        assertTrue(
            RiderActiveTripPresentation
                .copy(RiderActiveTripUiState.ReadyToStart(collectedInfo))
                .subtitle
                .startsWith("Đã thu tiền mặt")
        )
        // Status-only collection (legacy projection) must count as collected too.
        assertEquals(
            "Đã thu tiền mặt",
            RiderActiveTripPresentation.paymentStatusLine(
                info("COMPLETED", paymentStatus = "CASH_COLLECTED")
            )
        )
    }

    @Test
    fun `sandbox action is hidden for settled and not-yet-payable trips`() {
        val unpaid = RiderActiveTripUiState.InProgress(info("IN_PROGRESS"))
        assertTrue(RiderActiveTripPresentation.canStartSandboxPayment(unpaid))
        assertTrue(
            RiderActiveTripPresentation.sandboxActionVisible(unpaid, SandboxPaymentUiState.Idle)
        )

        val cashCollected = RiderActiveTripUiState.Completed(
            info("COMPLETED", cashCollected = true)
        )
        assertFalse(
            "a collected cash trip must never offer a second payment",
            RiderActiveTripPresentation.sandboxActionVisible(cashCollected, SandboxPaymentUiState.Idle)
        )
        assertFalse(
            RiderActiveTripPresentation.canStartSandboxPayment(
                RiderActiveTripUiState.Completed(info("COMPLETED", paymentStatus = "CASH_COLLECTED"))
            )
        )
        assertFalse(
            RiderActiveTripPresentation.canStartSandboxPayment(
                RiderActiveTripUiState.Completed(info("COMPLETED", onlinePaid = true))
            )
        )
        // A settled trip can never keep the transient spinner/chip alive.
        assertFalse(
            RiderActiveTripPresentation.sandboxObservationVisible(
                cashCollected,
                SandboxPaymentUiState.AwaitingPayment(0L)
            )
        )
        assertFalse(
            RiderActiveTripPresentation.sandboxObservationVisible(
                cashCollected,
                SandboxPaymentUiState.Starting
            )
        )
        assertTrue(
            RiderActiveTripPresentation.sandboxObservationVisible(
                unpaid,
                SandboxPaymentUiState.AwaitingPayment(0L)
            )
        )
        // Payment is due only for a started trip; pre-start states hide it.
        assertFalse(
            RiderActiveTripPresentation.sandboxActionVisible(
                RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED")),
                SandboxPaymentUiState.Idle
            )
        )
        assertFalse(
            RiderActiveTripPresentation.sandboxActionVisible(
                RiderActiveTripUiState.Assigned(info("DRIVER_RESERVED")),
                SandboxPaymentUiState.Idle
            )
        )
    }

    @Test
    fun `retry draft preserves the failed journey endpoints and stops`() {
        val stop = GeoPoint(10.79, 106.68)
        val failed = RiderActiveTripUiState.MatchFailed(
            info("MATCH_FAILED", assignedDriverId = null).copy(stops = listOf(stop))
        )
        val labels = RiderActiveTripPlaceLabels(
            pickup = PlaceLabelUiState.Resolved(PlaceLabel("12 Nguyễn Huệ")),
            dropoff = PlaceLabelUiState.Resolved(PlaceLabel("Chợ Bến Thành")),
            stops = listOf(PlaceLabelUiState.Resolved(PlaceLabel("Dinh Độc Lập")))
        )

        val draft = RiderActiveTripPresentation.retryDraft(failed, labels)
        assertTrue(draft != null)
        assertEquals(failed.trip.pickup, draft!!.pickup)
        assertEquals(failed.trip.dropoff, draft.dropoff)
        assertEquals(listOf(stop), draft.stops)
        assertEquals("12 Nguyễn Huệ", draft.pickupLabel)
        assertEquals("Chợ Bến Thành", draft.dropoffLabel)
        assertEquals(listOf("Dinh Độc Lập"), draft.stopLabels)
    }

    @Test
    fun `retry draft fails closed when the trip has no canonical destination`() {
        val failed = RiderActiveTripUiState.MatchFailed(
            info("MATCH_FAILED", assignedDriverId = null).copy(dropoff = null)
        )
        assertNull(
            "a retry must not invent a destination the backend never confirmed",
            RiderActiveTripPresentation.retryDraft(failed)
        )
    }

    @Test
    fun `only a server completed trip hands off to the post-trip destination`() {
        val completed = RiderActiveTripUiState.Completed(info("COMPLETED"))
        assertEquals(
            completed.trip.tripId,
            RiderActiveTripPresentation.completionTarget(completed)
        )
        assertNull(
            RiderActiveTripPresentation.completionTarget(
                RiderActiveTripUiState.InProgress(info("IN_PROGRESS"))
            )
        )
        assertNull(
            RiderActiveTripPresentation.completionTarget(
                RiderActiveTripUiState.MatchFailed(info("MATCH_FAILED"))
            )
        )
        assertNull(
            RiderActiveTripPresentation.completionTarget(RiderActiveTripUiState.Loading)
        )
        assertNull(
            "a refreshing sheet keeps the live trip until the new snapshot lands",
            RiderActiveTripPresentation.completionTarget(
                RiderActiveTripUiState.Refreshing(completed)
            )
        )
    }

    @Test
    fun `rider actions follow the existing cancel and chat policy`() {
        val reserved = RiderActiveTripUiState.Assigned(info("DRIVER_RESERVED"))
        assertTrue(RiderActiveTripPresentation.canCancel(reserved))
        assertFalse(
            "chat waits for the Driver to accept, as a reservation can still fall back to matching",
            RiderActiveTripPresentation.canChat(reserved)
        )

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
    fun `online paid uses the sandbox method and blocks a second payment`() {
        val paid = info(
            "COMPLETED",
            onlinePaid = true,
            paymentStatus = "ONLINE_PAID",
            cashCollected = false
        )
        assertTrue(RiderActiveTripPresentation.isOnlinePaid(paid))
        assertEquals(
            RiderActiveTripPresentation.SANDBOX_METHOD_LABEL,
            RiderActiveTripPresentation.paymentLabel(paid)
        )
        assertEquals("Trực tuyến (Sandbox)", RiderActiveTripPresentation.paymentLabel(paid))
        assertFalse(
            RiderActiveTripPresentation.canStartSandboxPayment(
                RiderActiveTripUiState.Completed(paid)
            )
        )
        assertNull(RiderActiveTripPresentation.sandboxNotice(SandboxPaymentUiState.Idle))
        assertEquals(
            "Đã thanh toán online",
            RiderActiveTripPresentation.sandboxNotice(SandboxPaymentUiState.Paid)?.text
        )
    }

    @Test
    fun `sandbox action is offered only for an unpaid started or completed trip`() {
        val inProgress = RiderActiveTripUiState.InProgress(info("IN_PROGRESS"))
        val completed = RiderActiveTripUiState.Completed(info("COMPLETED"))
        assertTrue(RiderActiveTripPresentation.canStartSandboxPayment(inProgress))
        assertTrue(RiderActiveTripPresentation.canStartSandboxPayment(completed))
        assertTrue(
            RiderActiveTripPresentation.SANDBOX_CAPTION.contains("không phải giao dịch thật")
        )

        assertFalse(
            RiderActiveTripPresentation.canStartSandboxPayment(
                RiderActiveTripUiState.Accepted(info("DRIVER_ACCEPTED"))
            )
        )
        assertFalse(
            RiderActiveTripPresentation.canStartSandboxPayment(
                RiderActiveTripUiState.Completed(info("COMPLETED", cashCollected = true))
            )
        )
        assertFalse(
            RiderActiveTripPresentation.sandboxActionVisible(
                inProgress,
                SandboxPaymentUiState.AwaitingPayment(0L)
            )
        )
        assertTrue(
            RiderActiveTripPresentation.sandboxActionVisible(
                inProgress,
                SandboxPaymentUiState.Failed("Lỗi")
            )
        )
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
    fun `matching elapsed label is a real mm ss clock`() {
        assertEquals("00:00", RiderActiveTripPresentation.matchingElapsedLabel(0L))
        assertEquals("00:59", RiderActiveTripPresentation.matchingElapsedLabel(59L))
        assertEquals("01:01", RiderActiveTripPresentation.matchingElapsedLabel(61L))
        assertEquals("60:00", RiderActiveTripPresentation.matchingElapsedLabel(3_600L))
        assertEquals("00:00", RiderActiveTripPresentation.matchingElapsedLabel(-5L))
    }

    @Test
    fun `matching stage hint uses server stage round and the 20s fallback`() {
        val threshold = RiderActiveTripPresentation.EXPAND_HINT_SECONDS
        assertNull(
            RiderActiveTripPresentation.matchingStageHint("S0", "OPEN", 0, threshold - 1)
        )
        assertEquals(
            "Đang mở rộng bán kính tìm kiếm",
            RiderActiveTripPresentation.matchingStageHint("S0", "OPEN", 0, threshold)
        )
        assertEquals(
            "Đang mở rộng khu vực tìm kiếm",
            RiderActiveTripPresentation.matchingStageHint("S1", "OPEN", 0, 0L)
        )
        assertEquals(
            "Đang mở rộng khu vực tìm kiếm",
            RiderActiveTripPresentation.matchingStageHint("S2", "OPEN", 0, 0L)
        )
        // A rescue matching round (>0) is already an expanded search.
        assertEquals(
            "Đang mở rộng khu vực tìm kiếm",
            RiderActiveTripPresentation.matchingStageHint(null, "OPEN", 1, 0L)
        )
        assertEquals(
            "Đang kiểm tra kết quả tìm kiếm…",
            RiderActiveTripPresentation.matchingStageHint("S2", "EXHAUSTED", 0, 0L)
        )
        assertEquals(
            "Đang khôi phục trạng thái tìm kiếm…",
            RiderActiveTripPresentation.matchingStageHint("S2", "UNKNOWN", 0, 0L)
        )
    }

    @Test
    fun `matching createdAt parses server instants and rejects malformed values`() {
        assertEquals(
            Instant.parse("2026-10-11T00:00:00Z").toEpochMilli(),
            RiderActiveTripPresentation.matchingCreatedAtMillis("2026-10-11T00:00:00Z")
        )
        assertEquals(
            Instant.parse("2026-10-11T07:00:00+07:00").toEpochMilli(),
            RiderActiveTripPresentation.matchingCreatedAtMillis("2026-10-11T07:00:00+07:00")
        )
        assertNull(RiderActiveTripPresentation.matchingCreatedAtMillis(""))
        assertNull(RiderActiveTripPresentation.matchingCreatedAtMillis("not-a-timestamp"))
    }

    @Test
    fun `coordinates never fabricate a fallback point`() {
        assertEquals("Đang cập nhật", ToiTripFormat.coordinateLabel(null))
        assertEquals("10.77200, 106.69800", ToiTripFormat.coordinateLabel(GeoPoint(10.772, 106.698)))
    }
}

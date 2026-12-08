package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.presentation.geocode.PlaceLabel
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure presentation proofs for the Driver redesign: state -> headline/step,
 * action states and customer-card fare/payment (no passenger identity).
 */
class DriverTripPresentationTest {

    private fun trip(state: String = "DRIVER_ACCEPTED") =
        DriverTripUiState.ActiveDriverTripInfo(
            tripId = "trip-1",
            statusVersion = 5,
            state = state,
            matchingRound = 1,
            assignedDriverId = "driver-a",
            reservationId = "res-1",
            isPaymentAuthorized = true,
            fareAmountMinor = 150000,
            fareCurrency = "VND",
            paymentMethod = "CASH",
            pickup = GeoPoint(10.772, 106.698),
            dropoff = GeoPoint(10.818, 106.652),
            createdAt = "2026-11-27T10:00:00Z",
            lastUpdatedAt = "2026-11-27T10:05:00Z"
        )

    @Test
    fun `accepted state headlines and arrival step`() {
        val enRoute = DriverTripPresentation.copy(
            DriverTripUiState.Accepted(trip = trip(), hasArrived = false)
        )!!
        assertEquals("Đang đến điểm đón", enRoute.headline)
        assertEquals(0, enRoute.progressStep)

        val arrived = DriverTripPresentation.copy(
            DriverTripUiState.Accepted(trip = trip("DRIVER_ARRIVED"), hasArrived = true)
        )!!
        assertEquals("Đã đến điểm đón", arrived.headline)
        assertEquals(1, arrived.progressStep)
    }

    @Test
    fun `ready in-progress and completed steps are canonical`() {
        // READY_TO_START is reachable with no recorded arrival (the payment
        // saga authorizes a DRIVER_ACCEPTED Trip straight to ready-to-start),
        // so the sheet must not claim arrival from the state name. Both
        // branches are pinned here; the server fact is `hasArrived`.
        val readyNotArrived = DriverTripPresentation.copy(
            DriverTripUiState.ReadyToStart(
                trip = trip("READY_TO_START"),
                pickupVerificationState = PickupVerificationState.Verified("challenge-1", ""),
                hasArrived = false
            )
        )!!
        assertEquals("Đã xác nhận thanh toán", readyNotArrived.headline)
        assertEquals(0, readyNotArrived.progressStep)
        assertTrue(readyNotArrived.subtitle.contains("Chưa ghi nhận"))

        val ready = DriverTripPresentation.copy(
            DriverTripUiState.ReadyToStart(
                trip = trip("READY_TO_START"),
                pickupVerificationState = PickupVerificationState.Verified("challenge-1", ""),
                hasArrived = true
            )
        )!!
        assertEquals("Đã đến điểm đón", ready.headline)
        assertEquals(1, ready.progressStep)
        assertTrue(ready.subtitle.contains("Sẵn sàng khởi hành"))

        val inProgress = DriverTripPresentation.copy(
            DriverTripUiState.InProgress(trip = trip("IN_PROGRESS"))
        )!!
        assertEquals("Đang di chuyển", inProgress.headline)
        assertEquals(2, inProgress.progressStep)

        val completed = DriverTripPresentation.copy(
            DriverTripUiState.Completed(trip = trip("COMPLETED"))
        )!!
        assertEquals("Chuyến đã hoàn tất", completed.headline)
        assertEquals(3, completed.progressStep)
    }

    @Test
    fun `primary action preserves the existing state machine`() {
        val accepted = DriverTripUiState.Accepted(trip = trip(), hasArrived = false)
        val arrive = DriverTripPresentation.primaryAction(
            accepted, canStart = false, canComplete = false, canMarkArrived = true
        )!!
        assertEquals(DriverTripPresentation.PrimaryKind.ARRIVE, arrive.kind)
        assertEquals("Đã đến điểm đón", arrive.text)
        assertTrue(arrive.enabled)

        val disabledArrive = DriverTripPresentation.primaryAction(
            accepted, canStart = false, canComplete = false, canMarkArrived = false
        )!!
        assertFalse(disabledArrive.enabled)

        val ready = DriverTripUiState.ReadyToStart(trip = trip("READY_TO_START"))
        assertEquals(
            DriverTripPresentation.PrimaryKind.START,
            DriverTripPresentation.primaryAction(
                ready, canStart = true, canComplete = false, canMarkArrived = false
            )!!.kind
        )

        val inProgress = DriverTripUiState.InProgress(trip = trip("IN_PROGRESS"))
        assertEquals(
            DriverTripPresentation.PrimaryKind.COMPLETE,
            DriverTripPresentation.primaryAction(
                inProgress, canStart = false, canComplete = true, canMarkArrived = false
            )!!.kind
        )

        val arrived = DriverTripUiState.Accepted(
            trip = trip("DRIVER_ARRIVED"),
            hasArrived = true
        )
        // A late Arrive after the payment saga is legal start input for both the
        // server (Trip.StartTrip) and docs/07 §3.4, so the action is Start and
        // its enabled flag is the guard's, not a permanent placeholder.
        val startAfterArrive = DriverTripPresentation.primaryAction(
            arrived, canStart = true, canComplete = false, canMarkArrived = true
        )!!
        assertEquals(DriverTripPresentation.PrimaryKind.START, startAfterArrive.kind)
        assertTrue(startAfterArrive.enabled)


        // Arrived without payment authorization keeps the honest wait state.
        val arrivedUnauthorized = DriverTripUiState.Accepted(
            trip = trip("DRIVER_ARRIVED").copy(isPaymentAuthorized = false),
            hasArrived = true
        )
        val waiting = DriverTripPresentation.primaryAction(
            arrivedUnauthorized, canStart = true, canComplete = false, canMarkArrived = true
        )!!
        assertEquals(DriverTripPresentation.PrimaryKind.WAIT, waiting.kind)
        assertFalse(waiting.enabled)

        assertNull(
            DriverTripPresentation.primaryAction(
                DriverTripUiState.Loading,
                canStart = true,
                canComplete = true,
                canMarkArrived = true
            )
        )
    }

    @Test
    fun `arrival affordance follows the server fact and the pre-start window`() {
        // Accepted, en route: offered.
        val enRoute = DriverTripUiState.Accepted(trip = trip(), canMarkArrived = true)
        assertEquals(
            DriverTripPresentation.PrimaryKind.ARRIVE,
            DriverTripPresentation.arrivalAction(enRoute)!!.kind
        )

        // Accepted, arrival already recorded by the server: nothing to offer.
        assertNull(
            DriverTripPresentation.arrivalAction(
                DriverTripUiState.Accepted(
                    trip = trip("DRIVER_ARRIVED"),
                    hasArrived = true,
                    canMarkArrived = false
                )
            )
        )

        // READY_TO_START without a recorded arrival (authorize-before-arrival
        // ordering): the arrival step must still be reachable, and the primary
        // slot stays START.
        val readyNotArrived = DriverTripUiState.ReadyToStart(
            trip = trip("READY_TO_START"),
            hasArrived = false,
            canMarkArrived = true
        )
        assertEquals(
            DriverTripPresentation.PrimaryKind.ARRIVE,
            DriverTripPresentation.arrivalAction(readyNotArrived)!!.kind
        )
        assertEquals(
            DriverTripPresentation.PrimaryKind.START,
            DriverTripPresentation.primaryAction(
                readyNotArrived, canStart = true, canComplete = false, canMarkArrived = true
            )!!.kind
        )

        // READY_TO_START with a recorded arrival: no arrival control.
        assertNull(
            DriverTripPresentation.arrivalAction(readyNotArrived.copy(hasArrived = true))
        )

        // In flight and terminal states expose no arrival action.
        assertNull(DriverTripPresentation.arrivalAction(DriverTripUiState.Loading))
        assertNull(
            DriverTripPresentation.arrivalAction(
                DriverTripUiState.InProgress(trip = trip("IN_PROGRESS"))
            )
        )
    }

    @Test
    fun `live pill and stop rows never expose raw coordinates`() {
        val enRoute = DriverTripPresentation.copy(
            DriverTripUiState.Accepted(trip = trip())
        )!!
        val arrived = DriverTripPresentation.copy(
            DriverTripUiState.Accepted(trip = trip("DRIVER_ARRIVED"), hasArrived = true)
        )!!
        val inProgress = DriverTripPresentation.copy(
            DriverTripUiState.InProgress(trip = trip("IN_PROGRESS"))
        )!!
        val completed = DriverTripPresentation.copy(
            DriverTripUiState.Completed(trip = trip("COMPLETED"))
        )!!

        assertEquals("Điểm đón", enRoute.pillDetail)
        assertEquals("Điểm đón", arrived.pillDetail)
        assertEquals("Điểm trả", inProgress.pillDetail)
        assertEquals("Điểm trả", completed.pillDetail)
        assertEquals("Điểm đón", DriverTripPresentation.pickupLabel(trip()))
        assertEquals("Điểm trả", DriverTripPresentation.dropoffLabel(trip()))

        val coordinate = Regex("\\d+\\.\\d{4,}")
        listOf(enRoute, arrived, inProgress, completed).forEach { copy ->
            assertFalse(coordinate.containsMatchIn(copy.pillDetail))
            assertFalse(copy.pillDetail.contains("10.772"))
        }
    }

    @Test
    fun `real trip labels replace the neutral stop names`() {
        val labelled = trip().copy(
            pickupLabel = "Chợ Bến Thành",
            dropoffLabel = "Landmark 81"
        )
        assertEquals("Chợ Bến Thành", DriverTripPresentation.pickupLabel(labelled))
        assertEquals("Landmark 81", DriverTripPresentation.dropoffLabel(labelled))
        assertEquals(
            "Điểm đón · Chợ Bến Thành",
            DriverTripPresentation.copy(DriverTripUiState.Accepted(trip = labelled))!!.pillDetail
        )
        assertEquals(
            "Điểm trả · Landmark 81",
            DriverTripPresentation.copy(DriverTripUiState.InProgress(trip = labelled))!!.pillDetail
        )
        assertEquals(
            "Điểm đón",
            DriverTripPresentation.pickupLabel(trip().copy(pickupLabel = "   "))
        )
        assertEquals(
            "Điểm trả",
            DriverTripPresentation.dropoffLabel(trip().copy(dropoffLabel = ""))
        )
    }

    @Test
    fun `cash payment copy states collection instead of ambiguous verification`() {
        val state = trip()
        assertEquals("150.000 ₫", DriverTripPresentation.fareLabel(state))
        assertEquals("Tiền mặt · chưa thu", DriverTripPresentation.paymentLabel(state))
        assertEquals(
            "Tiền mặt · chưa thu",
            DriverTripPresentation.paymentLabel(state.copy(isPaymentAuthorized = false))
        )
        assertEquals(
            "Đã thu tiền mặt",
            DriverTripPresentation.paymentLabel(state.copy(cashCollected = true))
        )
        assertEquals(
            "Đã thanh toán online · Trực tuyến (Sandbox)",
            DriverTripPresentation.paymentLabel(state.copy(onlinePaid = true))
        )
        assertEquals(
            "Đang cập nhật",
            DriverTripPresentation.paymentLabel(
                state.copy(isPaymentAuthorized = false, paymentMethod = null)
            )
        )
        assertEquals(
            "Đã xác thực · Thẻ",
            DriverTripPresentation.paymentLabel(
                state.copy(paymentMethod = "CARD", cashCollected = false)
            )
        )
    }

    @Test
    fun `every canonical trip state maps to Vietnamese copy and conflict copy never leaks the wire code`() {
        val labels = mapOf(
            "MATCHING" to "Đang tìm tài xế",
            "DRIVER_RESERVED" to "Đã giữ chỗ cho tài xế",
            "DRIVER_ACCEPTED" to "Tài xế đã nhận chuyến",
            "DRIVER_ARRIVED" to "Tài xế đã đến điểm đón",
            "READY_TO_START" to "Sẵn sàng khởi hành",
            "RECOVERING" to "Đang xử lý lại",
            "IN_PROGRESS" to "Đang di chuyển",
            "COMPLETED" to "Đã hoàn thành",
            "CANCELLED" to "Đã huỷ",
            "MATCH_FAILED" to "Không tìm được tài xế",
            "EXPIRED" to "Đã hết hạn"
        )
        labels.forEach { (state, label) ->
            assertEquals(label, DriverTripPresentation.tripStateLabel(state))
            val message = DriverTripPresentation.conflictMessage(state)
            assertTrue(message, message.contains(label))
            assertFalse(message, message.contains(state))
            assertFalse(message, message.contains("Trip entered state"))
        }
        assertEquals("Chưa xác định", DriverTripPresentation.tripStateLabel(""))
        assertEquals("Chưa xác định", DriverTripPresentation.tripStateLabel("SOME_FUTURE_STATE"))
    }

    @Test
    fun `stop rows prefer the snapshot label then the geocoded address then an honest fallback`() {
        val labelled = trip().copy(
            pickupLabel = "Chợ Bến Thành",
            dropoffLabel = "Landmark 81"
        )
        assertEquals(
            "Chợ Bến Thành",
            DriverTripPresentation.pickupAddress(
                labelled,
                PlaceLabelUiState.Loading
            )
        )
        assertEquals(
            "Landmark 81",
            DriverTripPresentation.dropoffAddress(
                labelled,
                PlaceLabelUiState.Unavailable
            )
        )
        val resolved = PlaceLabelUiState.Resolved(
            PlaceLabel("12 Lê Lợi, Quận 1")
        )
        assertEquals("12 Lê Lợi, Quận 1", DriverTripPresentation.pickupAddress(trip(), resolved))
        assertEquals(
            DriverTripPresentation.ADDRESS_FALLBACK,
            DriverTripPresentation.pickupAddress(
                trip(),
                PlaceLabelUiState.Unavailable
            )
        )
        assertEquals(
            "Đang xác định địa chỉ",
            DriverTripPresentation.dropoffAddress(
                trip(),
                PlaceLabelUiState.Loading
            )
        )
        assertEquals(
            DriverTripPresentation.ADDRESS_FALLBACK,
            DriverTripPresentation.stopAddress("   ", null)
        )
        // A neutral snapshot label must not collapse the row back to a blank.
        assertEquals(
            DriverTripPresentation.ADDRESS_FALLBACK,
            DriverTripPresentation.pickupAddress(
                trip().copy(pickupLabel = "Điểm đón"),
                PlaceLabelUiState.Unavailable
            )
        )
        assertEquals(
            DriverTripPresentation.ADDRESS_FALLBACK,
            DriverTripPresentation.dropoffAddress(
                trip().copy(dropoffLabel = "Điểm trả"),
                PlaceLabelUiState.Unavailable
            )
        )
    }
}

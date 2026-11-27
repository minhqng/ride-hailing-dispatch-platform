package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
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
        val ready = DriverTripPresentation.copy(
            DriverTripUiState.ReadyToStart(
                trip = trip("READY_TO_START"),
                pickupVerificationState = PickupVerificationState.Verified("challenge-1", "")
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
        val waiting = DriverTripPresentation.primaryAction(
            arrived, canStart = false, canComplete = false, canMarkArrived = true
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
    fun `customer card uses only real fare payment and no passenger identity`() {
        val state = trip()
        assertEquals("150.000 ₫", DriverTripPresentation.fareLabel(state))
        assertEquals("Đã xác thực · Tiền mặt", DriverTripPresentation.paymentLabel(state))
        assertEquals(
            "Tiền mặt",
            DriverTripPresentation.paymentLabel(state.copy(isPaymentAuthorized = false))
        )
        assertEquals(
            "Đang cập nhật",
            DriverTripPresentation.paymentLabel(
                state.copy(isPaymentAuthorized = false, paymentMethod = null)
            )
        )
    }
}

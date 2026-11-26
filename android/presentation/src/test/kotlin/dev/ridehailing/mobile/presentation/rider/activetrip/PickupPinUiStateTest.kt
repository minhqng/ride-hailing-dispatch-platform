package dev.ridehailing.mobile.presentation.rider.activetrip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Presentation proofs for the Rider-visible Pickup PIN (A-W12-M07, RHI-029).
 * No device, network or ViewModel dependency: the grouping/content-description
 * contract and the state gate are pure functions.
 */
class PickupPinUiStateTest {

    private val info = RiderActiveTripUiState.ActiveTripInfo(
        tripId = "trip-pin-1",
        statusVersion = 5L,
        matchingRound = 1,
        assignedDriverId = "driver-pin",
        reservationId = "res-pin"
    )

    private val pin = PickupPinUiState.Pin("123456", "2099-12-31T23:59:59Z")

    @Test
    fun `six digit pin groups as two triples`() {
        assertEquals("123 456", formatPickupPin("123456"))
        assertEquals("000 000", formatPickupPin("000000"))
    }

    @Test
    fun `content description speaks each digit separately`() {
        assertEquals("Mã PIN đón khách 1 2 3 4 5 6", pickupPinContentDescription("123456"))
        // "0" is spoken as a digit, never conflated with the letter O.
        assertEquals("Mã PIN đón khách 0 7 0 7 0 7", pickupPinContentDescription("070707"))
    }

    @Test
    fun `pin is exposed only for accepted and ready-to-start`() {
        assertSame(pin, RiderActiveTripUiState.Accepted(info, pickupPin = pin).pickupPinOrNull())
        assertSame(pin, RiderActiveTripUiState.ReadyToStart(info, pickupPin = pin).pickupPinOrNull())
    }

    @Test
    fun `every other canonical state structurally carries no pin`() {
        val otherStates = listOf(
            RiderActiveTripUiState.Matching(info),
            RiderActiveTripUiState.Assigned(info),
            RiderActiveTripUiState.InProgress(info),
            RiderActiveTripUiState.Recovering(info),
            RiderActiveTripUiState.Completed(info),
            RiderActiveTripUiState.Cancelled(info),
            RiderActiveTripUiState.MatchFailed(info)
        )

        otherStates.forEach { state ->
            assertNull("${state::class.simpleName} must never expose a PIN", state.pickupPinOrNull())
        }
    }
}

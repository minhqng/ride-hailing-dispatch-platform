package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.map.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RiderBookingViewModelTest {

    @Test
    fun `default coordinates are valid and validated points populated`() {
        val viewModel = RiderBookingViewModel()
        val state = viewModel.uiState.value

        assertNull(state.validationError)
        assertNotNull(state.validatedPickup)
        assertNotNull(state.validatedDropoff)
        assertEquals(FarePreviewState.NotRequested, state.farePreviewState)
    }

    @Test
    fun `invalid coordinate string sets validation error and clears validated point`() {
        val viewModel = RiderBookingViewModel()

        viewModel.onAction(RiderBookingUiAction.UpdatePickupLat("invalid-lat"))
        var state = viewModel.uiState.value
        assertNotNull(state.validationError)
        assertNull(state.validatedPickup)

        viewModel.onAction(RiderBookingUiAction.UpdatePickupLat("10.762622"))
        viewModel.onAction(RiderBookingUiAction.UpdateDropoffLon("abc"))
        state = viewModel.uiState.value
        assertNotNull(state.validationError)
        assertNull(state.validatedDropoff)
    }

    @Test
    fun `coordinates out of range produce geographic bounds validation error`() {
        val viewModel = RiderBookingViewModel()

        viewModel.onAction(RiderBookingUiAction.UpdatePickupLat("95.0"))
        val state = viewModel.uiState.value
        assertTrue(state.validationError?.contains("geographic range") == true)
        assertNull(state.validatedPickup)
    }

    @Test
    fun `identical pickup and dropoff points produce error`() {
        val viewModel = RiderBookingViewModel()

        viewModel.onAction(RiderBookingUiAction.UpdateDropoffLat("10.762622"))
        viewModel.onAction(RiderBookingUiAction.UpdateDropoffLon("106.660172"))

        val state = viewModel.uiState.value
        assertTrue(state.validationError?.contains("identical") == true)
    }

    @Test
    fun `requesting fare preview transitions state truthfully without fabricating endpoint`() {
        val viewModel = RiderBookingViewModel()

        viewModel.onAction(RiderBookingUiAction.RequestFarePreview)
        val state = viewModel.uiState.value

        assertTrue(state.farePreviewState is FarePreviewState.Unavailable)
        val unavailable = state.farePreviewState as FarePreviewState.Unavailable
        assertTrue(unavailable.message.contains("Authoritative fare estimate is calculated by server"))
    }

    @Test
    fun `submit booking calls onBookRide with validated coordinates when valid`() {
        var bookedPickup: GeoPoint? = null
        var bookedDropoff: GeoPoint? = null

        val viewModel = RiderBookingViewModel(
            onBookRide = { p, d ->
                bookedPickup = p
                bookedDropoff = d
            }
        )

        viewModel.onAction(RiderBookingUiAction.SubmitBooking)

        assertNotNull(bookedPickup)
        assertNotNull(bookedDropoff)
        assertEquals(10.762622, bookedPickup?.latitude ?: 0.0, 0.000001)
        assertEquals(10.772622, bookedDropoff?.latitude ?: 0.0, 0.000001)
    }

    @Test
    fun `submit booking does not invoke callback when coordinates are invalid`() {
        var called = false
        val viewModel = RiderBookingViewModel(
            onBookRide = { _, _ -> called = true }
        )

        viewModel.onAction(RiderBookingUiAction.UpdatePickupLat("not-a-number"))
        viewModel.onAction(RiderBookingUiAction.SubmitBooking)

        assertFalse(called)
    }
}
